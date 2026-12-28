package com.bslab.dshmuscle.phone

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bslab.dshmuscle.MainActivity
import com.bslab.dshmuscle.R
import com.bslab.dshmuscle.data.VoiceRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 控机后台保活前台服务 + 全局悬浮语音球。
 * 前台服务让 PhoneControlBridge 的轮询在切到其他应用后仍存活；悬浮球仅在用户开启且已授权悬浮窗时显示。
 */
class PhoneVoiceOverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recorder = VoiceRecorder()
    private val uiPrefs by lazy { getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }

    private var windowManager: WindowManager? = null
    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var iconView: TextView? = null
    private var textView: TextView? = null
    private var stopView: TextView? = null
    private var onRight = true

    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false
    private var recording = false
    private var downAt = 0L
    private val holdRunnable = Runnable { onHoldElapsed() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        enterForeground()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        scope.launch { PhoneControlBridge.ui.collect { render(it) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        enterForeground()
        render(PhoneControlBridge.ui.value)
        return START_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        root?.removeCallbacks(holdRunnable)
        runCatching { recorder.cancel() }
        removeOrb()
        scope.cancel()
        super.onDestroy()
    }

    // ---- 前台保活通知 ----

    private var lastNotificationOrbVisible: Boolean? = null
    private var micForegroundActive = false

    private fun buildKeepAliveNotification(orbVisible: Boolean): Notification {
        val stop = PendingIntent.getBroadcast(
            this, 11, Intent(PhoneControlBridge.ACTION_EMERGENCY_STOP).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val toggleOrb = PendingIntent.getBroadcast(
            this, 13, Intent(PhoneControlBridge.ACTION_TOGGLE_OVERLAY).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 12, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("AI 控机后台运行中")
            .setContentText(
                if (orbVisible) "悬浮语音球显示中，不需要时可点下方「隐藏悬浮球」"
                else "悬浮语音球已隐藏（后台控机仍在线），需要时点「显示悬浮球」",
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(0, if (orbVisible) "隐藏悬浮球" else "显示悬浮球", toggleOrb)
            .addAction(0, "急停", stop)
            .build()
    }

    private fun enterForeground(preferMicrophone: Boolean = true) {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm?.getNotificationChannel(CHANNEL_ID) == null) {
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "AI 控机后台保活", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "保持控机桥接在后台运行，并可一键显示/隐藏悬浮球或急停"
                    setShowBadge(false)
                },
            )
        }
        val orbVisible = PhoneControlBridge.ui.value.overlayEnabled && Settings.canDrawOverlays(this)
        lastNotificationOrbVisible = orbVisible
        val notif = buildKeepAliveNotification(orbVisible)
        val hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val wantMicType = preferMicrophone && hasMicPerm
        if (wantMicType) {
            val withMic = runCatching {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
            }
            if (withMic.isSuccess) {
                micForegroundActive = true
                return
            }
        }
        micForegroundActive = false
        val fallback = runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        }
        if (fallback.isFailure) stopSelf()
    }

    // ---- 悬浮球 ----

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics,
    ).toInt()

    private fun render(ui: PhoneControlUi) {
        val userWantsOrb = ui.overlayEnabled && Settings.canDrawOverlays(this)
        if (lastNotificationOrbVisible != userWantsOrb) {
            lastNotificationOrbVisible = userWantsOrb
            runCatching {
                getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildKeepAliveNotification(userWantsOrb))
            }
        }
        val canShow = userWantsOrb && !ui.overlaySuppressed
        if (!canShow) {
            removeOrb()
            return
        }
        if (root == null) addOrb()
        val pill = OverlayGestureState.pillFor(ui.status, ui.voiceOrbPhase, ui.currentAction, ui.voiceStatusHint)
        val r = root ?: return
        val isResult = ui.voiceOrbPhase == VoiceOrbPhase.RESULT
        textView?.apply {
            text = pill.text
            maxLines = if (isResult) 2 else 1
            maxWidth = if (isResult) dp(240) else Int.MAX_VALUE
            val lp = layoutParams
            if (lp != null) {
                lp.height = if (isResult) LinearLayout.LayoutParams.WRAP_CONTENT else dp(ORB_DP)
                layoutParams = lp
            }
            setPadding(0, if (isResult) dp(8) else 0, dp(12), if (isResult) dp(8) else 0)
            visibility = if (pill.expanded) View.VISIBLE else View.GONE
        }
        stopView?.visibility = if (pill.showEmergencyStop) View.VISIBLE else View.GONE
        iconView?.apply {
            val label = when (ui.voiceOrbPhase) {
                VoiceOrbPhase.RECORDING, VoiceOrbPhase.CANCEL_READY -> "●"
                VoiceOrbPhase.TRANSCRIBING -> "…"
                VoiceOrbPhase.DISPATCHED, VoiceOrbPhase.RESULT -> "✓"
                VoiceOrbPhase.ERROR -> "!"
                VoiceOrbPhase.IDLE -> if (ui.status == PhoneControlStatus.RUNNING) "AI" else null
            }
            if (label == null) showMic(this) else {
                foreground = null
                text = label
            }
        }
        (r.background as? GradientDrawable)?.setColor(
            when (ui.voiceOrbPhase) {
                VoiceOrbPhase.CANCEL_READY -> COLOR_CANCEL
                VoiceOrbPhase.RECORDING -> COLOR_RECORDING
                VoiceOrbPhase.RESULT -> COLOR_RESULT
                VoiceOrbPhase.ERROR -> COLOR_ERROR
                else -> COLOR_GLASS
            },
        )
        r.post { snapToSide(animate = false) }
    }

    /** The line microphone of the app instead of an emoji, which every phone draws differently. */
    private fun showMic(view: TextView) {
        view.text = ""
        if (view.foreground != null) return
        view.foregroundGravity = Gravity.CENTER
        view.foreground = getDrawable(R.drawable.ic_orb_mic)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addOrb() {
        val wm = windowManager ?: return
        val size = dp(ORB_DP)
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = size / 2f
            setColor(COLOR_GLASS)
            setStroke(dp(1), Color.argb(46, 143, 205, 232))
        }
        val icon = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            showMic(this)
            layoutParams = LinearLayout.LayoutParams(size, size)
        }
        val label = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            visibility = View.GONE
            setPadding(0, 0, dp(12), 0)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, size)
            gravity = Gravity.CENTER_VERTICAL
        }
        val stop = TextView(this).apply {
            text = "停止"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), 0, dp(14), 0)
            background = GradientDrawable().apply {
                cornerRadius = (size - dp(8)) / 2f
                setColor(COLOR_STOP)
            }
            visibility = View.GONE
            setOnClickListener { PhoneControlBridge.cancelCurrentTask("overlay_stop") }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, size - dp(8)).apply {
                rightMargin = dp(4)
            }
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            elevation = dp(6).toFloat()
            addView(icon)
            addView(label)
            addView(stop)
            setOnTouchListener { _, e -> onOrbTouch(e) }
        }
        val dm = resources.displayMetrics
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            onRight = uiPrefs.getBoolean(KEY_ON_RIGHT, true)
            x = if (onRight) dm.widthPixels - size - dp(MARGIN_DP) else dp(MARGIN_DP)
            y = uiPrefs.getInt(KEY_Y, dm.heightPixels / 2)
        }
        val added = runCatching { wm.addView(container, lp) }
        if (added.isSuccess) {
            root = container
            params = lp
            iconView = icon
            textView = label
            stopView = stop
        }
    }

    private fun removeOrb() {
        val r = root ?: return
        r.removeCallbacks(holdRunnable)
        runCatching { windowManager?.removeViewImmediate(r) }
        root = null
        params = null
        iconView = null
        textView = null
        stopView = null
    }

    /** 按当前吸附侧重新定位（形态变化后宽度变了，需重新贴边）。 */
    private fun snapToSide(animate: Boolean) {
        val r = root ?: return
        val lp = params ?: return
        val dm = resources.displayMetrics
        val margin = dp(MARGIN_DP)
        val center = if (onRight) dm.widthPixels else 0
        val targetX = OverlayGestureState.snapEdgeX(center, dm.widthPixels, r.width, margin)
        lp.y = OverlayGestureState.clampY(lp.y, dm.heightPixels, r.height, margin)
        if (!animate || lp.x == targetX) {
            lp.x = targetX
            runCatching { windowManager?.updateViewLayout(r, lp) }
            return
        }
        ValueAnimator.ofInt(lp.x, targetX).apply {
            duration = 180
            addUpdateListener {
                val cur = root ?: return@addUpdateListener
                lp.x = it.animatedValue as Int
                runCatching { windowManager?.updateViewLayout(cur, lp) }
            }
            start()
        }
    }

    // ---- 手势 ----

    private fun onOrbTouch(e: MotionEvent): Boolean {
        val lp = params ?: return false
        val cancelPx = dp(CANCEL_DP).toFloat()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = e.rawX
                downRawY = e.rawY
                startX = lp.x
                startY = lp.y
                dragging = false
                downAt = System.currentTimeMillis()
                root?.postDelayed(holdRunnable, OverlayGestureState.HOLD_THRESHOLD_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downRawX
                val dy = e.rawY - downRawY
                if (recording) {
                    PhoneControlBridge.setRecordingPhase(OverlayGestureState.shouldCancelVoice(dy, cancelPx))
                } else {
                    val slop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
                    if (!dragging && OverlayGestureState.movedBeyondSlop(dx, dy, slop)) {
                        dragging = true
                        root?.removeCallbacks(holdRunnable)
                    }
                    if (dragging) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        root?.let { runCatching { windowManager?.updateViewLayout(it, lp) } }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                root?.removeCallbacks(holdRunnable)
                val dy = e.rawY - downRawY
                val gesture = if (e.actionMasked == MotionEvent.ACTION_CANCEL && recording) {
                    OverlayGesture.CANCEL
                } else {
                    OverlayGestureState.classifyRelease(recording, dy, cancelPx, dragging)
                }
                when (gesture) {
                    OverlayGesture.HOLD_RECORD -> finishRecording()
                    OverlayGesture.CANCEL -> cancelRecording()
                    OverlayGesture.DRAG -> finishDrag()
                    OverlayGesture.TAP -> PhoneControlBridge.showVoiceError("按住说话，松手发送")
                }
                recording = false
                dragging = false
            }
        }
        return true
    }

    private fun onHoldElapsed() {
        val held = System.currentTimeMillis() - downAt
        if (!OverlayGestureState.shouldStartRecording(held, dragging, recording)) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            PhoneControlBridge.showVoiceError("请先在主界面授予麦克风权限")
            return
        }
        if (!micForegroundActive) {
            enterForeground(preferMicrophone = true)
        }
        val started = runCatching { recorder.start() }
        if (started.isFailure) {
            PhoneControlBridge.showVoiceError("无法启动麦克风")
            return
        }
        recording = true
        runCatching {
            getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
        }
        PhoneControlBridge.setRecordingPhase(cancelReady = false)
    }

    private fun finishRecording() {
        PhoneControlBridge.resetVoicePhase()
        scope.launch {
            val wav = withContext(Dispatchers.IO) { runCatching { recorder.stopAndBuildWav() }.getOrNull() }
            if (wav == null) {
                PhoneControlBridge.showVoiceError("录音太短，请按住说话")
            } else if (recorder.lastRecordingWasAllZeroSilence) {
                PhoneControlBridge.showVoiceError("未录到声音，请检查系统麦克风权限或是否通话中")
            } else {
                PhoneControlBridge.submitVoiceRecording(wav)
            }
        }
    }

    private fun cancelRecording() {
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { recorder.cancel() } }
            PhoneControlBridge.resetVoicePhase()
        }
    }

    private fun finishDrag() {
        val r = root ?: return
        val lp = params ?: return
        val dm = resources.displayMetrics
        onRight = lp.x + r.width / 2 >= dm.widthPixels / 2
        uiPrefs.edit().putBoolean(KEY_ON_RIGHT, onRight).putInt(KEY_Y, lp.y).apply()
        snapToSide(animate = true)
    }

    companion object {
        @Volatile private var instance: PhoneVoiceOverlayService? = null

        /** 同步/立即在主线程撤下悬浮球视图，确保唤起系统 APK 安装器或权限页前表面已彻底移除，避免被 Tapjacking 屏蔽点击。 */
        fun removeOrbImmediately() {
            val svc = instance ?: return
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                svc.removeOrb()
            } else {
                android.os.Handler(android.os.Looper.getMainLooper()).post { svc.removeOrb() }
            }
        }

        const val CHANNEL_ID = "phone_control_keepalive"
        const val NOTIF_ID = 7412
        private const val UI_PREFS = "phone_voice_overlay_ui"
        private const val KEY_ON_RIGHT = "on_right"
        private const val KEY_Y = "y"
        private const val ORB_DP = 52
        private const val MARGIN_DP = 8
        private const val CANCEL_DP = 72
        // Deep-sea palette of the app; slightly see-through because the orb floats over other apps.
        private val COLOR_GLASS = Color.argb(222, 14, 38, 58)
        private val COLOR_RECORDING = Color.argb(238, 21, 89, 127)
        private val COLOR_CANCEL = Color.argb(238, 185, 45, 61)
        private val COLOR_RESULT = Color.argb(238, 11, 113, 109)
        private val COLOR_ERROR = Color.argb(238, 143, 85, 9)
        private val COLOR_STOP = Color.rgb(185, 45, 61)
    }
}
