package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AppUpdaterTest {

    @Test
    fun normalizeVersionStripsWhitespaceAndLeadingV() {
        assertEquals("1.2.8", AppUpdater.normalizeVersion("1.2.8"))
        assertEquals("1.2.8", AppUpdater.normalizeVersion("v1.2.8"))
        assertEquals("1.2.8", AppUpdater.normalizeVersion("  V1.2.8  "))
        assertEquals("1.2.8-rc1", AppUpdater.normalizeVersion("v1.2.8-rc1"))
        assertEquals("", AppUpdater.normalizeVersion("   "))
    }

    @Test
    fun semVerComparisonAndNewerDetectionHandleEdgeCases() {
        assertTrue(AppUpdater.compareSemVer("1.2.10", "1.2.9") > 0)
        assertTrue(AppUpdater.compareSemVer("1.2.9", "1.2.10") < 0)
        assertTrue(AppUpdater.compareSemVer("1.2.8", "1.2.8-rc1") > 0)
        assertTrue(AppUpdater.compareSemVer("1.2.8-rc.10", "1.2.8-rc.2") > 0)
        assertTrue(AppUpdater.compareSemVer("1.2.8-beta", "1.2.8-alpha") > 0)
        assertEquals(0, AppUpdater.compareSemVer("v1.2.7", "1.2.7"))
        assertEquals(0, AppUpdater.compareSemVer("1.2", "1.2.0"))
        assertEquals(0, AppUpdater.compareSemVer("1.2.8+build.1", "1.2.8+build.2"))

        assertTrue(AppUpdater.isNewerVersion("v1.2.20", "1.2.19"))
        assertFalse(AppUpdater.isNewerVersion("v1.2.20", "1.2.20"))
        assertTrue(AppUpdater.isNewerVersion("v1.2.10", "1.2.9"))
        assertTrue(AppUpdater.isNewerVersion("1.2.8", "1.2.8-rc1"))
        assertFalse(AppUpdater.isNewerVersion("v1.2.7", "1.2.7"))
        assertFalse(AppUpdater.isNewerVersion("v1.2.6", "1.2.8"))
        assertFalse(AppUpdater.isNewerVersion("", "1.2.8"))
        assertFalse(AppUpdater.isNewerVersion("v1.2.9", ""))
    }

    @Test
    fun parseGitHubReleasePrioritizesPreferredApkAndMatchesSha256() {
        val json = """
            {
              "tag_name": "v1.2.8",
              "name": "DSH Muscle Go -bslab v1.2.8",
              "body": "## Highlights\n- Auto update",
              "html_url": "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/tag/v1.2.8",
              "published_at": "2026-12-21T15:00:00Z",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "other.apk",
                  "browser_download_url": "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/download/v1.2.8/other.apk",
                  "size": 100
                },
                {
                  "name": "other.apk.sha256",
                  "browser_download_url": "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/download/v1.2.8/other.apk.sha256",
                  "size": 90
                },
                {
                  "name": "dsh-muscle-go.apk",
                  "browser_download_url": "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/download/v1.2.8/dsh-muscle-go.apk",
                  "size": 200
                },
                {
                  "name": "dsh-muscle-go-bslab.apk",
                  "browser_download_url": "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/download/v1.2.8/dsh-muscle-go-bslab.apk",
                  "size": 6291456
                },
                {
                  "name": "dsh-muscle-go-bslab.apk.sha256",
                  "browser_download_url": "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/download/v1.2.8/dsh-muscle-go-bslab.apk.sha256",
                  "size": 96
                }
              ]
            }
        """.trimIndent()

        val release = AppUpdater.parseGitHubReleaseJson(json, "bslab-cn/dsh-muscle-go-bslab")
        assertNotNull(release)
        release!!
        assertEquals("1.2.8", release.version)
        assertEquals("v1.2.8", release.tag)
        assertEquals("DSH Muscle Go -bslab v1.2.8", release.name)
        assertEquals("dsh-muscle-go-bslab.apk", release.apkName)
        assertEquals(6_291_456L, release.apkSizeBytes)
        assertEquals(
            "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/download/v1.2.8/dsh-muscle-go-bslab.apk",
            release.apkUrl,
        )
        assertEquals(
            "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/download/v1.2.8/dsh-muscle-go-bslab.apk.sha256",
            release.sha256Url,
        )
        assertEquals("2026-12-21T15:00:00Z", release.publishedAt)
    }

    @Test
    fun parseGitHubReleaseFallsBackToLegacyApkAndAnyApkAndIgnoresInsecureUrls() {
        val legacyJson = """
            {
              "tag_name": "v1.2.8",
              "assets": [
                { "name": "dsh-muscle-go.apk", "browser_download_url": "https://example.com/dsh-muscle-go.apk", "size": 5000 },
                { "name": "checksums.sha256", "browser_download_url": "https://example.com/checksums.sha256", "size": 128 }
              ]
            }
        """.trimIndent()
        val legacy = AppUpdater.parseGitHubReleaseJson(legacyJson, "owner/repo")!!
        assertEquals("dsh-muscle-go.apk", legacy.apkName)
        assertEquals("https://example.com/checksums.sha256", legacy.sha256Url)

        val anyJson = """
            {
              "tag_name": "v2.0.0",
              "assets": [
                { "name": "insecure.apk", "browser_download_url": "http://example.com/insecure.apk", "size": 5000 },
                { "name": "custom-release.apk", "browser_download_url": "https://example.com/custom-release.apk", "size": 7000 }
              ]
            }
        """.trimIndent()
        val any = AppUpdater.parseGitHubReleaseJson(anyJson, "owner/repo")!!
        assertEquals("custom-release.apk", any.apkName)
        assertNull(any.sha256Url)
    }

    @Test
    fun parseGitHubReleaseIgnoresDraftAndPrerelease() {
        val draftJson = """{"tag_name":"v1.2.8","draft":true,"prerelease":false,"assets":[]}"""
        val preJson = """{"tag_name":"v1.2.8-rc1","draft":false,"prerelease":true,"assets":[]}"""
        assertNull(AppUpdater.parseGitHubReleaseJson(draftJson, "owner/repo"))
        assertNull(AppUpdater.parseGitHubReleaseJson(preJson, "owner/repo"))
        assertNull(AppUpdater.parseGitHubReleaseJson("{invalid", "owner/repo"))
    }

    @Test
    fun parseSha256TextSupportsStandardBinaryRawAndMultiLineFormats() {
        val h1 = "ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789"
        val h2 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

        assertEquals(h1.lowercase(), AppUpdater.parseSha256Text("$h1  dsh-muscle-go-bslab.apk\n", "dsh-muscle-go-bslab.apk"))
        assertEquals(h1.lowercase(), AppUpdater.parseSha256Text("$h1 *dist/dsh-muscle-go-bslab.apk", "dsh-muscle-go-bslab.apk"))
        assertEquals(h1.lowercase(), AppUpdater.parseSha256Text("  $h1  ", "dsh-muscle-go-bslab.apk"))

        val multi = """
            # SHA256 sums
            $h1  other.apk
            $h2  dsh-muscle-go-bslab.apk
        """.trimIndent()
        assertEquals(h2, AppUpdater.parseSha256Text(multi, "dsh-muscle-go-bslab.apk"))
        assertEquals(h1.lowercase(), AppUpdater.parseSha256Text(multi, "other.apk"))
        assertNull(AppUpdater.parseSha256Text(multi, "missing.apk"))
        assertNull(AppUpdater.parseSha256Text("not-a-hash", "dsh-muscle-go-bslab.apk"))
        assertNull(AppUpdater.parseSha256Text("", "dsh-muscle-go-bslab.apk"))
    }

    @Test
    fun sha256OfFileMatchesKnownDigest() {
        val tmp = File.createTempFile("appupdater-test-", ".bin")
        try {
            tmp.writeBytes("abc".toByteArray(Charsets.UTF_8))
            assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                AppUpdater.sha256OfFile(tmp),
            )
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun repoUrlAndFileNameValidation() {
        assertTrue(AppUpdater.isValidGithubRepo("bslab-cn/dsh-muscle-go-bslab"))
        assertTrue(AppUpdater.isValidGithubRepo("foo.bar/baz_qux-1"))
        assertFalse(AppUpdater.isValidGithubRepo("invalid"))
        assertFalse(AppUpdater.isValidGithubRepo("a/b/c"))
        assertFalse(AppUpdater.isValidGithubRepo("../evil"))
        assertFalse(AppUpdater.isValidGithubRepo("owner/repo with space"))

        assertTrue(AppUpdater.isAllowedDownloadUrl("https://github.com/owner/repo/releases/download/v1.2.8/app.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("http://github.com/owner/repo/app.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("file:///sdcard/app.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("javascript:alert(1)"))
        assertFalse(AppUpdater.isAllowedDownloadUrl(""))

        assertEquals("dsh-muscle-go-bslab-1.2.8.apk", AppUpdater.sanitizeFileName("../../dsh-muscle-go-bslab-1.2.8.apk"))
    }

    @Test
    fun updateResponseValidationAndTempVerificationProtectExistingApk() {
        // Non-200, compressed, negative/zero, and mismatched lengths must be rejected.
        assertFalse(AppUpdater.validateUpdateDownloadResponse(206, 100L, 100L, null).accepted)
        assertFalse(AppUpdater.validateUpdateDownloadResponse(200, 100L, 100L, "gzip").accepted)
        assertFalse(AppUpdater.validateUpdateDownloadResponse(200, 0L, null, null).accepted)
        assertFalse(AppUpdater.validateUpdateDownloadResponse(200, -1L, null, null).accepted)
        assertFalse(AppUpdater.validateUpdateDownloadResponse(200, 99L, 100L, "identity").accepted)

        val ok = AppUpdater.validateUpdateDownloadResponse(200, 100L, 100L, "identity")
        assertTrue(ok.accepted)
        assertEquals(listOf(100L), ok.expectedLengths)

        val dir = kotlin.io.path.createTempDirectory("updater-verify-").toFile()
        try {
            val dest = File(dir, "old.apk").apply { writeBytes("old-apk-bytes".toByteArray()) }
            val tmp = File(dir, "new.part").apply { writeBytes("abc".toByteArray()) }
            val abcSha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

            // Wrong declared length rejected; old dest untouched.
            try {
                AppUpdater.verifyUpdateTempFile(tmp, received = 3L, expectedLengths = listOf(4L), expectedSha256 = abcSha)
                throw AssertionError("expected length mismatch failure")
            } catch (_: Exception) {
                assertEquals("old-apk-bytes", dest.readText())
            }

            // Wrong SHA-256 rejected; old dest untouched.
            try {
                AppUpdater.verifyUpdateTempFile(
                    tmp,
                    received = 3L,
                    expectedLengths = listOf(3L),
                    expectedSha256 = "0".repeat(64),
                )
                throw AssertionError("expected sha256 mismatch failure")
            } catch (_: IllegalStateException) {
                assertEquals("old-apk-bytes", dest.readText())
            }

            // Neither declared length nor SHA-256 must be rejected to protect old dest.
            try {
                AppUpdater.verifyUpdateTempFile(
                    tmp,
                    received = 3L,
                    expectedLengths = emptyList(),
                    expectedSha256 = null,
                )
                throw AssertionError("expected unverifiable download failure")
            } catch (_: Exception) {
                assertEquals("old-apk-bytes", dest.readText())
            }

            // Exact match succeeds and commits atomically over old dest.
            AppUpdater.verifyUpdateTempFile(tmp, received = 3L, expectedLengths = listOf(3L), expectedSha256 = abcSha)
            WorkspaceDownloadEngine.commitTempFileAtomically(tmp, dest)
            assertEquals("abc", dest.readText())
            assertFalse(tmp.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun shortSummaryAndNotificationTextStripControlCharsAndFallbackWithoutFakeVerification() {
        val sample = AppReleaseInfo(
            version = "1.2.9",
            tag = "v1.2.9",
            name = "1.2.9",
            body = "\u0007## 待办来了，\t点开通知\n就能处理。\n\n第二行",
            htmlUrl = "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/tag/v1.2.9",
            apkName = "dsh-muscle-go-bslab.apk",
            apkUrl = "https://example.com/a.apk",
            apkSizeBytes = 10L,
            sha256Url = null,
            publishedAt = null,
        )
        assertEquals("待办来了， 点开通知", AppUpdater.shortSummary(sample))
        assertEquals("1.2.9", AppUpdater.sanitizeNotificationText("1.2.9\u0000\r\n", maxChars = 24))
        assertTrue(AppUpdater.sanitizeNotificationText("这是一段很长很长的更新摘要说明文本", maxChars = 8).endsWith("…"))

        val emptyBody = sample.copy(body = "  \n\t  ")
        val fallback = AppUpdater.shortSummary(emptyBody)
        assertTrue(fallback.isNotBlank())
        assertFalse(fallback.contains("自动校验"))
    }
}
