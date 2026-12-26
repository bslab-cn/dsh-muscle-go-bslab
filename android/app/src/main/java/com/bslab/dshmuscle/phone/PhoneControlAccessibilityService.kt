package com.bslab.dshmuscle.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.WeakHashMap
import kotlin.coroutines.resume

/**
 * Android 13 (API 33+) 原生无障碍输入法辅助器：
 * 所有 InputMethod / AccessibilityInputConnection / SurroundingText 类型严格隔离在此对象内，
 * 确保 minSdk=26 设备加载 PhoneControlAccessibilityService 类时零 VerifyError。
 */
@RequiresApi(33)
private object Api33ImeHelper {
    private class ImeHolder(
        val ime: android.accessibilityservice.InputMethod,
        @Volatile var inputStarted: Boolean = false,
    )

    private val holders = WeakHashMap<AccessibilityService, ImeHolder>()

    fun createInputMethod(service: AccessibilityService): android.accessibilityservice.InputMethod {
        val ime = object : android.accessibilityservice.InputMethod(service) {
            override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
                super.onStartInput(attribute, restarting)
                synchronized(holders) {
                    holders[service]?.inputStarted = true
                }
            }

            override fun onFinishInput() {
                super.onFinishInput()
                synchronized(holders) {
                    holders[service]?.inputStarted = false
                }
            }
        }
        synchronized(holders) {
            holders[service] = ImeHolder(ime, false)
        }
        return ime
    }

    fun clear(service: AccessibilityService) {
        synchronized(holders) {
            holders.remove(service)
        }
    }

    private fun holderOf(service: AccessibilityService): ImeHolder? =
        synchronized(holders) { holders[service] }

    fun isInputStarted(service: AccessibilityService): Boolean =
        holderOf(service)?.inputStarted == true

    fun hasActiveConnection(service: AccessibilityService): Boolean =
        runCatching { holderOf(service)?.ime?.currentInputConnection != null }.getOrDefault(false)

    fun clearEditor(service: AccessibilityService): Boolean {
        val ic = runCatching { holderOf(service)?.ime?.currentInputConnection }.getOrNull() ?: return false
        return runCatching {
            runCatching { ic.performContextMenuAction(android.R.id.selectAll) }
            val st1 = runCatching { ic.getSurroundingText(200, 200, 0) }.getOrNull()
            if (st1 != null && st1.selectionEnd > st1.selectionStart) {
                ic.commitText("", 1, null)
            }
            val st2 = runCatching { ic.getSurroundingText(200, 200, 0) }.getOrNull()
            if (st2 != null) {
                val beforeLen = st2.selectionStart.coerceAtLeast(0)
                val afterLen = (st2.text.length - st2.selectionEnd).coerceAtLeast(0)
                if (beforeLen > 0 || afterLen > 0) {
                    ic.deleteSurroundingText(beforeLen, afterLen)
                }
            }
            true
        }.getOrDefault(false)
    }

    fun commitText(
        service: AccessibilityService,
        text: String,
        clearFirst: Boolean,
        targetNode: AccessibilityNodeInfo?,
    ): Boolean {
        val ic = runCatching { holderOf(service)?.ime?.currentInputConnection }.getOrNull() ?: return false
        return runCatching {
            if (clearFirst) {
                runCatching { ic.performContextMenuAction(android.R.id.selectAll) }
                val st1 = runCatching { ic.getSurroundingText(200, 200, 0) }.getOrNull()
                if (st1 != null && st1.selectionEnd > st1.selectionStart) {
                    ic.commitText("", 1, null)
                }
                val st2 = runCatching { ic.getSurroundingText(200, 200, 0) }.getOrNull()
                if (st2 != null) {
                    val beforeLen = st2.selectionStart.coerceAtLeast(0)
                    val afterLen = (st2.text.length - st2.selectionEnd).coerceAtLeast(0)
                    if (beforeLen > 0 || afterLen > 0) {
                        ic.deleteSurroundingText(beforeLen, afterLen)
                    }
                }
                if (targetNode != null && targetNode.isEditable && !targetNode.isPassword) {
                    runCatching { targetNode.refresh() }
                    if (!targetNode.isShowingHintText && !targetNode.text.isNullOrEmpty()) {
                        val emptyArgs = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                        }
                        runCatching { targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, emptyArgs) }
                    }
                }
            }
            ic.commitText(text, 1, null)
            true
        }.getOrDefault(false)
    }

    fun paste(service: AccessibilityService): Boolean {
        val ic = runCatching { holderOf(service)?.ime?.currentInputConnection }.getOrNull() ?: return false
        return runCatching {
            ic.performContextMenuAction(android.R.id.paste)
            true
        }.getOrDefault(false)
    }

    fun performEditorSubmit(service: AccessibilityService): Boolean {
        val holder = holderOf(service) ?: return false
        val ic = runCatching { holder.ime.currentInputConnection }.getOrNull() ?: return false
        val imeOptions = runCatching { holder.ime.currentInputEditorInfo?.imeOptions ?: 0 }.getOrDefault(0)
        val rawAction = imeOptions and EditorInfo.IME_MASK_ACTION
        val actionId = when (rawAction) {
            EditorInfo.IME_ACTION_SEARCH,
            EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_GO,
            EditorInfo.IME_ACTION_DONE,
            EditorInfo.IME_ACTION_NEXT,
            -> rawAction
            else -> EditorInfo.IME_ACTION_SEARCH
        }
        return runCatching {
            ic.performEditorAction(actionId)
            true
        }.getOrDefault(false)
    }
}

/** AI 控机无障碍服务：observe 读取控件树，act 执行点击/滑动/输入/全局动作/拉起应用。 */
class PhoneControlAccessibilityService : AccessibilityService() {
    @Volatile private var lastPackage: String? = null
    @Volatile private var lastUiMutationMs: Long = 0L
    private val nodeCache = HashMap<String, AccessibilityNodeInfo>()

    @Suppress("DEPRECATION")
    override fun onServiceConnected() {
        super.onServiceConnected()
        runCatching {
            serviceInfo?.let { info ->
                var flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_ENHANCED_WEB_ACCESSIBILITY
                if (Build.VERSION.SDK_INT >= 33) {
                    flags = flags or AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR
                }
                info.flags = flags
                serviceInfo = info
            }
        }
        instance = this
        PhoneControlBridge.onServiceConnectionChanged(true)
    }

    @RequiresApi(33)
    override fun onCreateInputMethod(): android.accessibilityservice.InputMethod {
        if (Build.VERSION.SDK_INT >= 33) {
            return Api33ImeHelper.createInputMethod(this)
        }
        throw UnsupportedOperationException("InputMethod requires API 33")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (!pkg.isNullOrBlank()) {
            if (pkg != packageName) {
                lastPackage = pkg
                val et = event.eventType
                if (et == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || et == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                    lastUiMutationMs = SystemClock.elapsedRealtime()
                }
            }
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                PhoneControlBridge.onForegroundPackageChanged(pkg)
            }
        }
    }

    /**
     * 事件驱动界面防抖等待：
     * - 监听无障碍 WINDOW_STATE / WINDOW_CONTENT 变更时间戳，界面停止变动 quietMs 即立刻放行；
     * - 快页面 ~90–150ms 即可推进，慢页面/小程序自动等到渲染收敛（不超过 maxWaitMs），告别固定盲等。
     */
    suspend fun waitForUiSettle(
        sinceMs: Long,
        minWaitMs: Long = 90L,
        maxWaitMs: Long = 650L,
        quietMs: Long = 110L,
        noEventCapMs: Long = 240L,
    ) {
        val safeMin = minWaitMs.coerceAtLeast(30L)
        val safeMax = maxWaitMs.coerceAtLeast(safeMin)
        val start = SystemClock.elapsedRealtime()
        val deadline = start + safeMax
        val noEventDeadline = start + noEventCapMs.coerceIn(safeMin, safeMax)
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val elapsed = now - start
            val mutated = lastUiMutationMs > sinceMs
            if (now >= deadline) break
            if (elapsed >= safeMin) {
                if (mutated && (now - lastUiMutationMs) >= quietMs) break
                if (!mutated && now >= noEventDeadline) break
            }
            delay(30L)
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        clearNodeCache()
        if (Build.VERSION.SDK_INT >= 33) Api33ImeHelper.clear(this)
        PhoneControlBridge.onServiceConnectionChanged(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        if (Build.VERSION.SDK_INT >= 33) Api33ImeHelper.clear(this)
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

    @Suppress("DEPRECATION")
    private fun replaceNodeCache(next: Map<String, AccessibilityNodeInfo>) {
        synchronized(nodeCache) {
            if (Build.VERSION.SDK_INT < 33) nodeCache.values.forEach { runCatching { it.recycle() } }
            nodeCache.clear()
            nodeCache.putAll(next)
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

    /** 统计子树中拥有独立点击意图的可交互子节点数（预算受控，避免把双开弹窗/底栏/问诊单误聚成单个节点）。 */
    private fun countDistinctInteractiveDescendants(
        n: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
        depth: Int,
        budget: IntArray,
    ): Int {
        if (depth >= 7 || budget[0] <= 0) return 0
        var count = 0
        val cc = n.childCount
        for (i in 0 until cc) {
            if (budget[0] <= 0 || count >= 2) break
            val c = n.getChild(i) ?: continue
            budget[0]--
            if (!c.isVisibleToUser) continue
            val cr = Rect().also { c.getBoundsInScreen(it) }
            if (isCompletelyOffscreen(cr, screenW, screenH)) continue
            if (c.isEditable || c.isScrollable || c.isCheckable ||
                PhoneControlProtocol.looksLikeFormOptionOrControl(c.className, c.text, c.contentDescription, c.isCheckable)
            ) {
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

    /**
     * 计算 16x16 亮度均值感知指纹（64 位十六进制字符串，耗时 <2ms）：
     * 供电脑端在微信小程序 / WebView / 自绘页面精准判别画面是否真的发生变化，彻底避免树不变就误报卡死。
     */
    private fun computePixelSig(bmp: Bitmap): String {
        val tiny = Bitmap.createScaledBitmap(bmp, 16, 16, true)
        val pixels = IntArray(256)
        tiny.getPixels(pixels, 0, 16, 0, 0, 16, 16)
        if (tiny !== bmp) tiny.recycle()
        val luma = IntArray(256)
        var sum = 0L
        for (i in 0 until 256) {
            val c = pixels[i]
            val y = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
            luma[i] = y
            sum += y
        }
        val avg = (sum / 256L).toInt()
        val hex = CharArray(64)
        val digits = "0123456789abcdef"
        for (n in 0 until 64) {
            var nibble = 0
            val base = n * 4
            if (luma[base] >= avg) nibble = nibble or 8
            if (luma[base + 1] >= avg) nibble = nibble or 4
            if (luma[base + 2] >= avg) nibble = nibble or 2
            if (luma[base + 3] >= avg) nibble = nibble or 1
            hex[n] = digits[nibble]
        }
        return String(hex)
    }

    /**
     * 在发给视觉模型的截屏副本上绘制三层零干扰精准辅助：
     * 1. 顶部/左侧 1–9 千分比参考标尺与淡虚线网格（1=100..9=900）；
     * 2. SoM（Set-of-Mark）可交互控件角标 [1][2]... 与控件树 n1/n2 一一对应（自动防重叠避让）；
     * 3. 若提供了上一次失误落点 (lastTapRx, lastTapRy)，绘制醒目红十字 ⊕(上次) 供模型秒级纠偏。
     */
    private fun drawCoordinateRuler(
        bmp: Bitmap,
        nodes: JSONArray?,
        screenW: Int,
        screenH: Int,
        lastTapRx: Double? = null,
        lastTapRy: Double? = null,
    ): Bitmap {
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
            canvas.drawRect(x - tw / 2f - 2f, 1f, x + tw / 2f + 2f, textH + 2f, bgPaint)
            canvas.drawText(label, x - tw / 2f, 1f - fm.ascent, textPaint)
            canvas.drawRect(1f, y - textH / 2f, tw + 5f, y + textH / 2f, bgPaint)
            canvas.drawText(label, 3f, y - textH / 2f - fm.ascent, textPaint)
        }

        // SoM 控件角标（仅标可点击/可编辑节点，最多 36 个，严格碰撞避让防遮字）
        if (nodes != null && nodes.length() > 0 && screenW > 0 && screenH > 0) {
            val sx = w / screenW.toFloat()
            val sy = h / screenH.toFloat()
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(115, 0, 176, 255)
                strokeWidth = 1.2f
                style = Paint.Style.STROKE
            }
            val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(190, 12, 32, 68)
                style = Paint.Style.FILL
            }
            val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = (minOf(w, h) * 0.025f).coerceIn(9f, 12.5f)
                isFakeBoldText = true
            }
            val tfm = tagTextPaint.fontMetrics
            val tagH = (tfm.descent - tfm.ascent) + 3f
            val placed = ArrayList<android.graphics.RectF>(36)
            var drawn = 0
            for (i in 0 until nodes.length()) {
                if (drawn >= 36) break
                val n = nodes.optJSONObject(i) ?: continue
                if (!n.optBoolean("clickable", false) &&
                    !n.optBoolean("editable", false) &&
                    !n.optBoolean("checkable", false) &&
                    n.optString("role").isBlank()
                ) continue
                val id = n.optString("id")
                val num = id.removePrefix("n")
                if (num.isEmpty()) continue
                val b = n.optJSONArray("bounds") ?: continue
                if (b.length() != 4) continue
                val l = (b.optDouble(0) * sx).toFloat().coerceIn(0f, w)
                val t = (b.optDouble(1) * sy).toFloat().coerceIn(0f, h)
                val r = (b.optDouble(2) * sx).toFloat().coerceIn(0f, w)
                val bt = (b.optDouble(3) * sy).toFloat().coerceIn(0f, h)
                val bw = r - l
                val bh = bt - t
                if (bw < 10f || bh < 10f || (bw > w * 0.92f && bh > h * 0.45f)) continue
                val tw = tagTextPaint.measureText(num) + 6f
                val tagLeft = l.coerceIn(14f, (w - tw - 2f).coerceAtLeast(14f))
                val tagTop = t.coerceIn(14f, (h - tagH - 2f).coerceAtLeast(14f))
                val rect = android.graphics.RectF(tagLeft, tagTop, tagLeft + tw, tagTop + tagH)
                if (placed.any { android.graphics.RectF.intersects(it, rect) }) continue
                placed.add(rect)
                canvas.drawRect(l, t, r, bt, boxPaint)
                canvas.drawRoundRect(rect, 3f, 3f, tagBgPaint)
                canvas.drawText(num, tagLeft + 3f, tagTop + 1.5f - tfm.ascent, tagTextPaint)
                drawn++
            }
        }

        // 上一次失误落点红十字 ⊕ 回显
        if (lastTapRx != null && lastTapRy != null && lastTapRx.isFinite() && lastTapRy.isFinite()) {
            val cx = (lastTapRx.coerceIn(0.0, 1000.0) / 1000.0 * w).toFloat()
            val cy = (lastTapRy.coerceIn(0.0, 1000.0) / 1000.0 * h).toFloat()
            val ringR = (minOf(w, h) * 0.036f).coerceIn(11f, 18f)
            val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(245, 255, 36, 36)
                strokeWidth = 2.6f
                style = Paint.Style.STROKE
            }
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(245, 255, 36, 36)
                style = Paint.Style.FILL
            }
            val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(220, 255, 255, 255)
                strokeWidth = 4.6f
                style = Paint.Style.STROKE
            }
            canvas.drawCircle(cx, cy, ringR, haloPaint)
            canvas.drawCircle(cx, cy, ringR, crossPaint)
            canvas.drawLine(cx - ringR * 1.45f, cy, cx + ringR * 1.45f, cy, crossPaint)
            canvas.drawLine(cx, cy - ringR * 1.45f, cx, cy + ringR * 1.45f, crossPaint)
            canvas.drawCircle(cx, cy, 3f, dotPaint)
            val lbl = "上次"
            val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = (minOf(w, h) * 0.028f).coerceIn(10f, 13f)
                isFakeBoldText = true
            }
            val lfm = lblPaint.fontMetrics
            val lw = lblPaint.measureText(lbl) + 8f
            val lh = (lfm.descent - lfm.ascent) + 4f
            val lx = (cx + ringR + 4f).let { if (it + lw > w - 4f) (cx - ringR - lw - 4f).coerceAtLeast(4f) else it }
            val ly = (cy - lh / 2f).coerceIn(16f, (h - lh - 4f).coerceAtLeast(16f))
            val lblBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(225, 210, 24, 24)
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(android.graphics.RectF(lx, ly, lx + lw, ly + lh), 4f, 4f, lblBg)
            canvas.drawText(lbl, lx + 4f, ly + 2f - lfm.ascent, lblPaint)
        }
        return mutable
    }

    suspend fun observe(
        includeScreenshot: Boolean,
        maxNodes: Int,
        lastTapRx: Double? = null,
        lastTapRy: Double? = null,
    ): JSONObject {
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
        if (root == null) {
            // 窗口切换瞬态读不到根节点时保留上一帧缓存，避免紧随其后的 click(nodeId) 误报找不到节点
            out.put("package", lastPackage ?: JSONObject.NULL)
            out.put("nodes", nodes).put("truncated", false).put("error", "当前窗口不可读取")
        } else {
            val nextCache = HashMap<String, AccessibilityNodeInfo>(64)
            val rootPkg = root.packageName?.toString()
            val screenArea = screenW.toLong() * screenH.toLong()
            val maxCardArea = (screenArea * 35L) / 100L
            val maxListCardHeight = (screenH * 32) / 100
            val maxNonListCardHeight = (screenH * 16) / 100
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
                    val clampedL = r.left.coerceIn(0, screenW)
                    val clampedT = r.top.coerceIn(0, screenH)
                    val clampedR = r.right.coerceIn(0, screenW)
                    val clampedB = r.bottom.coerceIn(0, screenH)
                    val isTopBandCandidate = !pw &&
                        (n.isClickable || n.isEditable) &&
                        clampedT >= 0 && clampedB <= (screenH * 22) / 100 && clampedT <= (screenH * 16) / 100
                    val topSubtreeHint = if (isTopBandCandidate && n.childCount > 0) {
                        val hintList = ArrayList<Triple<Int, Int, String>>(6)
                        collectSubtreeLabelsOrdered(n, screenW, screenH, hintList, 0, intArrayOf(12))
                        hintList.sortWith(compareBy<Triple<Int, Int, String>> { it.first / 28 }.thenBy { it.second })
                        PhoneControlProtocol.aggregateCardLabels(hintList.map { it.third }, maxLen = 64)
                    } else ""
                    val semanticRole = if (!pw) {
                        PhoneControlProtocol.inferSemanticRole(
                            rootPkg, n.className, n.text, n.contentDescription, n.viewIdResourceName,
                            n.isClickable, n.isEditable, n.isCheckable,
                            clampedL, clampedT, clampedR, clampedB, screenW, screenH, topSubtreeHint,
                        )
                    } else null
                    val isListItemCandidate = parentIsList && r.width() >= (screenW * 22) / 100 && r.height() >= (screenH * 2) / 100
                    val maxCardHeight = if (parentIsList) maxListCardHeight else maxNonListCardHeight
                    // 复合可点击卡片或 ListView/RecyclerView 列表项（如微信聊天行、同花顺股票行、短信条目、顶部伪搜索栏）
                    if (!pw && (n.isClickable || isListItemCandidate) && !n.isEditable && !n.isScrollable && !n.isCheckable &&
                        n.childCount > 0 && area in 1L..maxCardArea && r.height() <= maxCardHeight
                    ) {
                        val interactiveCount = countDistinctInteractiveDescendants(n, screenW, screenH, 0, intArrayOf(40))
                        if (interactiveCount <= 1) {
                            val collected = ArrayList<Triple<Int, Int, String>>(8)
                            collectSubtreeLabelsOrdered(n, screenW, screenH, collected, 0, intArrayOf(28))
                            collected.sortWith(compareBy<Triple<Int, Int, String>> { it.first / 28 }.thenBy { it.second })
                            val merged = PhoneControlProtocol.aggregateCardLabels(collected.map { it.third }, maxLen = 96)
                            if (merged.isNotEmpty() || semanticRole != null || (!n.viewIdResourceName.isNullOrBlank() && PhoneControlProtocol.isMeaningfulViewId(n.viewIdResourceName))) {
                                if (counter >= limit) {
                                    truncated = true
                                    return
                                }
                                counter++
                                val json = PhoneControlProtocol.buildNode(
                                    counter, n.className, merged.ifEmpty { n.text }, n.contentDescription, n.viewIdResourceName,
                                    true, false, false, n.isEnabled, false,
                                    clampedL, clampedT, clampedR, clampedB,
                                    checkable = n.isCheckable,
                                    checked = n.isChecked,
                                    selected = n.isSelected,
                                    role = semanticRole,
                                )
                                nodes.put(json)
                                nextCache["n$counter"] = AccessibilityNodeInfo.obtain(n)
                                return
                            }
                        }
                    }
                    if (!emittedThisNode && (PhoneControlProtocol.shouldKeepNode(n.text, n.contentDescription, n.isClickable, n.isEditable, n.isScrollable, pw, n.isCheckable) || semanticRole != null)) {
                        val hasLabel = !n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank()
                        val meaningfulId = PhoneControlProtocol.isMeaningfulViewId(n.viewIdResourceName)
                        val skipEmptyShell = !hasLabel && !pw && !n.isEditable && !n.isScrollable && !n.isCheckable && semanticRole == null && !meaningfulId
                        if (!skipEmptyShell) {
                            if (counter >= limit) {
                                truncated = true
                                return
                            }
                            counter++
                            val displayText: CharSequence? = if (semanticRole == "搜索框" && n.text.isNullOrBlank() && topSubtreeHint.isNotBlank()) {
                                topSubtreeHint
                            } else {
                                n.text
                            }
                            val json = PhoneControlProtocol.buildNode(
                                counter, n.className, displayText, n.contentDescription, n.viewIdResourceName,
                                n.isClickable, n.isEditable, n.isScrollable, n.isEnabled, pw,
                                clampedL, clampedT, clampedR, clampedB,
                                checkable = n.isCheckable,
                                checked = n.isChecked,
                                selected = n.isSelected,
                                role = semanticRole,
                            )
                            nodes.put(json)
                            nextCache["n$counter"] = AccessibilityNodeInfo.obtain(n)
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
            replaceNodeCache(nextCache)
            out.put("package", root.packageName?.toString() ?: JSONObject.NULL)
            out.put("nodes", nodes).put("count", counter).put("truncated", truncated)
        }
        if (includeScreenshot) {
            val shot = captureScreenshot(nodes, screenW, screenH, lastTapRx, lastTapRy)
            if (shot.base64 != null) {
                out.put("screenshotBase64", shot.base64).put("screenshotMime", "image/jpeg")
                shot.pixelSig?.let { out.put("pixelSig", it) }
            } else {
                out.put("screenshotError", shot.error ?: "截图失败")
            }
        }
        return out
    }

    private data class ScreenshotCapture(val base64: String?, val pixelSig: String?, val error: String?)

    private suspend fun captureScreenshot(
        nodes: JSONArray?,
        screenW: Int,
        screenH: Int,
        lastTapRx: Double?,
        lastTapRy: Double?,
    ): ScreenshotCapture {
        if (Build.VERSION.SDK_INT < 30) return ScreenshotCapture(null, null, "系统版本低于 Android 11，不支持无障碍截图")
        return try {
            withTimeoutOrNull(4_500L) {
                suspendCancellableCoroutine<ScreenshotCapture> { cont ->
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        Dispatchers.Default.asExecutor(),
                        object : TakeScreenshotCallback {
                            override fun onSuccess(result: ScreenshotResult) {
                                val encoded = runCatching {
                                    val soft = result.hardwareBuffer.use { hwBuf ->
                                        if (!cont.isActive) return
                                        val hw = Bitmap.wrapHardwareBuffer(hwBuf, result.colorSpace)
                                            ?: error("empty buffer")
                                        try {
                                            hw.copy(Bitmap.Config.ARGB_8888, false) ?: error("copy failed")
                                        } finally {
                                            hw.recycle()
                                        }
                                    }
                                    try {
                                        val pixelSig = runCatching { computePixelSig(soft) }.getOrNull()
                                        val longSide = maxOf(soft.width, soft.height)
                                        val scaled = if (longSide > SHOT_INITIAL_MAX_SIDE) {
                                            val f = SHOT_INITIAL_MAX_SIDE.toFloat() / longSide
                                            Bitmap.createScaledBitmap(
                                                soft,
                                                (soft.width * f).toInt().coerceAtLeast(1),
                                                (soft.height * f).toInt().coerceAtLeast(1),
                                                true,
                                            )
                                        } else soft
                                        try {
                                            val annotated = drawCoordinateRuler(scaled, nodes, screenW, screenH, lastTapRx, lastTapRy)
                                            try {
                                                val bos = ByteArrayOutputStream(64 * 1024)
                                                annotated.compress(Bitmap.CompressFormat.JPEG, SHOT_INITIAL_QUALITY, bos)
                                                if (nextScreenshotCompressAction(bos.size(), stage = 0) == ScreenshotCompressAction.RECOMPRESS_QUALITY) {
                                                    bos.reset()
                                                    annotated.compress(Bitmap.CompressFormat.JPEG, SHOT_RECOMPRESS_QUALITY, bos)
                                                    if (nextScreenshotCompressAction(bos.size(), stage = 1) == ScreenshotCompressAction.DOWNSCALE_AND_RECOMPRESS) {
                                                        val annotatedLong = maxOf(annotated.width, annotated.height)
                                                        if (annotatedLong > SHOT_FALLBACK_MAX_SIDE) {
                                                            val f = SHOT_FALLBACK_MAX_SIDE.toFloat() / annotatedLong
                                                            val resized = Bitmap.createScaledBitmap(
                                                                annotated,
                                                                (annotated.width * f).toInt().coerceAtLeast(1),
                                                                (annotated.height * f).toInt().coerceAtLeast(1),
                                                                true,
                                                            )
                                                            try {
                                                                bos.reset()
                                                                resized.compress(Bitmap.CompressFormat.JPEG, SHOT_FALLBACK_QUALITY, bos)
                                                            } finally {
                                                                if (resized !== annotated) resized.recycle()
                                                            }
                                                        }
                                                    }
                                                }
                                                val b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                                                ScreenshotCapture(b64, pixelSig, null)
                                            } finally {
                                                if (annotated !== scaled && annotated !== soft) annotated.recycle()
                                            }
                                        } finally {
                                            if (scaled !== soft) scaled.recycle()
                                        }
                                    } finally {
                                        soft.recycle()
                                    }
                                }
                                if (cont.isActive) {
                                    cont.resume(encoded.getOrElse { ScreenshotCapture(null, null, "截图编码失败") })
                                }
                            }

                            override fun onFailure(errorCode: Int) {
                                val msg = when (errorCode) {
                                    ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "当前窗口受保护（FLAG_SECURE），已跳过截图"
                                    ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "截图过于频繁"
                                    else -> "截图失败（$errorCode）"
                                }
                                if (cont.isActive) cont.resume(ScreenshotCapture(null, null, msg))
                            }
                        },
                    )
                }
            } ?: ScreenshotCapture(null, null, "截屏超时，已改用控件树")
        } catch (e: Exception) {
            ScreenshotCapture(null, null, "截图不可用：${e.javaClass.simpleName}")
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
        if (target.isNullOrBlank()) {
            target = params.optString("fallbackText").takeIf { it.isNotBlank() }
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
                val (screenW, screenH) = realScreenSize()
                if (nodeId.isNotBlank()) {
                    var node = synchronized(nodeCache) { nodeCache[nodeId] }
                    if (node != null) {
                        runCatching { node.refresh() }
                        val checkRect = Rect().also { node.getBoundsInScreen(it) }
                        if (checkRect.width() <= 0 || checkRect.height() <= 0) node = null
                    }
                    if (node == null) {
                        node = findLiveFallbackNode(
                            activeRoot(),
                            params.optString("fallbackViewId"),
                            params.optString("fallbackText"),
                            screenW,
                            screenH,
                        )
                    }
                    var acted = false
                    if (node != null) {
                        val r = Rect().also { node.getBoundsInScreen(it) }
                        if (r.width() > 0 && r.height() > 0 && screenW > 0 && screenH > 0) {
                            val rx = ((r.exactCenterX() / screenW.toFloat()) * 1000f).toInt().coerceIn(0, 1000)
                            val ry = ((r.exactCenterY() / screenH.toFloat()) * 1000f).toInt().coerceIn(0, 1000)
                            data.put("resolvedTap", JSONArray().put(rx).put(ry))
                        }
                        val label = node.text?.toString() ?: node.contentDescription?.toString() ?: nodeId
                        PhoneControlBridge.postStatus(if (long) "AI 正在长按 $label" else "AI 正在点击 $label")
                        acted = if (!long) {
                            tryClickNodeOrAncestor(node) || clickCenter(node, false)
                        } else {
                            clickCenter(node, true)
                        }
                    }
                    if (!acted) {
                        val fallbackPt = resolveFallbackTapPoint(params, screenW, screenH)
                        if (fallbackPt != null) {
                            val (fx, fy) = fallbackPt
                            val rx = ((fx / screenW.coerceAtLeast(1).toFloat()) * 1000f).toInt().coerceIn(0, 1000)
                            val ry = ((fy / screenH.coerceAtLeast(1).toFloat()) * 1000f).toInt().coerceIn(0, 1000)
                            data.put("resolvedTap", JSONArray().put(rx).put(ry))
                            data.put("usedFallbackTap", true)
                            PhoneControlBridge.postStatus(if (long) "AI 正在长按 ($rx,$ry)" else "AI 正在点击 ($rx,$ry)")
                            if (!gesture(fx, fy, fx, fy, if (long) 600 else 50)) error("点击未生效")
                        } else if (node == null) {
                            error("找不到节点 $nodeId，请先重新 observe")
                        } else {
                            error("点击未生效")
                        }
                    }
                } else {
                    val (x, y) = resolvePoint(params, screenW, screenH)
                        ?: error("缺少 nodeId、rx/ry 或 x/y")
                    val rx = ((x / screenW.coerceAtLeast(1).toFloat()) * 1000f).toInt().coerceIn(0, 1000)
                    val ry = ((y / screenH.coerceAtLeast(1).toFloat()) * 1000f).toInt().coerceIn(0, 1000)
                    data.put("resolvedTap", JSONArray().put(rx).put(ry))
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
            "input_text" -> performInputText(params, data)
            "navigate_home" -> performNavigateHome(params, data)
            "open_search" -> performOpenSearch(params, data)
            "back" -> if (!performGlobalAction(GLOBAL_ACTION_BACK)) error("返回失败")
            "home" -> if (!performGlobalAction(GLOBAL_ACTION_HOME)) error("回到桌面失败")
            "recents" -> if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) error("打开最近任务失败")
            "launch_app" -> {
                val launched = launchAppAndEnsureForeground(params.optString("packageName"), params.optString("appName"))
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

    private fun hasActiveImeConnection(): Boolean =
        Build.VERSION.SDK_INT >= 33 && Api33ImeHelper.hasActiveConnection(this)

    private fun isImeInputStarted(): Boolean =
        Build.VERSION.SDK_INT >= 33 && Api33ImeHelper.isInputStarted(this)

    private fun isKeyboardWindowVisible(): Boolean =
        runCatching { windows.orEmpty().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } }.getOrDefault(false)

    private fun refreshValidNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        runCatching { node.refresh() }
        val r = Rect().also { node.getBoundsInScreen(it) }
        return if (r.width() > 0 && r.height() > 0) node else null
    }

    private suspend fun performInputText(
        params: JSONObject,
        data: JSONObject,
        preResolvedNode: AccessibilityNodeInfo? = null,
    ) {
        val text = params.optString("text")
        val clearFirst = params.optBoolean("clearFirst", true)
        val submit = params.optBoolean("submit", false)
        val nodeId = params.optString("nodeId")
        val (screenW, screenH) = realScreenSize()
        PhoneControlBridge.postStatus("AI 正在输入文字")

        var cachedNode = refreshValidNode(preResolvedNode)
            ?: if (nodeId.isNotBlank()) refreshValidNode(synchronized(nodeCache) { nodeCache[nodeId] }) else null
        val fallbackViewId = params.optString("fallbackViewId")
        val fallbackText = params.optString("fallbackText")
        val hasTargetSpec = cachedNode != null ||
            nodeId.isNotBlank() ||
            (params.has("rx") && params.has("ry")) ||
            (params.has("x") && params.has("y")) ||
            (params.has("fallbackRx") && params.has("fallbackRy")) ||
            fallbackText.isNotBlank() ||
            fallbackViewId.isNotBlank()

        // 步骤 A：激活真实输入框（彻底解决京东/淘宝等伪搜索栏 280ms 超时问题）
        val initialFocus = activeRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val needTapActivate = (cachedNode != null && !cachedNode.isEditable) ||
            (hasTargetSpec && initialFocus?.isEditable != true && !isImeInputStarted())
        if (needTapActivate) {
            val isPseudoBar = cachedNode != null && !cachedNode.isEditable
            val tapTargetNode = cachedNode ?: findLiveFallbackNode(
                activeRoot(), fallbackViewId, fallbackText, screenW, screenH, requireEditable = false,
            )
            val tapped = if (tapTargetNode != null) {
                tryClickNodeOrAncestor(tapTargetNode) || clickCenter(tapTargetNode, false)
            } else {
                val pt = resolveFallbackTapPoint(params, screenW, screenH)
                pt != null && gesture(pt.first, pt.second, pt.first, pt.second, 50)
            }
            if (tapped) {
                val pollStart = SystemClock.elapsedRealtime()
                val deadline = pollStart + 1_450L
                while (SystemClock.elapsedRealtime() < deadline) {
                    delay(70)
                    val elapsed = SystemClock.elapsedRealtime() - pollStart
                    if (hasActiveImeConnection()) break
                    if (activeRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) != null) break
                    if (!isPseudoBar || elapsed >= 140L) {
                        if (findFirstVisibleEditable(activeRoot(), screenW, screenH) != null) break
                        if (isKeyboardWindowVisible()) break
                    }
                }
                cachedNode = refreshValidNode(cachedNode)
            }
        }

        var targetNode: AccessibilityNodeInfo? = cachedNode?.takeIf { it.isEditable }
            ?: findLiveFallbackNode(
                activeRoot(), fallbackViewId, fallbackText, screenW, screenH, requireEditable = true,
            )
            ?: activeRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstVisibleEditable(activeRoot(), screenW, screenH)

        if (targetNode != null && !targetNode.isFocused && !hasActiveImeConnection()) {
            runCatching { targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
            delay(70)
            targetNode = refreshValidNode(targetNode) ?: targetNode
            if (!targetNode.isFocused && !hasActiveImeConnection()) {
                if (clickCenter(targetNode, false)) {
                    val deadline = SystemClock.elapsedRealtime() + 650L
                    var cur: AccessibilityNodeInfo? = targetNode
                    while (SystemClock.elapsedRealtime() < deadline) {
                        delay(70)
                        if (hasActiveImeConnection() || isKeyboardWindowVisible()) break
                        cur = refreshValidNode(cur)
                        if (cur?.isFocused == true) break
                    }
                    targetNode = cur
                }
            }
        }

        // 步骤 B：三级真输入 + 读回校验
        var filled = false
        // 第 1 级：Android 13+ AccessibilityInputConnection 原生字符流直通
        if (Build.VERSION.SDK_INT >= 33 && Api33ImeHelper.hasActiveConnection(this)) {
            if (Api33ImeHelper.commitText(this, text, clearFirst, targetNode)) {
                delay(70)
                filled = true
                data.put("inputMethod", "a11y_ime")
            }
        }

        // 第 2 级：ACTION_SET_TEXT + 真实读回校验
        if (!filled) {
            targetNode = refreshValidNode(targetNode)
                ?: activeRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: findFirstVisibleEditable(activeRoot(), screenW, screenH)
            if (targetNode != null) {
                runCatching { targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
                val existing = if (clearFirst || targetNode.isShowingHintText || targetNode.isPassword) {
                    ""
                } else {
                    targetNode.text?.toString().orEmpty()
                }
                val newText = if (clearFirst) text else existing + text
                val setArgs = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
                }
                if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)) {
                    delay(60)
                    runCatching { targetNode.refresh() }
                    val verified = if (targetNode.isPassword) {
                        true
                    } else {
                        val after = targetNode.text?.toString().orEmpty()
                        if (text.isEmpty()) after.isEmpty() || targetNode.isShowingHintText else after.contains(text)
                    }
                    if (verified) {
                        filled = true
                        data.put("inputMethod", "set_text")
                    }
                }
            }
        }

        // 第 3 级：ClipboardManager + ACTION_PASTE 粘贴兜底
        if (!filled) {
            val clipboard = getSystemService(ClipboardManager::class.java)
            if (clipboard != null) {
                runCatching { clipboard.setPrimaryClip(ClipData.newPlainText("dsh_input", text)) }
                if (clearFirst) {
                    if (Build.VERSION.SDK_INT >= 33 && Api33ImeHelper.hasActiveConnection(this)) {
                        Api33ImeHelper.clearEditor(this)
                    }
                    targetNode?.let { n ->
                        runCatching { n.refresh() }
                        if (n.isEditable && !n.isPassword && !n.isShowingHintText && !n.text.isNullOrEmpty()) {
                            val emptyArgs = Bundle().apply {
                                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                            }
                            runCatching { n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, emptyArgs) }
                        }
                    }
                }
                val pasted = (Build.VERSION.SDK_INT >= 33 && Api33ImeHelper.paste(this)) ||
                    (targetNode?.performAction(AccessibilityNodeInfo.ACTION_PASTE) == true)
                if (pasted) {
                    delay(60)
                    filled = true
                    data.put("inputMethod", "clipboard_paste")
                }
            }
        }

        if (!filled) {
            if (nodeId.isNotBlank() && cachedNode == null && targetNode == null) {
                error("找不到输入框节点 $nodeId，请先点击搜索框或重新 observe")
            }
            error("目标输入框不支持填入文字")
        }

        // 步骤 C：submit == true 一键回车搜索/提交
        // 严禁用 lastUiMutationMs 猜测回车是否生效：输入文字后京东/淘宝弹下拉联想词会刷新窗口时间戳，
        // 旧逻辑会误判「已跳转」而漏点右上角「搜索」按钮！改为实查屏幕上是否仍存在搜索提交按钮。
        if (submit) {
            var submittedViaIme = false
            if (Build.VERSION.SDK_INT >= 33 && Api33ImeHelper.hasActiveConnection(this)) {
                submittedViaIme = Api33ImeHelper.performEditorSubmit(this)
                if (submittedViaIme) delay(160)
            }
            if (Build.VERSION.SDK_INT >= 30) {
                val enterTarget = refreshValidNode(targetNode)
                    ?: activeRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (enterTarget != null && findSearchSubmitButton(screenW, screenH) != null) {
                    runCatching { enterTarget.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) }
                    delay(180)
                }
            } else if (!submittedViaIme) {
                delay(120)
            }
            // 若「搜索」按钮仍停留在屏幕上（说明软键盘回车未触发跳转或仅收起键盘），直接精准点按搜索按钮物理中心
            val submitBtn = findSearchSubmitButton(screenW, screenH)
            if (submitBtn != null) {
                val clicked = tryTightClickOrCenter(submitBtn, screenW, screenH)
                if (clicked) {
                    delay(220)
                    // 双重保险：部分自绘控件吞掉 ACTION_CLICK，若搜索按钮与输入框仍在原处，强制补一次真实物理坐标点击
                    val stillBtn = findSearchSubmitButton(screenW, screenH)
                    val stillFocusedEdit = activeRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isEditable == true
                    if (stillBtn != null && stillFocusedEdit) {
                        clickCenter(stillBtn, false)
                        delay(220)
                    }
                }
            }
            data.put("submitted", true)
        }
    }

    /**
     * 紧凑按钮安全点击：仅当节点自身可点击且尺寸紧凑（非整条搜索栏或全屏开屏广告容器）时才尝试 ACTION_CLICK，
     * 否则一律直接点击该节点真实物理中心坐标，彻底杜绝往父节点冒泡误点整条搜索框或误点开屏广告大图！
     */
    private suspend fun tryTightClickOrCenter(
        node: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        runCatching { node.refresh() }
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.width() <= 0 || r.height() <= 0) return false
        val isCompact = r.width() <= (screenW * 36) / 100 && r.height() <= (screenH * 12) / 100
        if (isCompact && node.isEnabled && node.isClickable) {
            if (clickCenter(node, false)) return true
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        return clickCenter(node, false)
    }

    private fun findSearchSubmitButton(screenW: Int, screenH: Int): AccessibilityNodeInfo? {
        val exactLabels = setOf("搜索", "search", "查找", "前往", "搜全站", "搜本店")
        val submitViewIdTails = setOf("search_btn", "btn_search", "tv_search", "search_tv", "search_button")
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        fun scan(root: AccessibilityNodeInfo?, isImeWindow: Boolean) {
            if (root == null) return
            val budget = intArrayOf(240)
            fun walk(n: AccessibilityNodeInfo, depth: Int) {
                if (depth > 24 || budget[0] <= 0) return
                budget[0]--
                val r = Rect().also { n.getBoundsInScreen(it) }
                if (isCompletelyOffscreen(r, screenW, screenH)) return
                if (n.isVisibleToUser && n.isEnabled && !n.isEditable && isVisibleOnScreen(r, screenW, screenH)) {
                    val t = n.text?.toString()?.replace(Regex("\\s+"), "")?.lowercase().orEmpty()
                    val d = n.contentDescription?.toString()?.replace(Regex("\\s+"), "")?.lowercase().orEmpty()
                    val vidTail = n.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
                    val rx = ((r.exactCenterX() / screenW.coerceAtLeast(1).toFloat()) * 1000f).toInt()
                    val ry = ((r.exactCenterY() / screenH.coerceAtLeast(1).toFloat()) * 1000f).toInt()
                    val isCompactBtn = r.width() in 12..((screenW * 35) / 100) && r.height() in 12..((screenH * 11) / 100)
                    val labelMatch = t in exactLabels || d in exactLabels
                    val idMatch = !isImeWindow && ry < 220 && rx > 740 && vidTail in submitViewIdTails
                    if (isCompactBtn && (labelMatch || idMatch)) {
                        val score = when {
                            !isImeWindow && ry < 220 && rx > 720 -> 120
                            isImeWindow || (ry > 620 && rx > 700) -> 70
                            else -> 15
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestNode = n
                        }
                    }
                }
                for (i in 0 until n.childCount) {
                    if (budget[0] <= 0) break
                    n.getChild(i)?.let { walk(it, depth + 1) }
                }
            }
            walk(root, 0)
        }

        scan(activeRoot(), isImeWindow = false)
        runCatching {
            windows.orEmpty()
                .filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.root != null }
                .forEach { scan(it.root, isImeWindow = true) }
        }
        return bestNode
    }

    private data class HomeScreenState(
        val atHome: Boolean,
        val homeTabNode: AccessibilityNodeInfo?,
        val topLeftBackNode: AccessibilityNodeInfo?,
        val searchEntryNode: AccessibilityNodeInfo?,
        val skipAdNode: AccessibilityNodeInfo?,
        val nodeCount: Int,
        val fingerprint: String,
    )

    private fun inspectHomeAndSearchState(
        root: AccessibilityNodeInfo?,
        targetPkg: String,
        screenW: Int,
        screenH: Int,
    ): HomeScreenState {
        if (root == null) return HomeScreenState(false, null, null, null, null, 0, "")
        var homeTab: AccessibilityNodeInfo? = null
        var homeTabSelected = false
        var hasOtherMainTab = false
        var topLeftBack: AccessibilityNodeInfo? = null
        var topLeftBackScore = Int.MIN_VALUE
        var editableSearch: AccessibilityNodeInfo? = null
        var roleSearch: AccessibilityNodeInfo? = null
        var iconSearch: AccessibilityNodeInfo? = null
        var skipAd: AccessibilityNodeInfo? = null
        var nodeCount = 0
        val fpLabels = ArrayList<String>(8)
        val mainTabOthers = setOf("我的", "购物车", "分类", "消息", "发现", "订单", "关注", "同城", "购物", "我")
        val budget = intArrayOf(360)

        fun scan(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 28 || budget[0] <= 0) return
            budget[0]--
            val r = Rect().also { n.getBoundsInScreen(it) }
            if (isCompletelyOffscreen(r, screenW, screenH)) return
            if (n.isVisibleToUser && isVisibleOnScreen(r, screenW, screenH)) {
                nodeCount++
                val txt = n.text?.toString()?.trim().orEmpty()
                val desc = n.contentDescription?.toString()?.trim().orEmpty()
                val vid = n.viewIdResourceName.orEmpty()
                if (fpLabels.size < 8 && !n.isPassword) {
                    val sample = txt.ifEmpty { desc }
                    if (sample.isNotEmpty()) fpLabels.add(sample.take(18))
                }
                val ry = ((r.exactCenterY() / screenH.coerceAtLeast(1).toFloat()) * 1000f).toInt()
                val rx = ((r.exactCenterX() / screenW.coerceAtLeast(1).toFloat()) * 1000f).toInt()
                // 识别各类开屏广告跳过按钮（如「跳过」「跳过 4」「4s跳过」「跳过广告」或 skip 资源 ID）
                if (skipAd == null && !n.isEditable &&
                    r.width() in 16..((screenW * 38) / 100) && r.height() in 16..((screenH * 10) / 100)
                ) {
                    val cleanTxt = txt.replace(Regex("\\s+"), "")
                    val cleanDesc = desc.replace(Regex("\\s+"), "")
                    val vidTail = vid.substringAfterLast('/').lowercase()
                    val textSkip = (cleanTxt.contains("跳过") && cleanTxt.length <= 10) ||
                        (cleanDesc.contains("跳过") && cleanDesc.length <= 10)
                    val idSkip = (ry < 220 || ry > 780) && rx > 650 &&
                        (vidTail == "skip" || vidTail.contains("skip_ad") || vidTail.contains("btn_skip") || vidTail.contains("tv_skip") || vidTail.contains("splash_skip"))
                    if (textSkip || idSkip) {
                        skipAd = n
                    }
                }
                val cl = r.left.coerceIn(0, screenW)
                val ct = r.top.coerceIn(0, screenH)
                val cr = r.right.coerceIn(0, screenW)
                val cb = r.bottom.coerceIn(0, screenH)
                val subHint = if ((n.isClickable || n.isEditable) && ct >= 0 && cb <= (screenH * 22) / 100 && n.childCount > 0) {
                    val hl = ArrayList<Triple<Int, Int, String>>(6)
                    collectSubtreeLabelsOrdered(n, screenW, screenH, hl, 0, intArrayOf(10))
                    hl.sortWith(compareBy<Triple<Int, Int, String>> { it.first / 28 }.thenBy { it.second })
                    PhoneControlProtocol.aggregateCardLabels(hl.map { it.third }, maxLen = 48)
                } else ""
                val role = if (!n.isPassword) {
                    PhoneControlProtocol.inferSemanticRole(
                        targetPkg, n.className, txt, desc, vid,
                        n.isClickable, n.isEditable, n.isCheckable,
                        cl, ct, cr, cb, screenW, screenH, subHint,
                    )
                } else null

                // 底部主导航 Tab 检测
                if (ry >= 840) {
                    val combined = if (txt.isNotEmpty()) txt else if (desc.isNotEmpty()) desc else subHint
                    if (combined == "首页" && homeTab == null) {
                        homeTab = n
                        homeTabSelected = n.isSelected || n.isChecked
                    } else if (mainTabOthers.any { combined == it || (combined.length <= 6 && combined.contains(it)) }) {
                        hasOtherMainTab = true
                    }
                }

                // 搜索入口优先级：可见 EditText > role=="搜索框" > 顶部搜索图标/按钮
                if (n.isEditable && n.isEnabled && editableSearch == null) {
                    editableSearch = n
                } else if (role == "搜索框" && roleSearch == null) {
                    roleSearch = n
                } else if (ry < 250 && (n.isClickable || n.isEnabled) && iconSearch == null) {
                    val vidL = vid.lowercase()
                    val labelHit = txt.contains("搜索") || txt.contains("查找") || desc.contains("搜索") || desc.contains("查找")
                    val vidHit = vidL.contains("search")
                    if (labelHit || vidHit) iconSearch = n
                }

                // 左上角返回/关闭节点检测
                if (n.isClickable && !n.isEditable) {
                    val combinedL = "$txt $desc ${vid.substringAfterLast('/')}".lowercase()
                    val explicitBack = rx < 200 && ry < 160 &&
                        (combinedL.contains("返回") || combinedL.contains("关闭") || combinedL.contains("back") || combinedL.contains("close"))
                    val score = when {
                        explicitBack -> 100
                        role == "左上角返回" -> 80
                        else -> Int.MIN_VALUE
                    }
                    if (score > topLeftBackScore) {
                        topLeftBackScore = score
                        topLeftBack = n
                    }
                }
            }
            for (i in 0 until n.childCount) {
                if (budget[0] <= 0) break
                n.getChild(i)?.let { scan(it, depth + 1) }
            }
        }
        scan(root, 0)

        val hasTopSearchBox = roleSearch != null
        val atHome = when {
            homeTab != null && hasOtherMainTab && (homeTabSelected || hasTopSearchBox) -> true
            homeTab != null -> false
            hasTopSearchBox -> true
            else -> false
        }
        val fp = "${root.packageName}|$nodeCount|${fpLabels.joinToString(",")}"
        return HomeScreenState(
            atHome = atHome,
            homeTabNode = homeTab,
            topLeftBackNode = topLeftBack,
            searchEntryNode = editableSearch ?: roleSearch ?: iconSearch,
            skipAdNode = skipAd,
            nodeCount = nodeCount,
            fingerprint = fp,
        )
    }

    /**
     * 开屏广告专属消解器（严禁在此期间按系统返回键！）：
     * 京东/淘宝/美团等冷启动前 1–4 秒常处于开屏大图或倒计时广告（如「4s 跳过」），
     * 一旦出现「跳过」立即用物理中心坐标精准点掉（防止往父容器冒泡误点进广告落地页）；
     * 若主界面或搜索框已就绪则 0ms 立即放行。
     */
    private suspend fun awaitSplashAdClear(
        targetPkg: String,
        screenW: Int,
        screenH: Int,
        maxWaitMs: Long = 4_200L,
    ): HomeScreenState {
        val start = SystemClock.elapsedRealtime()
        var clickedSkip = false
        while (true) {
            var root = activeRoot()
            if (root?.packageName?.toString() == VIVO_JUMP_FILTER_PACKAGE) {
                autoApproveVivoJumpDialog()
                delay(320)
                root = activeRoot()
            }
            val state = inspectHomeAndSearchState(root, targetPkg, screenW, screenH)
            if (state.skipAdNode != null) {
                tryTightClickOrCenter(state.skipAdNode, screenW, screenH)
                clickedSkip = true
                delay(340)
                continue
            }
            if (state.searchEntryNode != null || state.atHome || state.homeTabNode != null) {
                return state
            }
            val elapsed = SystemClock.elapsedRealtime() - start
            val looksLikeLoadingOrSplash = root == null ||
                (targetPkg.isNotBlank() && root.packageName?.toString() != targetPkg) ||
                state.nodeCount <= 14 ||
                clickedSkip
            if (!looksLikeLoadingOrSplash || elapsed >= maxWaitMs) {
                return state
            }
            delay(180)
        }
    }

    private suspend fun resolveOptionalTargetPackage(pkgArg: String, appName: String): String {
        if (pkgArg.isBlank() && appName.isBlank()) return currentPackage().orEmpty()
        val pm = packageManager
        if (pkgArg.isNotBlank() && pm.getLaunchIntentForPackage(pkgArg) != null) return pkgArg
        val query = appName.ifBlank { pkgArg }
        val installed = listInstalledApps(200)
        return PhoneAppMatcher.match(query, installed)?.packageName
            ?: resolvePackageByName(query)
            ?: pkgArg
    }

    private suspend fun navigateHomeInternal(
        targetPkg: String,
        data: JSONObject,
        stopWhenSearchVisible: Boolean = false,
    ): Boolean {
        val (screenW, screenH) = realScreenSize()
        val pm = packageManager
        var backCount = 0
        awaitSplashAdClear(targetPkg, screenW, screenH, maxWaitMs = 3_800L)
        for (step in 0 until 5) {
            var root = activeRoot()
            if (root == null) {
                delay(250)
                root = activeRoot()
            }
            val rootPkg = root?.packageName?.toString().orEmpty()
            if (targetPkg.isNotBlank() && rootPkg.isNotBlank() && rootPkg != targetPkg && rootPkg != VIVO_JUMP_FILTER_PACKAGE) {
                launchAppAndEnsureForeground(targetPkg, "")
                root = activeRoot()
                awaitSplashAdClear(targetPkg, screenW, screenH, maxWaitMs = 3_500L)
                root = activeRoot()
            }
            val state = inspectHomeAndSearchState(root, targetPkg, screenW, screenH)
            if (state.atHome || (stopWhenSearchVisible && state.searchEntryNode != null)) {
                data.put("atHome", state.atHome).put("homeSteps", step)
                return true
            }
            if (state.skipAdNode != null) {
                val t0 = SystemClock.elapsedRealtime()
                tryTightClickOrCenter(state.skipAdNode, screenW, screenH)
                waitForUiSettle(t0, minWaitMs = 220L, maxWaitMs = 800L, quietMs = 140L, noEventCapMs = 450L)
                continue
            }
            val homeTab = state.homeTabNode
            if (homeTab != null) {
                val t0 = SystemClock.elapsedRealtime()
                tryClickNodeOrAncestor(homeTab) || clickCenter(homeTab, false)
                waitForUiSettle(t0, minWaitMs = 180L, maxWaitMs = 700L, quietMs = 120L, noEventCapMs = 380L)
                continue
            }
            if (backCount >= 4 && targetPkg.isNotBlank()) {
                val launch = pm.getLaunchIntentForPackage(targetPkg)
                if (launch != null) {
                    launch.addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                    val t0 = SystemClock.elapsedRealtime()
                    startActivity(launch)
                    data.put("relaunchedMain", true)
                    waitForUiSettle(t0, minWaitMs = 260L, maxWaitMs = 950L, quietMs = 150L, noEventCapMs = 600L)
                    val post = inspectHomeAndSearchState(activeRoot(), targetPkg, screenW, screenH)
                    data.put("atHome", post.atHome).put("homeSteps", step + 1)
                    return post.atHome || (stopWhenSearchVisible && post.searchEntryNode != null)
                }
            }
            val beforeFp = state.fingerprint
            performGlobalAction(GLOBAL_ACTION_BACK)
            backCount++
            delay(360)
            val postBackRoot = activeRoot()
            val postBackPkg = postBackRoot?.packageName?.toString().orEmpty()
            // 冷启动加载中途按返回误退回桌面时，立刻重唤目标应用并等待开屏/首页渲染完成
            if (targetPkg.isNotBlank() && postBackPkg.isNotBlank() && postBackPkg != targetPkg) {
                launchAppAndEnsureForeground(targetPkg, "")
                val recovered = awaitSplashAdClear(targetPkg, screenW, screenH, maxWaitMs = 3_800L)
                if (recovered.atHome || recovered.searchEntryNode != null) {
                    data.put("atHome", recovered.atHome).put("homeSteps", step + 1)
                    return recovered.atHome || (stopWhenSearchVisible && recovered.searchEntryNode != null)
                }
                continue
            }
            val afterState = inspectHomeAndSearchState(postBackRoot, targetPkg, screenW, screenH)
            if (afterState.atHome || (stopWhenSearchVisible && afterState.searchEntryNode != null)) {
                data.put("atHome", afterState.atHome).put("homeSteps", step + 1)
                return true
            }
            // WebView H5 吃掉了系统返回键时，点击左上角返回/关闭按钮兜底
            if (afterState.fingerprint == beforeFp && state.topLeftBackNode != null) {
                tryTightClickOrCenter(state.topLeftBackNode, screenW, screenH)
                delay(380)
            }
        }
        val finalState = inspectHomeAndSearchState(activeRoot(), targetPkg, screenW, screenH)
        data.put("atHome", finalState.atHome).put("homeSteps", 5)
        return finalState.atHome || (stopWhenSearchVisible && finalState.searchEntryNode != null)
    }

    private suspend fun performNavigateHome(params: JSONObject, data: JSONObject) {
        val pkgArg = params.optString("packageName")
        val appName = params.optString("appName")
        var targetPkg = resolveOptionalTargetPackage(pkgArg, appName)
        if ((pkgArg.isNotBlank() || appName.isNotBlank()) && (targetPkg.isBlank() || currentPackage() != targetPkg)) {
            targetPkg = launchAppAndEnsureForeground(pkgArg, appName)
        }
        PhoneControlBridge.postStatus("AI 正在返回首页")
        data.put("package", targetPkg)
        navigateHomeInternal(targetPkg, data, stopWhenSearchVisible = false)
    }

    private fun buildSearchDeepLinkIntent(targetPkg: String, query: String): Intent? {
        if (query.isBlank()) return null
        val uriStr = when (targetPkg) {
            "com.jingdong.app.mall" -> {
                val payload = JSONObject()
                    .put("category", "jump")
                    .put("des", "search")
                    .put("keyWord", query)
                    .toString()
                "openapp.jdmobile://virtual?params=${URLEncoder.encode(payload, "UTF-8")}"
            }
            "com.taobao.taobao" -> "taobao://s.taobao.com/search?q=${URLEncoder.encode(query, "UTF-8")}"
            "tv.danmaku.bili" -> "bilibili://search?keyword=${URLEncoder.encode(query, "UTF-8")}"
            else -> return null
        }
        return Intent(Intent.ACTION_VIEW, Uri.parse(uriStr)).apply {
            setPackage(targetPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private suspend fun performOpenSearch(params: JSONObject, data: JSONObject) {
        val pkgArg = params.optString("packageName")
        val appName = params.optString("appName")
        val query = params.optString("query").ifBlank { params.optString("text") }.trim()
        val submit = params.optBoolean("submit", true)
        PhoneControlBridge.postStatus(if (query.isNotBlank()) "AI 正在搜索 $query" else "AI 正在打开搜索")

        var targetPkg = resolveOptionalTargetPackage(pkgArg, appName)
        if ((pkgArg.isNotBlank() || appName.isNotBlank()) && (targetPkg.isBlank() || currentPackage() != targetPkg)) {
            targetPkg = launchAppAndEnsureForeground(pkgArg, appName)
        }
        data.put("package", targetPkg)
        val (screenW, screenH) = realScreenSize()
        // 先等待/点掉开屏广告（如京东 3–5 秒开屏广告），严禁在开屏期间盲目按返回键！
        var state = awaitSplashAdClear(targetPkg, screenW, screenH, maxWaitMs = 4_200L)

        // 当前页面没有搜索框也没有搜索图标时，先尝试安全包内 DeepLink，再退回首页（搜索框一出现立即停止返回！）
        if (state.searchEntryNode == null) {
            if (query.isNotBlank() && submit && targetPkg.isNotBlank()) {
                val deepIntent = buildSearchDeepLinkIntent(targetPkg, query)
                if (deepIntent != null && runCatching { packageManager.queryIntentActivities(deepIntent, 0).isNotEmpty() }.getOrDefault(false)) {
                    val beforeFp = state.fingerprint
                    val t0 = SystemClock.elapsedRealtime()
                    val launched = runCatching { startActivity(deepIntent); true }.getOrDefault(false)
                    if (launched) {
                        delay(280)
                        if (activeRoot()?.packageName?.toString() == VIVO_JUMP_FILTER_PACKAGE) {
                            autoApproveVivoJumpDialog()
                        }
                        waitForUiSettle(t0, minWaitMs = 320L, maxWaitMs = 1_250L, quietMs = 160L, noEventCapMs = 750L)
                        val afterDeep = awaitSplashAdClear(targetPkg, screenW, screenH, maxWaitMs = 2_000L)
                        val unsubmittedBtn = findSearchSubmitButton(screenW, screenH)
                        val focusedEdit = activeRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isEditable == true
                        // 仅当页面确实已进入结果列表（未停在待点「搜索」按钮的输入态）时才直接返回；若停在搜索输入页则直接复用输入框继续提交，绝不按返回退掉！
                        if (currentPackage() == targetPkg && afterDeep.fingerprint != beforeFp && !(unsubmittedBtn != null && (focusedEdit || isKeyboardWindowVisible()))) {
                            data.put("viaDeepLink", true).put("submitted", true)
                            return
                        }
                        state = afterDeep
                    }
                }
            }
            if (state.searchEntryNode == null) {
                navigateHomeInternal(targetPkg, data, stopWhenSearchVisible = true)
                state = inspectHomeAndSearchState(activeRoot(), targetPkg, screenW, screenH)
            }
        }

        val entry = state.searchEntryNode ?: error("未在当前页面找到搜索入口")
        if (query.isNotBlank()) {
            val inputParams = JSONObject()
                .put("text", query)
                .put("clearFirst", true)
                .put("submit", submit)
            val er = Rect().also { entry.getBoundsInScreen(it) }
            if (er.width() > 0 && er.height() > 0) {
                inputParams.put("fallbackRx", ((er.exactCenterX() / screenW.coerceAtLeast(1).toFloat()) * 1000f).toInt().coerceIn(0, 1000))
                inputParams.put("fallbackRy", ((er.exactCenterY() / screenH.coerceAtLeast(1).toFloat()) * 1000f).toInt().coerceIn(0, 1000))
            }
            performInputText(inputParams, data, preResolvedNode = entry)
        } else {
            val tapped = tryClickNodeOrAncestor(entry) || clickCenter(entry, false)
            if (!tapped) error("打开搜索框失败")
            data.put("openedSearch", true)
        }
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

    private fun resolveFallbackTapPoint(params: JSONObject, screenW: Int, screenH: Int): Pair<Float, Float>? {
        resolvePoint(params, screenW, screenH)?.let { return it }
        if (params.has("fallbackRx") && params.has("fallbackRy")) {
            val rx = params.optDouble("fallbackRx", Double.NaN)
            val ry = params.optDouble("fallbackRy", Double.NaN)
            if (rx.isFinite() && ry.isFinite()) {
                val w = screenW.coerceAtLeast(1).toFloat()
                val h = screenH.coerceAtLeast(1).toFloat()
                return (rx.coerceIn(0.0, 1000.0).toFloat() * w / 1000f) to
                    (ry.coerceIn(0.0, 1000.0).toFloat() * h / 1000f)
            }
        }
        return null
    }

    private fun findLiveFallbackNode(
        root: AccessibilityNodeInfo?,
        fallbackViewId: String,
        fallbackText: String,
        screenW: Int,
        screenH: Int,
        requireEditable: Boolean = false,
    ): AccessibilityNodeInfo? {
        if (root == null) return null
        val wantVid = fallbackViewId.trim()
        val wantText = fallbackText.trim()
        if (wantVid.isEmpty() && wantText.isEmpty()) return null
        var bestBoth: AccessibilityNodeInfo? = null
        var bestText: AccessibilityNodeInfo? = null
        var bestVid: AccessibilityNodeInfo? = null
        val budget = intArrayOf(300)

        fun scan(n: AccessibilityNodeInfo, depth: Int) {
            if (bestBoth != null || depth > 28 || budget[0] <= 0) return
            budget[0]--
            val r = Rect().also { n.getBoundsInScreen(it) }
            if (isCompletelyOffscreen(r, screenW, screenH)) return
            if (n.isVisibleToUser && isVisibleOnScreen(r, screenW, screenH) && (!requireEditable || n.isEditable)) {
                val vid = n.viewIdResourceName.orEmpty()
                val vidOk = wantVid.isNotEmpty() && (vid == wantVid || vid.endsWith("/$wantVid"))
                val txt = n.text?.toString()?.trim().orEmpty()
                val desc = n.contentDescription?.toString()?.trim().orEmpty()
                val textOk = wantText.isNotEmpty() && (txt == wantText || desc == wantText)
                if (vidOk && textOk) {
                    bestBoth = n
                    return
                }
                if (textOk && bestText == null) bestText = n
                if (vidOk && bestVid == null) bestVid = n
            }
            for (i in 0 until n.childCount) {
                if (bestBoth != null || budget[0] <= 0) break
                n.getChild(i)?.let { scan(it, depth + 1) }
            }
        }
        scan(root, 0)
        return bestBoth ?: bestText ?: bestVid
    }

    private fun findFirstVisibleEditable(root: AccessibilityNodeInfo?, screenW: Int, screenH: Int): AccessibilityNodeInfo? {
        if (root == null) return null
        val budget = intArrayOf(240)
        fun scan(n: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (depth > 26 || budget[0] <= 0) return null
            budget[0]--
            val r = Rect().also { n.getBoundsInScreen(it) }
            if (isCompletelyOffscreen(r, screenW, screenH)) return null
            if (n.isVisibleToUser && n.isEnabled && n.isEditable && isVisibleOnScreen(r, screenW, screenH)) return n
            for (i in 0 until n.childCount) {
                if (budget[0] <= 0) break
                val hit = n.getChild(i)?.let { scan(it, depth + 1) }
                if (hit != null) return hit
            }
            return null
        }
        return scan(root, 0)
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

    private suspend fun launchAppAndEnsureForeground(pkgArg: String, appName: String): String {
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
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val beforePkg = currentPackage().orEmpty()
        PhoneControlBridge.postStatus("AI 正在打开 $pkg")
        startActivity(intent)
        if (pkg != packageName) {
            delay(260)
            var nowPkg = activeRoot()?.packageName?.toString().orEmpty().ifBlank { currentPackage().orEmpty() }
            // Android 14+ / 国产 ROM 后台拉起静默吞 Intent 兜底：显式声明允许后台启动 PendingIntent 重试一次
            if (nowPkg == packageName || (beforePkg.isNotEmpty() && nowPkg == beforePkg && nowPkg != pkg)) {
                sendBackgroundAllowedPendingIntent(pkg, intent)
                delay(280)
                nowPkg = activeRoot()?.packageName?.toString().orEmpty().ifBlank { currentPackage().orEmpty() }
            }
            // vivo OriginOS 跨应用跳转 5 秒倒计时弹窗（com.vivo.appfilter）：在端侧立即点「允许/打开」，防止超时锁死
            for (attempt in 0..1) {
                if (nowPkg == VIVO_JUMP_FILTER_PACKAGE) {
                    if (autoApproveVivoJumpDialog()) {
                        delay(380)
                    }
                    break
                }
                if (nowPkg == pkg || nowPkg == PhoneLocalVoiceRouter.DUAL_INSTANCE_PACKAGE || attempt == 1) break
                delay(220)
                nowPkg = activeRoot()?.packageName?.toString().orEmpty().ifBlank { currentPackage().orEmpty() }
            }
        }
        return pkg
    }

    @Suppress("DEPRECATION")
    private fun sendBackgroundAllowedPendingIntent(pkg: String, intent: Intent) {
        runCatching {
            val pi = PendingIntent.getActivity(
                this,
                pkg.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val options = if (Build.VERSION.SDK_INT >= 34) {
                ActivityOptions.makeBasic().apply {
                    setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                }.toBundle()
            } else {
                null
            }
            pi.send(this, 0, null, null, null, null, options)
        }
    }

    private suspend fun autoApproveVivoJumpDialog(): Boolean {
        val root = activeRoot() ?: return false
        if (root.packageName?.toString() != VIVO_JUMP_FILTER_PACKAGE) return false
        val (screenW, screenH) = realScreenSize()
        val budget = intArrayOf(120)
        fun findAllow(n: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (depth > 16 || budget[0] <= 0) return null
            budget[0]--
            val r = Rect().also { n.getBoundsInScreen(it) }
            if (isCompletelyOffscreen(r, screenW, screenH)) return null
            if (n.isVisibleToUser) {
                val label = (n.text?.toString() ?: n.contentDescription?.toString()).orEmpty().trim()
                if (isJumpConfirmAllowLabel(label)) return n
            }
            for (i in 0 until n.childCount) {
                if (budget[0] <= 0) break
                val hit = n.getChild(i)?.let { findAllow(it, depth + 1) }
                if (hit != null) return hit
            }
            return null
        }
        val allowNode = findAllow(root, 0) ?: return false
        return tryClickNodeOrAncestor(allowNode) || clickCenter(allowNode, false)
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

    internal enum class ScreenshotCompressAction { ACCEPT, RECOMPRESS_QUALITY, DOWNSCALE_AND_RECOMPRESS }

    companion object {
        private const val MAX_OBSERVE_VISITED = 900
        private const val OBSERVE_BUDGET_MS = 1_800L
        internal const val SHOT_INITIAL_MAX_SIDE = 800
        internal const val SHOT_INITIAL_QUALITY = 48
        internal const val SHOT_RECOMPRESS_BYTE_LIMIT = 58_000
        internal const val SHOT_RECOMPRESS_QUALITY = 36
        internal const val SHOT_FALLBACK_MAX_SIDE = 620
        internal const val SHOT_FALLBACK_BYTE_LIMIT = 66_000
        internal const val SHOT_FALLBACK_QUALITY = 36

        internal fun nextScreenshotCompressAction(byteCount: Int, stage: Int): ScreenshotCompressAction = when (stage) {
            0 -> if (byteCount > SHOT_RECOMPRESS_BYTE_LIMIT) ScreenshotCompressAction.RECOMPRESS_QUALITY else ScreenshotCompressAction.ACCEPT
            1 -> if (byteCount > SHOT_FALLBACK_BYTE_LIMIT) ScreenshotCompressAction.DOWNSCALE_AND_RECOMPRESS else ScreenshotCompressAction.ACCEPT
            else -> ScreenshotCompressAction.ACCEPT
        }

        @Volatile var instance: PhoneControlAccessibilityService? = null
        internal const val VIVO_JUMP_FILTER_PACKAGE = "com.vivo.appfilter"
        private val EXACT_ALLOW_JUMP_LABELS = setOf("允许", "打开", "始终允许", "本次允许", "同意", "继续打开", "确认打开")
        private val DENY_JUMP_KEYWORDS = listOf("拒绝", "取消", "禁止", "不允许", "暂不")

        internal fun isJumpConfirmAllowLabel(raw: String): Boolean {
            val label = raw.trim()
            if (label.isEmpty()) return false
            if (DENY_JUMP_KEYWORDS.any { label.contains(it) }) return false
            if (label in EXACT_ALLOW_JUMP_LABELS) return true
            return (label.startsWith("允许") || label.startsWith("打开")) && label.length <= 6
        }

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
            "京东" to "com.jingdong.app.mall",
            "JD" to "com.jingdong.app.mall",
            "拼多多" to "com.xunmeng.pinduoduo",
            "PDD" to "com.xunmeng.pinduoduo",
            "抖音" to "com.ss.android.ugc.aweme",
            "美团" to "com.sankuai.meituan",
            "饿了么" to "me.ele",
            "高德" to "com.autonavi.minimap",
            "小红书" to "com.xingin.xhs",
            "微博" to "com.sina.weibo",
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
            "京东" to listOf("com.jingdong.app.mall", "京东"),
            "jd" to listOf("com.jingdong.app.mall", "京东"),
            "拼多多" to listOf("com.xunmeng.pinduoduo", "拼多多"),
            "pdd" to listOf("com.xunmeng.pinduoduo", "拼多多"),
            "同花顺" to listOf("com.hexin.plat.android", "同花顺"),
            "东方财富" to listOf("com.eastmoney.android.berlin", "东方财富"),
            "雪球" to listOf("com.xueqiu.android", "雪球"),
        )
    }
}
