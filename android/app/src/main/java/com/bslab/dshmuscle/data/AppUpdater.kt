package com.bslab.dshmuscle.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class AppReleaseInfo(
    val version: String,
    val tag: String,
    val name: String,
    val body: String,
    val htmlUrl: String,
    val apkName: String?,
    val apkUrl: String?,
    val apkSizeBytes: Long?,
    val sha256Url: String?,
    val publishedAt: String?,
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: AppReleaseInfo, val fromCache: Boolean = false) : UpdateCheckResult
    data class UpToDate(
        val currentVersion: String,
        val latestRelease: AppReleaseInfo?,
        val fromCache: Boolean = false,
    ) : UpdateCheckResult
    data class Failed(val message: String, val statusCode: Int? = null) : UpdateCheckResult
}

/** Shared preferences for update checks, accessible from both [AppViewModel] and [UpdateCheckJobService]. */
class UpdatePrefs(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var autoCheckEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECK, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_CHECK, value).apply()
        }

    var updateRepo: String
        get() = prefs.getString(KEY_REPO, AppUpdater.DEFAULT_REPO)?.trim().orEmpty()
            .ifBlank { AppUpdater.DEFAULT_REPO }
        set(value) {
            val cleaned = value.trim().ifBlank { AppUpdater.DEFAULT_REPO }
            val current = prefs.getString(KEY_REPO, AppUpdater.DEFAULT_REPO)?.trim().orEmpty()
                .ifBlank { AppUpdater.DEFAULT_REPO }
            if (cleaned != current) {
                prefs.edit()
                    .putString(KEY_REPO, cleaned)
                    .remove(KEY_ETAG)
                    .remove(KEY_LAST_CHECK_MS)
                    .remove(KEY_CACHED_JSON)
                    .remove(KEY_CACHED_REPO)
                    .remove(KEY_NOTIFIED_VERSION)
                    .remove(KEY_IGNORED_VERSION)
                    .apply()
            }
        }

    var etag: String?
        get() = prefs.getString(KEY_ETAG, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_ETAG) else putString(KEY_ETAG, value)
            }.apply()
        }

    var lastCheckMs: Long
        get() = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_CHECK_MS, value).apply()
        }

    var ignoredVersion: String?
        get() = prefs.getString(KEY_IGNORED_VERSION, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_IGNORED_VERSION)
                else putString(KEY_IGNORED_VERSION, AppUpdater.normalizeVersion(value))
            }.apply()
        }

    var notifiedVersion: String?
        get() = prefs.getString(KEY_NOTIFIED_VERSION, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_NOTIFIED_VERSION)
                else putString(KEY_NOTIFIED_VERSION, AppUpdater.normalizeVersion(value))
            }.apply()
        }

    var cachedReleaseJson: String?
        get() = prefs.getString(KEY_CACHED_JSON, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_CACHED_JSON) else putString(KEY_CACHED_JSON, value)
            }.apply()
        }

    var cachedReleaseRepo: String?
        get() = prefs.getString(KEY_CACHED_REPO, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_CACHED_REPO) else putString(KEY_CACHED_REPO, value)
            }.apply()
        }

    fun clearCache() {
        prefs.edit()
            .remove(KEY_ETAG)
            .remove(KEY_LAST_CHECK_MS)
            .remove(KEY_CACHED_JSON)
            .remove(KEY_CACHED_REPO)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "pocket_updates"
        private const val KEY_AUTO_CHECK = "auto_check_enabled"
        private const val KEY_REPO = "update_repo"
        private const val KEY_ETAG = "etag"
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_IGNORED_VERSION = "ignored_version"
        private const val KEY_NOTIFIED_VERSION = "notified_version"
        private const val KEY_CACHED_JSON = "cached_release_json"
        private const val KEY_CACHED_REPO = "cached_release_repo"
    }
}

/**
 * Pure-JDK GitHub Releases updater: semantic version comparison, ETag-cached checks,
 * HTTPS-only redirect handling, streaming APK download, and mandatory SHA-256 verification
 * whenever a `.sha256` asset is attached to the release.
 */
object AppUpdater {
    const val DEFAULT_REPO = "bslab-cn/dsh-muscle-go-bslab"
    const val CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000

    private const val MAX_REDIRECTS = 5
    private const val MAX_SHA256_BYTES = 64 * 1024
    private const val MAX_JSON_BYTES = 1024 * 1024
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 30_000

    private val REPO_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
    private val LEADING_V_REGEX = Regex("^[vV]+(?=\\d)")
    private val SHA256_LINE_REGEX = Regex("^([0-9a-fA-F]{64})(?:\\s+\\*?(.+))?$")
    private val SAFE_FILE_NAME_REGEX = Regex("[^A-Za-z0-9._\\-]")
    private val PREFERRED_APK_NAMES = listOf("dsh-muscle-go-bslab.apk", "dsh-muscle-go.apk")

    fun normalizeVersion(raw: String): String =
        raw.trim().replaceFirst(LEADING_V_REGEX, "")

    /**
     * Compares two semantic version strings following SemVer 2.0 precedence rules:
     * numeric core segments (missing trailing segments treated as 0) followed by
     * optional prerelease identifiers (`1.2.8 > 1.2.8-rc1`). Build metadata (`+...`) is ignored.
     */
    fun compareSemVer(a: String, b: String): Int {
        val pa = parseSemVer(a)
        val pb = parseSemVer(b)
        val maxCore = maxOf(pa.core.size, pb.core.size)
        for (i in 0 until maxCore) {
            val left = pa.core.getOrElse(i) { "0" }
            val right = pb.core.getOrElse(i) { "0" }
            val cmp = compareIdentifier(left, right)
            if (cmp != 0) return cmp
        }
        val aPre = pa.prerelease
        val bPre = pb.prerelease
        if (aPre.isEmpty() && bPre.isEmpty()) return 0
        if (aPre.isEmpty()) return 1
        if (bPre.isEmpty()) return -1
        val minPre = minOf(aPre.size, bPre.size)
        for (i in 0 until minPre) {
            val cmp = compareIdentifier(aPre[i], bPre[i])
            if (cmp != 0) return cmp
        }
        return aPre.size.compareTo(bPre.size)
    }

    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remote = normalizeVersion(remoteTag)
        val current = normalizeVersion(currentVersion)
        if (remote.isBlank() || current.isBlank()) return false
        return compareSemVer(remote, current) > 0
    }

    fun isValidGithubRepo(repo: String): Boolean {
        val trimmed = repo.trim()
        if (!REPO_REGEX.matches(trimmed)) return false
        val parts = trimmed.split('/')
        return parts.size == 2 && parts.none { it == "." || it == ".." || it.isBlank() }
    }

    fun isAllowedDownloadUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return false
        return runCatching {
            val uri = URI(trimmed)
            uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    fun sanitizeFileName(raw: String): String {
        val leaf = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val replaced = leaf.replace(SAFE_FILE_NAME_REGEX, "_").replace("..", "_")
        return replaced.trim('_').ifBlank { "dsh-muscle-go-bslab.apk" }
    }

    fun parseGitHubReleaseJson(jsonText: String, repo: String): AppReleaseInfo? {
        val json = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) return null
        val tag = json.optString("tag_name", "").trim()
        val version = normalizeVersion(tag)
        if (tag.isBlank() || version.isBlank()) return null

        val rawAssets = json.optJSONArray("assets")
        val assets = mutableListOf<ReleaseAsset>()
        if (rawAssets != null) {
            for (i in 0 until rawAssets.length()) {
                val obj = rawAssets.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                val url = obj.optString("browser_download_url", "").trim()
                val size = obj.optLong("size", -1L).takeIf { it > 0L }
                if (name.isNotBlank() && isAllowedDownloadUrl(url)) {
                    assets += ReleaseAsset(name = name, url = url, sizeBytes = size)
                }
            }
        }

        val apkAsset = PREFERRED_APK_NAMES.firstNotNullOfOrNull { preferred ->
            assets.firstOrNull { it.name.equals(preferred, ignoreCase = true) }
        } ?: assets.firstOrNull { it.name.lowercase().endsWith(".apk") }

        val sha256Asset = apkAsset?.let { apk ->
            assets.firstOrNull { it.name.equals("${apk.name}.sha256", ignoreCase = true) }
        } ?: assets.firstOrNull { it.name.lowercase().endsWith(".sha256") }

        val fallbackHtml = "https://github.com/$repo/releases"
        val htmlUrl = json.optString("html_url", "").trim()
            .takeIf { isAllowedDownloadUrl(it) } ?: fallbackHtml
        val name = json.optString("name", "").trim().ifBlank { tag }
        val body = json.optString("body", "").trim()
        val publishedAt = json.optString("published_at", "").trim().ifBlank { null }

        return AppReleaseInfo(
            version = version,
            tag = tag,
            name = name,
            body = body,
            htmlUrl = htmlUrl,
            apkName = apkAsset?.name,
            apkUrl = apkAsset?.url,
            apkSizeBytes = apkAsset?.sizeBytes,
            sha256Url = sha256Asset?.url,
            publishedAt = publishedAt,
        )
    }

    /**
     * Parses `shasum -a 256` / `sha256sum` output (two spaces, binary `*` prefix, raw 64-char hex,
     * or multi-line files matched by [expectedFileName]). Returns lowercase 64-char hex or null.
     */
    fun parseSha256Text(text: String, expectedFileName: String? = null): String? {
        val entries = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val m = SHA256_LINE_REGEX.matchEntire(line) ?: return@mapNotNull null
                val hash = m.groupValues[1].lowercase()
                val fileName = m.groupValues[2].trim().takeIf { it.isNotEmpty() }
                    ?.substringAfterLast('/')
                    ?.substringAfterLast('\\')
                hash to fileName
            }
            .toList()
        if (entries.isEmpty()) return null
        val target = expectedFileName?.trim()?.takeIf { it.isNotEmpty() }
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
        if (target != null) {
            entries.firstOrNull { it.second != null && it.second.equals(target, ignoreCase = true) }
                ?.let { return it.first }
            if (entries.size == 1 && entries[0].second == null) {
                return entries[0].first
            }
            return null
        }
        return entries.first().first
    }

    fun sha256OfFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun currentVersionName(context: Context): String =
        runCatching {
            val info = if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            info.versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "1.2.8"

    fun sanitizeNotificationText(raw: String, maxChars: Int = 80): String {
        val cleaned = buildString(raw.length) {
            var lastWasSpace = false
            for (ch in raw) {
                when {
                    ch.isISOControl() || ch.isWhitespace() -> {
                        if (isNotEmpty() && !lastWasSpace) {
                            append(' ')
                            lastWasSpace = true
                        }
                    }
                    else -> {
                        append(ch)
                        lastWasSpace = false
                    }
                }
            }
        }.trim()
        if (cleaned.isEmpty() || maxChars <= 0) return ""
        return if (cleaned.length > maxChars) {
            if (maxChars == 1) cleaned.take(1) else cleaned.take(maxChars - 1).trimEnd() + "…"
        } else {
            cleaned
        }
    }

    fun shortSummary(release: AppReleaseInfo, maxChars: Int = 80): String {
        val firstLine = release.body.lineSequence()
            .map { sanitizeNotificationText(it, maxChars = maxChars + 32).trimStart('#', '-', '*', '>', '•', ' ') }
            .firstOrNull { it.isNotBlank() }
        if (firstLine.isNullOrBlank()) return "点击应用内下载并查看更新内容"
        return sanitizeNotificationText(firstLine, maxChars = maxChars)
    }

    internal data class UpdateResponseCheck(
        val accepted: Boolean,
        val expectedLengths: List<Long> = emptyList(),
        val reason: String? = null,
    )

    internal fun validateUpdateDownloadResponse(
        statusCode: Int,
        contentLengthHeader: Long?,
        releaseSizeBytes: Long?,
        contentEncoding: String?,
    ): UpdateResponseCheck {
        if (statusCode != HttpURLConnection.HTTP_OK) {
            return UpdateResponseCheck(false, reason = "安装包下载失败（HTTP $statusCode）")
        }
        val enc = contentEncoding?.trim()?.lowercase().orEmpty()
        if (enc.isNotEmpty() && enc != "identity") {
            return UpdateResponseCheck(false, reason = "不支持压缩传输编码（$enc）")
        }
        if (contentLengthHeader != null && contentLengthHeader <= 0L) {
            return UpdateResponseCheck(false, reason = "响应 Content-Length 非法")
        }
        if (releaseSizeBytes != null && releaseSizeBytes <= 0L) {
            return UpdateResponseCheck(false, reason = "发布资产文件大小非法")
        }
        if (contentLengthHeader != null && releaseSizeBytes != null && contentLengthHeader != releaseSizeBytes) {
            return UpdateResponseCheck(false, reason = "安装包声明长度不一致（响应 $contentLengthHeader，发布信息 $releaseSizeBytes）")
        }
        val lengths = listOfNotNull(contentLengthHeader, releaseSizeBytes).distinct()
        return UpdateResponseCheck(accepted = true, expectedLengths = lengths)
    }

    internal fun verifyUpdateTempFile(
        tempFile: File,
        received: Long,
        expectedLengths: List<Long>,
        expectedSha256: String?,
    ) {
        if (received <= 0L) {
            throw IOException("下载的安装包为空，请重试")
        }
        if (!tempFile.exists() || tempFile.length() != received) {
            throw IOException("安装包写入长度不一致，已保留旧包")
        }
        if (expectedLengths.isEmpty() && expectedSha256 == null) {
            throw IOException("安装包既无声明长度也无 SHA-256 校验，已拒绝覆盖并保留旧包")
        }
        for (expected in expectedLengths) {
            if (received != expected) {
                throw IOException("安装包长度不匹配（预期 $expected，实际 $received），已保留旧包")
            }
        }
        if (expectedSha256 != null) {
            val actual = sha256OfFile(tempFile)
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                throw IllegalStateException("安装包 SHA-256 校验不一致，已自动删除临时文件并保留旧包")
            }
        }
    }

    private fun parseContentLengthHeader(conn: HttpURLConnection): Long? {
        val raw = conn.getHeaderField("Content-Length")?.trim()
        if (!raw.isNullOrEmpty()) {
            return raw.toLongOrNull() ?: -1L
        }
        return conn.contentLengthLong.takeIf { it >= 0L }
    }

    /** Reads any previously cached release without making a network call. */
    fun cachedReleaseIfNewer(context: Context, currentVersion: String = currentVersionName(context)): AppReleaseInfo? {
        val prefs = UpdatePrefs(context)
        val repo = prefs.updateRepo
        if (!isValidGithubRepo(repo) || prefs.cachedReleaseRepo != repo) return null
        val json = prefs.cachedReleaseJson ?: return null
        val release = parseGitHubReleaseJson(json, repo) ?: return null
        return release.takeIf { isNewerVersion(it.tag, currentVersion) }
    }

    suspend fun checkLatest(
        context: Context,
        currentVersion: String = currentVersionName(context),
        force: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val prefs = UpdatePrefs(context)
        val repo = prefs.updateRepo.trim()
        if (!isValidGithubRepo(repo)) {
            return@withContext UpdateCheckResult.Failed("GitHub 仓库格式不正确，请使用 owner/repo")
        }

        val sameRepo = prefs.cachedReleaseRepo == repo
        val cachedJson = if (sameRepo) prefs.cachedReleaseJson else null
        val elapsed = nowMs - prefs.lastCheckMs
        if (!force && cachedJson != null && elapsed in 0L until CHECK_INTERVAL_MS) {
            return@withContext evaluateReleaseJson(cachedJson, repo, currentVersion, fromCache = true)
        }

        val headers = linkedMapOf(
            "Accept" to "application/vnd.github+json",
            "User-Agent" to "DSH-Muscle-Go-bslab/${normalizeVersion(currentVersion)}",
            "X-GitHub-Api-Version" to "2022-11-28",
        )
        val etag = if (!force && sameRepo && cachedJson != null) prefs.etag else null
        if (!etag.isNullOrBlank()) {
            headers["If-None-Match"] = etag
        } else if (force) {
            headers["Cache-Control"] = "no-cache"
        }

        var conn: HttpURLConnection? = null
        try {
            val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
            conn = openHttpsFollowingRedirects(apiUrl, headers, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
            val code = conn.responseCode
            when (code) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> {
                    prefs.lastCheckMs = nowMs
                    if (cachedJson != null) {
                        evaluateReleaseJson(cachedJson, repo, currentVersion, fromCache = true)
                    } else {
                        UpdateCheckResult.UpToDate(normalizeVersion(currentVersion), null, fromCache = true)
                    }
                }
                in 200..299 -> {
                    val body = readStreamLimited(conn.inputStream, MAX_JSON_BYTES).toString(Charsets.UTF_8)
                    val newEtag = conn.getHeaderField("ETag")?.trim()
                    prefs.etag = newEtag
                    prefs.cachedReleaseJson = body
                    prefs.cachedReleaseRepo = repo
                    prefs.lastCheckMs = nowMs
                    evaluateReleaseJson(body, repo, currentVersion, fromCache = false)
                }
                HttpURLConnection.HTTP_FORBIDDEN, 429 ->
                    UpdateCheckResult.Failed("GitHub 接口访问受限（可能触发每小时限流），请稍后再试", code)
                HttpURLConnection.HTTP_NOT_FOUND ->
                    UpdateCheckResult.Failed("尚未在该仓库找到已发布的正式 Release（$repo）", code)
                else ->
                    UpdateCheckResult.Failed("检查更新失败（HTTP $code）", code)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            UpdateCheckResult.Failed(TextLocalization.localizeThrowable(e, "无法连接 GitHub 检查更新"))
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        release: AppReleaseInfo,
        onProgress: (received: Long, total: Long?, bytesPerSec: Long) -> Unit,
        onVerifying: () -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val apkUrl = release.apkUrl?.trim()
            ?: throw IllegalStateException("该版本未附带可直接下载的 APK 安装包")
        if (!isAllowedDownloadUrl(apkUrl)) {
            throw SecurityException("仅允许通过 HTTPS 下载安装包")
        }
        val dir = File(context.cacheDir, "downloads").apply { mkdirs() }
        val safeName = sanitizeFileName("dsh-muscle-go-bslab-${release.version}.apk")
        val dest = File(dir, safeName)
        val tmp = File(dir, "$safeName.${System.nanoTime()}.part")
        val startedAt = System.currentTimeMillis()
        val headers = mapOf(
            "User-Agent" to "DSH-Muscle-Go-bslab/${normalizeVersion(currentVersionName(context))}",
            "Accept-Encoding" to "identity",
        )

        var conn: HttpURLConnection? = null
        try {
            conn = openHttpsFollowingRedirects(apkUrl, headers, CONNECT_TIMEOUT_MS, DOWNLOAD_READ_TIMEOUT_MS)
            val contentLengthHeader = parseContentLengthHeader(conn)
            val check = validateUpdateDownloadResponse(
                statusCode = conn.responseCode,
                contentLengthHeader = contentLengthHeader,
                releaseSizeBytes = release.apkSizeBytes,
                contentEncoding = conn.contentEncoding,
            )
            if (!check.accepted) {
                throw IOException(check.reason ?: "安装包响应校验失败")
            }
            val declaredTotal = check.expectedLengths.firstOrNull()
            var received = 0L
            var lastUiMs = 0L
            onProgress(0L, declaredTotal, 0L)
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { fos ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        if (declaredTotal != null && n.toLong() > declaredTotal - received) {
                            throw IOException("安装包数据超出声明长度，已中止安装并保留旧包")
                        }
                        fos.write(buf, 0, n)
                        received += n
                        val now = System.currentTimeMillis()
                        if (now - lastUiMs >= 100L || (declaredTotal != null && received >= declaredTotal)) {
                            lastUiMs = now
                            val elapsed = (now - startedAt).coerceAtLeast(1L)
                            val bps = (received * 1000L) / elapsed
                            onProgress(received, declaredTotal, bps)
                        }
                    }
                }
            }

            // Verify SHA-256 (when provided) on the temp file BEFORE replacing any existing APK.
            var expectedSha256: String? = null
            val shaUrl = release.sha256Url?.trim()
            if (!shaUrl.isNullOrBlank()) {
                onVerifying()
                if (!isAllowedDownloadUrl(shaUrl)) {
                    throw SecurityException("校验文件地址不是安全的 HTTPS 链接")
                }
                var shaConn: HttpURLConnection? = null
                try {
                    shaConn = openHttpsFollowingRedirects(shaUrl, headers, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
                    val shaCode = shaConn.responseCode
                    if (shaCode != HttpURLConnection.HTTP_OK) {
                        throw IOException("无法下载 SHA-256 校验文件（HTTP $shaCode），已中止安装")
                    }
                    val shaText = readStreamLimited(shaConn.inputStream, MAX_SHA256_BYTES).toString(Charsets.UTF_8)
                    expectedSha256 = parseSha256Text(shaText, release.apkName)
                        ?: throw IllegalStateException("SHA-256 校验文件格式异常，已中止安装")
                } finally {
                    shaConn?.disconnect()
                }
            }

            coroutineContext.ensureActive()
            verifyUpdateTempFile(
                tempFile = tmp,
                received = received,
                expectedLengths = check.expectedLengths,
                expectedSha256 = expectedSha256,
            )
            coroutineContext.ensureActive()
            WorkspaceDownloadEngine.commitTempFileAtomically(tmp, dest)
        } catch (e: CancellationException) {
            if (tmp.exists()) tmp.delete()
            throw e
        } catch (e: Throwable) {
            if (tmp.exists()) tmp.delete()
            throw e
        } finally {
            conn?.disconnect()
            if (tmp.exists()) tmp.delete()
        }

        dest
    }

    private fun evaluateReleaseJson(
        jsonText: String,
        repo: String,
        currentVersion: String,
        fromCache: Boolean,
    ): UpdateCheckResult {
        val release = parseGitHubReleaseJson(jsonText, repo)
            ?: return UpdateCheckResult.UpToDate(normalizeVersion(currentVersion), null, fromCache)
        return if (isNewerVersion(release.tag, currentVersion)) {
            UpdateCheckResult.UpdateAvailable(release, fromCache)
        } else {
            UpdateCheckResult.UpToDate(normalizeVersion(currentVersion), release, fromCache)
        }
    }

    private fun openHttpsFollowingRedirects(
        rawUrl: String,
        headers: Map<String, String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        var currentUrl = rawUrl.trim()
        repeat(MAX_REDIRECTS + 1) { hop ->
            if (!isAllowedDownloadUrl(currentUrl)) {
                throw SecurityException("已阻止不安全的非 HTTPS 链接跳转")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")?.trim()
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("服务器返回空重定向地址（HTTP $code）")
                }
                if (hop >= MAX_REDIRECTS) {
                    throw IOException("重定向次数过多")
                }
                val resolved = URI(currentUrl).resolve(location).toString()
                if (!isAllowedDownloadUrl(resolved)) {
                    throw SecurityException("已阻止跨协议降级重定向")
                }
                currentUrl = resolved
            } else {
                return conn
            }
        }
        throw IOException("重定向次数过多")
    }

    private fun readStreamLimited(input: java.io.InputStream, maxBytes: Int): ByteArray =
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) {
                    throw IOException("响应内容超出安全大小上限")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }

    private data class ReleaseAsset(val name: String, val url: String, val sizeBytes: Long?)
    private data class ParsedSemVer(val core: List<String>, val prerelease: List<String>)

    private fun parseSemVer(raw: String): ParsedSemVer {
        val noMeta = normalizeVersion(raw).substringBefore('+')
        val dashIdx = noMeta.indexOf('-')
        val corePart = if (dashIdx >= 0) noMeta.substring(0, dashIdx) else noMeta
        val prePart = if (dashIdx >= 0) noMeta.substring(dashIdx + 1) else ""
        val core = corePart.split('.').map { it.trim() }.filter { it.isNotEmpty() }
        val pre = if (prePart.isBlank()) emptyList() else prePart.split('.').map { it.trim() }.filter { it.isNotEmpty() }
        return ParsedSemVer(core = core.ifEmpty { listOf("0") }, prerelease = pre)
    }

    private fun compareIdentifier(a: String, b: String): Int {
        val aNum = a.toBigIntegerOrNull()
        val bNum = b.toBigIntegerOrNull()
        return when {
            aNum != null && bNum != null -> aNum.compareTo(bNum)
            aNum != null -> -1
            bNum != null -> 1
            else -> a.compareTo(b)
        }
    }
}
