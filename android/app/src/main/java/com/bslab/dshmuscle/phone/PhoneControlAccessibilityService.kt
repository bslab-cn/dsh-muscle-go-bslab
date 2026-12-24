package com.bslab.dshmuscle.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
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
        if (!pkg.isNullOrBlank()) {
            if (pkg != packageName) lastPackage = pkg
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                PhoneControlBridge.onForegroundPackageChanged(pkg)
            }
        }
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

    private fun activeRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active != null && active.childCount > 0 && active.packageName?.toString() != null) {
            val activeType = runCatching { active.window?.type }.getOrNull()
            val isOwnOverlay = active.packageName?.toString() == packageName &&
                activeType != null && activeType != AccessibilityWindowInfo.TYPE_APPLICATION
            val isA11yOverlay = activeType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            if (!isOwnOverlay && !isA11yOverlay) {
                return active
            }
        }
        val appRoots = runCatching {
            windows.orEmpty()
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null }
                .mapNotNull { it.root }
        }.getOrDefault(emptyList())
        appRoots.lastOrNull { it.childCount > 0 }?.let { return it }
        return active ?: appRoots.lastOrNull()
    }

    private fun isListContainerClass(className: CharSequence?): Boolean {
        val name = className?.toString().orEmpty()
        return name.contains("RecyclerView", ignoreCase = true) ||
            name.contains("ListView", ignoreCase = true) ||
            name.contains("GridView", ignoreCase = true) ||
            name.contains("AbsListView", ignoreCase = true)
    }

    private fun isCompletelyOffscreen(r: Rect, screenW: Int, screenH: Int): Boolean =
        r.width() > 0 && r.height() > 0 && (r.right <= 0 || r.left >= screenW || r.bottom <= 0 || r.top >= screenH)

    private fun isVisibleOnScreen(r: Rect, screenW: Int, screenH: Int): Boolean =
        r.width() > 0 && r.height() > 0 && r.right > 0 && r.left < screenW && r.bottom > 0 && r.top < screenH

    /** 统计子树中拥有独立点击意图的可交互子节点数（预算受控，避免把双开弹窗/底栏误聚成单个节点）。 */
    private fun countDistinctInteractiveDescendants(
        n: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
        depth: Int,
        budget: IntArray,
    ): Int {
        if (depth >= 4 || budget[0] <= 0) return 0
        var count = 0
        val cc = n.childCount
        for (i in 0 until cc) {
            if (budget[0] <= 0 || count >= 2) break
            val c = n.getChild(i) ?: continue
            budget[0]--
            if (!c.isVisibleToUser) continue
            val cr = Rect().also { c.getBoundsInScreen(it) }
            if (isCompletelyOffscreen(cr, screenW, screenH)) continue
            if (c.isEditable || c.isScrollable) {
                count += 2
                break
            }
            if (c.isClickable) {
                val hasOwnLabel = !c.text.isNullOrBlank() || !c.contentDescription.isNullOrBlank() ||
                    PhoneControlProtocol.isMeaningfulViewId(c.viewIdResourceName)
                if (hasOwnLabel || c.childCount > 0) {
                    count++
                    if (count >= 2) break
                }
            } else {
                count += countDistinctInteractiveDescendants(c, screenW, screenH, depth + 1, budget)
            }
        }
        return count
    }

    private fun collectSubtreeLabelsOrdered(
        n: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
        out: MutableList<Triple<Int, Int, String>>,
        depth: Int,
        budget: IntArray,
    ) {
        if (out.size >= 10 || depth > 5 || budget[0] <= 0) return
        if (!n.isVisibleToUser) return
        val r = Rect().also { n.getBoundsInScreen(it) }
        if (isCompletelyOffscreen(r, screenW, screenH)) return
        if (n.isPassword) {
            out.add(Triple(r.top, r.left, PhoneControlProtocol.PASSWORD_PLACEHOLDER))
            return
        }
        n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(Triple(r.top, r.left, it)) }
        n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(Triple(r.top, r.left, it)) }
        val cc = n.childCount
        for (i in 0 until cc) {
            if (out.size >= 10 || budget[0] <= 0) break
            val c = n.getChild(i) ?: continue
            budget[0]--
            collectSubtreeLabelsOrdered(c, screenW, screenH, out, depth + 1, budget)
        }
    }

    /**
     * 获取真实物理全屏尺寸（含状态栏与导航栏）：
     * takeScreenshot / getBoundsInScreen / dispatchGesture 全部使用物理全屏坐标系；
     * 若误用 resources.displayMetrics（扣除了系统栏），视觉 rx/ry 点击会整体往上偏 80–160px 且底部按钮会被裁掉。
     */
    private fun realScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= 30) {
                val b = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
                if (b != null && b.width() > 0 && b.height() > 0) return b.width() to b.height()
            } else {
                val pt = Point()
                @Suppress("DEPRECATION")
                runCatching { wm.defaultDisplay?.getRealSize(pt) }
                if (pt.x > 0 && pt.y > 0) return pt.x to pt.y
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    /** 在发给视觉模型的截屏副本上绘制极淡千分比参考标尺（1..9 对应 100..900），零遮挡辅助精准读数。 */
    private fun drawCoordinateRuler(bmp: Bitmap): Bitmap {
        val mutable = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(mutable)
        val w = mutable.width.toFloat()
        val h = mutable.height.toFloat()
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(36, 255, 59, 48)
            strokeWidth = 1f
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(4f, 6f), 0f)
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(140, 0, 0, 0)
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 255, 230, 0)
            textSize = (minOf(w, h) * 0.032f).coerceIn(10f, 15f)
            isFakeBoldText = true
        }
        val fm = textPaint.fontMetrics
        val textH = fm.descent - fm.ascent
        for (i in 1..9) {
            val frac = i / 10f
            val x = w * frac
            val y = h * frac
            canvas.drawLine(x, 0f, x, h, gridPaint)
            canvas.drawLine(0f, y, w, y, gridPaint)
            val label = i.toString()
            val tw = textPaint.measureText(label)
            // 顶部横向刻度（rx = i*100）
            canvas.drawRect(x - tw / 2f - 2f, 1f, x + tw / 2f + 2f, textH + 2f, bgPaint)
            canvas.drawText(label, x - tw / 2f, 1f - fm.ascent, textPaint)
            // 左侧纵向刻度（ry = i*100）
            canvas.drawRect(1f, y - textH / 2f, tw + 5f, y + textH / 2f, bgPaint)
            canvas.drawText(label, 3f, y - textH / 2f - fm.ascent, textPaint)
        }
        return mutable
    }

    suspend fun observe(includeScreenshot: Boolean, maxNodes: Int): JSONObject {
        val limit = PhoneControlProtocol.clampMaxNodes(maxNodes)
        val (screenW, screenH) = realScreenSize()
        var root = activeRoot()
        if (root == null) {
            delay(250)
            root = activeRoot()
        }
        val out = JSONObject()
        out.put("screen", JSONArray().put(screenW).put(screenH))
        val nodes = JSONArray()
        var truncated = false
        clearNodeCache()
        if (root == null) {
            out.put("package", lastPackage ?: JSONObject.NULL)
            out.put("nodes", nodes).put("truncated", false).put("error", "当前窗口不可读取")
        } else {
            val screenArea = screenW.toLong() * screenH.toLong()
            val maxCardArea = (screenArea * 35L) / 100L
            val maxCardHeight = (screenH * 32) / 100
            var counter = 0
            var visited = 0
            val deadlineMs = SystemClock.elapsedRealtime() + OBSERVE_BUDGET_MS

            fun walk(n: AccessibilityNodeInfo, depth: Int, parentIsList: Boolean) {
                if (truncated || depth > 48) return
                visited++
                if (visited > MAX_OBSERVE_VISITED || (visited and 31 == 0 && SystemClock.elapsedRealtime() > deadlineMs)) {
                    truncated = true
                    return
                }
                val r = Rect().also { n.getBoundsInScreen(it) }
                // 离屏容器（如微信/同花顺 ViewPager 左右未显示标签页）整棵子树直接剪枝
                if (isCompletelyOffscreen(r, screenW, screenH)) return

                var emittedThisNode = false
                if (n.isVisibleToUser && isVisibleOnScreen(r, screenW, screenH)) {
                    val pw = n.isPassword
                    val area = r.width().toLong() * r.height().toLong()
                    val isListItemCandidate = parentIsList && r.width() >= (screenW * 22) / 100 && r.height() >= (screenH * 2) / 100
                    // 复合可点击卡片或 ListView/RecyclerView 列表项（如微信聊天行、同花顺股票行、短信条目）
                    if (!pw && (n.isClickable || isListItemCandidate) && !n.isEditable && !n.isScrollable &&
                        n.childCount > 0 && area in 1L..maxCardArea && r.height() <= maxCardHeight
                    ) {
                        val interactiveCount = countDistinctInteractiveDescendants(n, screenW, screenH, 0, intArrayOf(18))
                        if (interactiveCount <= 1) {
                            val collected = ArrayList<Triple<Int, Int, String>>(8)
                            collectSubtreeLabelsOrdered(n, screenW, screenH, collected, 0, intArrayOf(28))
                            collected.sortWith(compareBy<Triple<Int, Int, String>> { it.first / 28 }.thenBy { it.second })
                            val merged = PhoneControlProtocol.aggregateCardLabels(collected.map { it.third }, maxLen = 96)
                            if (merged.isNotEmpty() || (!n.viewIdResourceName.isNullOrBlank() && PhoneControlProtocol.isMeaningfulViewId(n.viewIdResourceName))) {
                                if (counter >= limit) {
                                    truncated = true
                                    return
                                }
                                counter++
                                val json = PhoneControlProtocol.buildNode(
                                    counter, n.className, merged.ifEmpty { n.text }, n.contentDescription, n.viewIdResourceName,
                                    true, false, false, n.isEnabled, false,
                                    r.left.coerceIn(0, screenW), r.top.coerceIn(0, screenH),
                                    r.right.coerceIn(0, screenW), r.bottom.coerceIn(0, screenH),
                                )
                                nodes.put(json)
                                synchronized(nodeCache) { nodeCache["n$counter"] = AccessibilityNodeInfo.obtain(n) }
                                return
                            }
                        }
                    }
                    if (!emittedThisNode && PhoneControlProtocol.shouldKeepNode(n.text, n.contentDescription, n.isClickable, n.isEditable, n.isScrollable, pw)) {
                        val hasLabel = !n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank()
                        val meaningfulId = PhoneControlProtocol.isMeaningfulViewId(n.viewIdResourceName)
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
                                r.left.coerceIn(0, screenW), r.top.coerceIn(0, screenH),
                                r.right.coerceIn(0, screenW), r.bottom.coerceIn(0, screenH),
                            )
                            nodes.put(json)
                            synchronized(nodeCache) { nodeCache["n$counter"] = AccessibilityNodeInfo.obtain(n) }
                            emittedThisNode = true
                        }
                    }
                }
                val isList = isListContainerClass(n.className)
                val cc = n.childCount
                for (i in 0 until cc) {
                    if (truncated) break
                    val c = n.getChild(i) ?: continue
                    walk(c, depth + 1, isList)
                }
            }
            walk(root, 0, false)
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
            withTimeoutOrNull(4_500L) {
                suspendCancellableCoroutine<Pair<String?, String?>> { cont ->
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
                                    fun encode(maxSide: Int, quality: Int): String {
                                        val scaled = if (longSide > maxSide) {
                                            val f = maxSide.toFloat() / longSide
                                            Bitmap.createScaledBitmap(
                                                soft,
                                                (soft.width * f).toInt().coerceAtLeast(1),
                                                (soft.height * f).toInt().coerceAtLeast(1),
                                                true,
                                            )
                                        } else soft
                                        val annotated = drawCoordinateRuler(scaled)
                                        val bos = ByteArrayOutputStream()
                                        annotated.compress(Bitmap.CompressFormat.JPEG, quality, bos)
                                        if (annotated !== scaled && annotated !== soft) annotated.recycle()
                                        if (scaled !== soft) scaled.recycle()
                                        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                                    }
                                    var b64 = encode(800, 48)
                                    if (b64.length > 78_000) {
                                        b64 = encode(680, 42)
                                    }
                                    if (b64.length > 88_000) {
                                        b64 = encode(600, 38)
                                    }
                                    soft.recycle()
                                    b64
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
            } ?: (null to "截屏超时，已改用控件树")
        } catch (e: Exception) {
            null to "截图不可用：${e.javaClass.simpleName}"
        }
    }

    // ---- guard 上下文 ----

    /** 供护栏评估：当前包名、目标控件文字与屏幕可见文字。 */
    fun guardInput(action: String, params: JSONObject): GuardInput {
        val node = params.optString("nodeId").takeIf { it.isNotBlank() }?.let { synchronized(nodeCache) { nodeCache[it] } }
        var target = node?.let { n ->
            val direct = listOfNotNull(n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }, n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() })
                .joinToString(" ")
            if (direct.isNotBlank()) direct else {
                val sub = ArrayList<String>(6)
                collectSubtreeLabels(n, sub, 0)
                PhoneControlProtocol.aggregateCardLabels(sub, maxLen = 80)
            }
        }
        if (target.isNullOrBlank() && action == "launch_app") {
            target = params.optString("packageName").ifBlank { params.optString("appName") }
        }
        val screen = ArrayList<String>()
        val (screenW, screenH) = realScreenSize()
        activeRoot()?.let {
            collectTexts(
                it,
                screen,
                0,
                screenW,
                screenH,
                intArrayOf(350),
                SystemClock.elapsedRealtime() + 250L,
            )
        }
        return GuardInput(action, currentPackage(), target, screen, params.optString("text").takeIf { it.isNotBlank() })
    }

    private fun collectTexts(
        n: AccessibilityNodeInfo,
        out: MutableList<String>,
        depth: Int,
        screenW: Int,
        screenH: Int,
        budget: IntArray,
        deadlineMs: Long,
    ) {
        if (out.size >= 150 || depth > 24 || budget[0] <= 0) return
        budget[0]--
        if ((budget[0] and 31) == 0 && SystemClock.elapsedRealtime() > deadlineMs) {
            budget[0] = 0
            return
        }
        val r = Rect().also { n.getBoundsInScreen(it) }
        if (isCompletelyOffscreen(r, screenW, screenH)) return
        if (!n.isPassword && n.isVisibleToUser) {
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
            n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
        }
        for (i in 0 until n.childCount) {
            if (out.size >= 150 || budget[0] <= 0) break
            n.getChild(i)?.let { collectTexts(it, out, depth + 1, screenW, screenH, budget, deadlineMs) }
        }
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
                    runCatching { node.refresh() }
                    val label = node.text?.toString() ?: node.contentDescription?.toString() ?: nodeId
                    PhoneControlBridge.postStatus(if (long) "AI 正在长按 $label" else "AI 正在点击 $label")
                    val acted = if (!long) {
                        tryClickNodeOrAncestor(node) || clickCenter(node, false)
                    } else {
                        clickCenter(node, true)
                    }
                    if (!acted) error("点击未生效")
                } else {
                    val (screenW, screenH) = realScreenSize()
                    val (x, y) = resolvePoint(params, screenW, screenH)
                        ?: error("缺少 nodeId、rx/ry 或 x/y")
                    PhoneControlBridge.postStatus(if (long) "AI 正在长按 (${x.toInt()},${y.toInt()})" else "AI 正在点击 (${x.toInt()},${y.toInt()})")
                    if (!gesture(x, y, x, y, if (long) 600 else 50)) error("手势未生效")
                }
            }
            "swipe" -> {
                val d = params.optLong("durationMs", 260).coerceIn(50, 5000)
                val (screenW, screenH) = realScreenSize()
                val (x1, y1, x2, y2) = resolveSwipePoints(params, screenW, screenH)
                    ?: error("缺少滑动坐标（rx1/ry1/rx2/ry2 或 x1/y1/x2/y2）")
                PhoneControlBridge.postStatus("AI 正在滑动")
                val ok = gesture(x1, y1, x2, y2, d)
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

    private fun resolvePoint(params: JSONObject, screenW: Int, screenH: Int): Pair<Float, Float>? {
        val w = screenW.coerceAtLeast(1).toFloat()
        val h = screenH.coerceAtLeast(1).toFloat()
        if (params.has("rx") && params.has("ry")) {
            val rx = params.optDouble("rx", Double.NaN)
            val ry = params.optDouble("ry", Double.NaN)
            if (rx.isFinite() && ry.isFinite()) {
                return (rx.coerceIn(0.0, 1000.0).toFloat() * w / 1000f) to
                    (ry.coerceIn(0.0, 1000.0).toFloat() * h / 1000f)
            }
        }
        if (params.has("x") && params.has("y")) {
            val x = params.optDouble("x", Double.NaN)
            val y = params.optDouble("y", Double.NaN)
            if (x.isFinite() && y.isFinite()) return x.toFloat() to y.toFloat()
        }
        return null
    }

    private fun resolveSwipePoints(params: JSONObject, screenW: Int, screenH: Int): FloatArray? {
        val w = screenW.coerceAtLeast(1).toFloat()
        val h = screenH.coerceAtLeast(1).toFloat()
        if (params.has("rx1") && params.has("ry1") && params.has("rx2") && params.has("ry2")) {
            val rx1 = params.optDouble("rx1", Double.NaN)
            val ry1 = params.optDouble("ry1", Double.NaN)
            val rx2 = params.optDouble("rx2", Double.NaN)
            val ry2 = params.optDouble("ry2", Double.NaN)
            if (rx1.isFinite() && ry1.isFinite() && rx2.isFinite() && ry2.isFinite()) {
                return floatArrayOf(
                    rx1.coerceIn(0.0, 1000.0).toFloat() * w / 1000f,
                    ry1.coerceIn(0.0, 1000.0).toFloat() * h / 1000f,
                    rx2.coerceIn(0.0, 1000.0).toFloat() * w / 1000f,
                    ry2.coerceIn(0.0, 1000.0).toFloat() * h / 1000f,
                )
            }
        }
        if (params.has("x1") && params.has("y1") && params.has("x2") && params.has("y2")) {
            val x1 = params.optDouble("x1", Double.NaN)
            val y1 = params.optDouble("y1", Double.NaN)
            val x2 = params.optDouble("x2", Double.NaN)
            val y2 = params.optDouble("y2", Double.NaN)
            if (x1.isFinite() && y1.isFinite() && x2.isFinite() && y2.isFinite()) {
                return floatArrayOf(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
            }
        }
        return null
    }

    private fun tryClickNodeOrAncestor(node: AccessibilityNodeInfo): Boolean {
        if (node.isEnabled && node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        val (screenW, screenH) = realScreenSize()
        val maxArea = screenW.toLong() * screenH.toLong() / 2L
        var cur = runCatching { node.parent }.getOrNull()
        var hops = 0
        while (cur != null && hops < 3) {
            val r = Rect().also { cur.getBoundsInScreen(it) }
            val area = r.width().toLong().coerceAtLeast(0L) * r.height().toLong().coerceAtLeast(0L)
            if (cur.isEnabled && cur.isClickable && area in 1L..maxArea) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            cur = runCatching { cur.parent }.getOrNull()
            hops++
        }
        return false
    }

    private suspend fun clickCenter(node: AccessibilityNodeInfo, long: Boolean): Boolean {
        runCatching { node.refresh() }
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.width() <= 0 || r.height() <= 0) return false
        return gesture(r.exactCenterX(), r.exactCenterY(), r.exactCenterX(), r.exactCenterY(), if (long) 600 else 50)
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

    fun listInstalledApps(limit: Int = 120): List<InstalledApp> {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = runCatching { pm.queryIntentActivities(launcher, 0) }.getOrDefault(emptyList())
        return infos.asSequence()
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName?.trim().orEmpty()
                if (pkg.isEmpty() || pkg == packageName) return@mapNotNull null
                val label = runCatching { info.loadLabel(pm).toString().trim() }.getOrDefault("")
                InstalledApp(label = label.ifEmpty { pkg }, packageName = pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label }
            .take(limit.coerceIn(1, 200))
            .toList()
    }

    fun listAppsJson(limit: Int = 100): JSONObject {
        val apps = listInstalledApps(limit)
        val arr = JSONArray()
        for (app in apps) {
            arr.put(JSONObject().put("name", app.label).put("package", app.packageName))
        }
        return JSONObject().put("count", apps.size).put("apps", arr)
    }

    private fun launchApp(pkgArg: String, appName: String): String {
        val pm = packageManager
        var pkg = pkgArg.takeIf { it.isNotBlank() }
        if (pkg == null || pm.getLaunchIntentForPackage(pkg) == null) {
            val query = appName.ifBlank { pkgArg }
            val installed = listInstalledApps(200)
            pkg = PhoneAppMatcher.match(query, installed)?.packageName
                ?: resolvePackageByName(query)
                ?: run {
                    val hint = PhoneAppMatcher.formatInstalledSummary(installed, limit = 60)
                    error("未找到应用：$query。手机已装应用：$hint")
                }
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
        val (screenW, screenH) = realScreenSize()
        val w = screenW.toFloat().coerceAtLeast(360f)
        val h = screenH.toFloat().coerceAtLeast(640f)
        val swiped = gesture(w * 0.5f, h * 0.62f, w * 0.5f, h * 0.10f, 200)
        if (!swiped) error("划掉当前应用失败")
        delay(350)
        performGlobalAction(GLOBAL_ACTION_HOME)
        return pkg to false
    }

    private fun resolvePackageByName(name: String): String? {
        val clean = name.trim()
        if (clean.isBlank()) return null
        val pm = packageManager
        KNOWN_APPS.entries.firstOrNull { clean.contains(it.key, ignoreCase = true) }?.value?.let { p ->
            if (pm.getLaunchIntentForPackage(p) != null) return p
        }
        val aliasCandidates = APP_ALIASES.entries
            .firstOrNull { clean.equals(it.key, ignoreCase = true) || clean.contains(it.key, ignoreCase = true) }
            ?.value.orEmpty()
        for (cand in aliasCandidates) {
            if (cand.contains('.') && pm.getLaunchIntentForPackage(cand) != null) return cand
        }
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = pm.queryIntentActivities(launcher, 0)
        val searchTerms = buildList {
            add(clean)
            aliasCandidates.filterNot { it.contains('.') }.forEach(::add)
        }
        for (term in searchTerms) {
            infos.firstOrNull { it.loadLabel(pm).toString().equals(term, ignoreCase = true) }
                ?.activityInfo?.packageName?.let { return it }
        }
        for (term in searchTerms) {
            infos.firstOrNull { it.loadLabel(pm).toString().contains(term, ignoreCase = true) }
                ?.activityInfo?.packageName?.let { return it }
        }
        return null
    }

    companion object {
        private const val MAX_OBSERVE_VISITED = 900
        private const val OBSERVE_BUDGET_MS = 1_800L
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
            "同花顺" to "com.hexin.plat.android",
            "淘宝" to "com.taobao.taobao",
            "抖音" to "com.ss.android.ugc.aweme",
            "美团" to "com.sankuai.meituan",
            "高德" to "com.autonavi.minimap",
            "小红书" to "com.xingin.xhs",
            "哔哩哔哩" to "tv.danmaku.bili",
            "B站" to "tv.danmaku.bili",
            "设置" to "com.android.settings",
        )

        /** 常见口语称呼到真实应用名/系统包名映射（如 vivo 上「短信」实际叫「信息」）。 */
        val APP_ALIASES: Map<String, List<String>> = mapOf(
            "短信" to listOf("com.android.mms", "com.vivo.message", "com.google.android.apps.messaging", "信息", "短信", "消息"),
            "信息" to listOf("com.android.mms", "com.vivo.message", "com.google.android.apps.messaging", "信息", "短信"),
            "电话" to listOf("电话", "拨号"),
            "通讯录" to listOf("联系人", "通讯录"),
            "相册" to listOf("相册", "图库"),
            "图库" to listOf("相册", "图库"),
            "浏览器" to listOf("com.vivo.browser", "com.android.browser", "浏览器", "Chrome"),
            "同花顺" to listOf("com.hexin.plat.android", "同花顺"),
            "东方财富" to listOf("com.eastmoney.android.berlin", "东方财富"),
            "雪球" to listOf("com.xueqiu.android", "雪球"),
        )
    }
}
