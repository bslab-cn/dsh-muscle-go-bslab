package com.bslab.dshmuscle.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/** AI 控机无障碍服务：observe 读取控件树，act 执行点击/滑动/输入/全局动作/拉起应用。 */
class PhoneControlAccessibilityService : AccessibilityService() {
    @Volatile private var lastPackage: String? = null
    private val nodeCache = HashMap<String, AccessibilityNodeInfo>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        PhoneControlBridge.onServiceConnectionChanged(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (!pkg.isNullOrBlank() && pkg != packageName) lastPackage = pkg
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        clearNodeCache()
        PhoneControlBridge.onServiceConnectionChanged(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        PhoneControlBridge.onServiceConnectionChanged(false)
        super.onDestroy()
    }

    fun currentPackage(): String? =
        rootInActiveWindow?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: lastPackage

    @Suppress("DEPRECATION")
    private fun clearNodeCache() {
        synchronized(nodeCache) {
            if (Build.VERSION.SDK_INT < 33) nodeCache.values.forEach { runCatching { it.recycle() } }
            nodeCache.clear()
        }
    }

    // ---- observe ----

    suspend fun observe(includeScreenshot: Boolean, maxNodes: Int): JSONObject {
        val limit = PhoneControlProtocol.clampMaxNodes(maxNodes)
        val root = rootInActiveWindow
        val out = JSONObject()
        val nodes = JSONArray()
        var truncated = false
        clearNodeCache()
        if (root == null) {
            out.put("package", lastPackage ?: JSONObject.NULL)
            out.put("nodes", nodes).put("truncated", false).put("error", "当前窗口不可读取")
        } else {
            val dm = resources.displayMetrics
            val screenArea = dm.widthPixels.toLong().coerceAtLeast(1L) * dm.heightPixels.toLong().coerceAtLeast(1L)
            var counter = 0
            fun walk(n: AccessibilityNodeInfo, depth: Int) {
                if (truncated || depth > 60) return
                if (n.isVisibleToUser) {
                    val pw = n.isPassword
                    val r = Rect().also { n.getBoundsInScreen(it) }
                    val area = r.width().toLong().coerceAtLeast(0L) * r.height().toLong().coerceAtLeast(0L)
                    // 复合可点击卡片（如短信条目、股票行）：外层 clickable，文字在子节点里，直接聚合为单个可点节点
                    if (!pw && n.isClickable && !n.isEditable && !n.isScrollable &&
                        n.childCount > 0 && area > 0L && area < screenArea / 2L &&
                        !hasInteractiveDescendant(n, 0)
                    ) {
                        val parts = ArrayList<String>(8)
                        collectSubtreeLabels(n, parts, 0)
                        val merged = PhoneControlProtocol.aggregateCardLabels(parts, maxLen = 96)
                        if (merged.isNotEmpty() || !n.viewIdResourceName.isNullOrBlank()) {
                            if (counter >= limit) {
                                truncated = true
                                return
                            }
                            counter++
                            val json = PhoneControlProtocol.buildNode(
                                counter, n.className, merged.ifEmpty { n.text }, n.contentDescription, n.viewIdResourceName,
                                true, false, false, n.isEnabled, false,
                                r.left, r.top, r.right, r.bottom,
                            )
                            nodes.put(json)
                            synchronized(nodeCache) { nodeCache["n$counter"] = AccessibilityNodeInfo.obtain(n) }
                            return
                        }
                    }
                    if (PhoneControlProtocol.shouldKeepNode(n.text, n.contentDescription, n.isClickable, n.isEditable, n.isScrollable, pw)) {
                        val hasLabel = !n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank()
                        val meaningfulId = PhoneControlProtocol.isMeaningfulViewId(n.viewIdResourceName)
                        // 过滤既无文字又非输入/滚动且无语义 ID 的空壳 clickable 容器，把节点名额留给正文列表
                        val skipEmptyShell = !hasLabel && !pw && !n.isEditable && !n.isScrollable && !meaningfulId
                        if (!skipEmptyShell) {
                            if (counter >= limit) {
                                truncated = true
                                return
                            }
                            counter++
                            val json = PhoneControlProtocol.buildNode(
                                counter, n.className, n.text, n.contentDescription, n.viewIdResourceName,
                                n.isClickable, n.isEditable, n.isScrollable, n.isEnabled, pw,
                                r.left, r.top, r.right, r.bottom,
                            )
                            nodes.put(json)
                            synchronized(nodeCache) { nodeCache["n$counter"] = AccessibilityNodeInfo.obtain(n) }
                        }
                    }
                }
                for (i in 0 until n.childCount) {
                    val c = n.getChild(i) ?: continue
                    walk(c, depth + 1)
                }
            }
            walk(root, 0)
            out.put("package", root.packageName?.toString() ?: JSONObject.NULL)
            out.put("nodes", nodes).put("count", counter).put("truncated", truncated)
        }
        if (includeScreenshot) {
            val shot = captureScreenshot()
            if (shot.first != null) {
                out.put("screenshotBase64", shot.first).put("screenshotMime", "image/jpeg")
            } else {
                out.put("screenshotError", shot.second ?: "截图失败")
            }
        }
        return out
    }

    private suspend fun captureScreenshot(): Pair<String?, String?> {
        if (Build.VERSION.SDK_INT < 30) return null to "系统版本低于 Android 11，不支持无障碍截图"
        return try {
            suspendCancellableCoroutine { cont ->
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            val encoded = runCatching {
                                val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                                    ?: error("empty buffer")
                                val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                                result.hardwareBuffer.close()
                                val longSide = maxOf(soft.width, soft.height)
                                val scaled = if (longSide > 720) {
                                    val f = 720f / longSide
                                    Bitmap.createScaledBitmap(soft, (soft.width * f).toInt().coerceAtLeast(1), (soft.height * f).toInt().coerceAtLeast(1), true)
                                } else soft
                                val bos = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, 65, bos)
                                Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                            }
                            if (cont.isActive) {
                                cont.resume(encoded.getOrNull() to encoded.exceptionOrNull()?.let { "截图编码失败" })
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            val msg = when (errorCode) {
                                ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "当前窗口受保护（FLAG_SECURE），已跳过截图"
                                ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "截图过于频繁"
                                else -> "截图失败（$errorCode）"
                            }
                            if (cont.isActive) cont.resume(null to msg)
                        }
                    },
                )
            }
        } catch (e: Exception) {
            null to "截图不可用：${e.javaClass.simpleName}"
        }
    }

    // ---- guard 上下文 ----

    /** 供护栏评估：当前包名、目标控件文字与屏幕可见文字。 */
    fun guardInput(action: String, params: JSONObject): GuardInput {
        val node = params.optString("nodeId").takeIf { it.isNotBlank() }?.let { synchronized(nodeCache) { nodeCache[it] } }
        var target = node?.let { listOfNotNull(it.text?.toString(), it.contentDescription?.toString()).joinToString(" ") }
        if (target.isNullOrBlank() && action == "launch_app") {
            target = params.optString("packageName").ifBlank { params.optString("appName") }
        }
        val screen = ArrayList<String>()
        rootInActiveWindow?.let { collectTexts(it, screen, 0) }
        return GuardInput(action, currentPackage(), target, screen, params.optString("text").takeIf { it.isNotBlank() })
    }

    private fun collectTexts(n: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
        if (out.size >= 300 || depth > 40) return
        if (!n.isPassword) {
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
            n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { collectTexts(it, out, depth + 1) }
    }

    // ---- act ----

    suspend fun act(action: String, params: JSONObject): JSONObject {
        val data = JSONObject().put("action", action)
        when (action) {
            "click", "long_click" -> {
                val long = action == "long_click"
                val nodeId = params.optString("nodeId")
                if (nodeId.isNotBlank()) {
                    val node = synchronized(nodeCache) { nodeCache[nodeId] } ?: error("找不到节点 $nodeId，请先重新 observe")
                    val label = node.text?.toString() ?: node.contentDescription?.toString() ?: nodeId
                    PhoneControlBridge.postStatus(if (long) "AI 正在长按 $label" else "AI 正在点击 $label")
                    val acted = if (!long && node.isEnabled) {
                        node.performAction(AccessibilityNodeInfo.ACTION_CLICK) ||
                            clickCenter(node, long)
                    } else clickCenter(node, long)
                    if (!acted) error("点击未生效")
                } else {
                    if (!params.has("x") || !params.has("y")) error("缺少 nodeId 或 x/y")
                    val x = params.getDouble("x").toFloat()
                    val y = params.getDouble("y").toFloat()
                    PhoneControlBridge.postStatus(if (long) "AI 正在长按 (${x.toInt()},${y.toInt()})" else "AI 正在点击 (${x.toInt()},${y.toInt()})")
                    if (!gesture(x, y, x, y, if (long) 600 else 60)) error("手势未生效")
                }
            }
            "swipe" -> {
                val d = params.optLong("durationMs", 350).coerceIn(50, 5000)
                PhoneControlBridge.postStatus("AI 正在滑动")
                val ok = gesture(
                    params.getDouble("x1").toFloat(), params.getDouble("y1").toFloat(),
                    params.getDouble("x2").toFloat(), params.getDouble("y2").toFloat(), d,
                )
                if (!ok) error("滑动未生效")
            }
            "input_text" -> {
                val text = params.optString("text")
                val nodeId = params.optString("nodeId")
                val node = if (nodeId.isNotBlank()) {
                    synchronized(nodeCache) { nodeCache[nodeId] } ?: error("找不到节点 $nodeId，请先重新 observe")
                } else {
                    rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: error("当前没有聚焦的输入框")
                }
                PhoneControlBridge.postStatus("AI 正在输入文字")
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) error("目标输入框不支持填入文字")
            }
            "back" -> if (!performGlobalAction(GLOBAL_ACTION_BACK)) error("返回失败")
            "home" -> if (!performGlobalAction(GLOBAL_ACTION_HOME)) error("回到桌面失败")
            "recents" -> if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) error("打开最近任务失败")
            "launch_app" -> {
                val launched = launchApp(params.optString("packageName"), params.optString("appName"))
                data.put("package", launched)
            }
            "close_app" -> {
                val closed = closeCurrentApp()
                data.put("closedPackage", closed.first ?: JSONObject.NULL)
                if (closed.second) data.put("skipped", true)
            }
            else -> error("不支持的动作：$action")
        }
        return data.put("done", true)
    }

    private fun hasInteractiveDescendant(n: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth >= 5) return false
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            if (c.isVisibleToUser && (c.isClickable || c.isEditable || c.isScrollable)) return true
            if (hasInteractiveDescendant(c, depth + 1)) return true
        }
        return false
    }

    private fun collectSubtreeLabels(n: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
        if (out.size >= 12 || depth > 6) return
        if (!n.isVisibleToUser) return
        if (n.isPassword) {
            out.add(PhoneControlProtocol.PASSWORD_PLACEHOLDER)
            return
        }
        n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
        n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            collectSubtreeLabels(c, out, depth + 1)
        }
    }

    private suspend fun clickCenter(node: AccessibilityNodeInfo, long: Boolean): Boolean {
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.width() <= 0 || r.height() <= 0) return false
        return gesture(r.exactCenterX(), r.exactCenterY(), r.exactCenterX(), r.exactCenterY(), if (long) 600 else 60)
    }

    private suspend fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val path = Path().apply {
                moveTo(x1, y1)
                if (x1 != x2 || y1 != y2) lineTo(x2, y2)
            }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1)))
                .build()
            val accepted = dispatchGesture(
                g,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!accepted && cont.isActive) cont.resume(false)
        }

    private fun launchApp(pkgArg: String, appName: String): String {
        val pm = packageManager
        var pkg = pkgArg.takeIf { it.isNotBlank() }
        if (pkg == null || pm.getLaunchIntentForPackage(pkg) == null) {
            val query = appName.ifBlank { pkgArg }
            pkg = resolvePackageByName(query) ?: error("未找到应用：$query")
        }
        val intent = pm.getLaunchIntentForPackage(pkg) ?: error("应用无可启动入口：$pkg")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        PhoneControlBridge.postStatus("AI 正在打开 $pkg")
        startActivity(intent)
        return pkg
    }

    /** 通过系统多任务卡片上滑关闭当前应用，并稳妥回到桌面。 */
    private suspend fun closeCurrentApp(): Pair<String?, Boolean> {
        val pkg = currentPackage().orEmpty()
        val isLauncherOrSelf = pkg.isBlank() || pkg == packageName || pkg.contains("launcher", ignoreCase = true)
        if (isLauncherOrSelf) {
            return (pkg.ifBlank { null }) to true
        }
        PhoneControlBridge.postStatus("AI 正在关闭当前应用")
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) error("打开最近任务失败")
        delay(450)
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(360f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(640f)
        val swiped = gesture(w * 0.5f, h * 0.58f, w * 0.5f, h * 0.14f, 220)
        if (!swiped) error("划掉当前应用失败")
        delay(300)
        performGlobalAction(GLOBAL_ACTION_HOME)
        return pkg to false
    }

    private fun resolvePackageByName(name: String): String? {
        if (name.isBlank()) return null
        KNOWN_APPS.entries.firstOrNull { name.contains(it.key, ignoreCase = true) }?.value?.let { p ->
            if (packageManager.getLaunchIntentForPackage(p) != null) return p
        }
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = packageManager.queryIntentActivities(launcher, 0)
        val exact = infos.firstOrNull { it.loadLabel(packageManager).toString().equals(name, ignoreCase = true) }
        val fuzzy = exact ?: infos.firstOrNull { it.loadLabel(packageManager).toString().contains(name, ignoreCase = true) }
        return fuzzy?.activityInfo?.packageName
    }

    companion object {
        @Volatile var instance: PhoneControlAccessibilityService? = null

        val KNOWN_APPS = mapOf(
            "微信" to "com.tencent.mm",
            "企业微信" to "com.tencent.wework",
            "企微" to "com.tencent.wework",
            "钉钉" to "com.alibaba.android.rimet",
            "飞书" to "com.ss.android.lark",
            "QQ" to "com.tencent.mobileqq",
            "WPS" to "cn.wps.moffice_eng",
            "支付宝" to "com.eg.android.AlipayGphone",
            "设置" to "com.android.settings",
        )
    }
}
