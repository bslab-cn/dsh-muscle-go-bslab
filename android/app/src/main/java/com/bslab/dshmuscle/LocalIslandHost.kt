package com.bslab.dshmuscle

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import com.bslab.dshmuscle.data.ApprovalToken
import com.bslab.dshmuscle.data.ISLAND_OFFSET_DEFAULT_DP
import com.bslab.dshmuscle.data.IslandClickAction
import com.bslab.dshmuscle.data.IslandDismissState
import com.bslab.dshmuscle.data.IslandRenderState
import com.bslab.dshmuscle.data.IslandTaskKey
import com.bslab.dshmuscle.data.IslandTaskSnapshot
import com.bslab.dshmuscle.data.IslandVisibilityPolicy
import com.bslab.dshmuscle.data.clampIslandOffsetDp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Local TYPE_APPLICATION_OVERLAY host bound strictly to the active [LinkService] instance.
 * - Never requests overlay permission or opens system Settings.
 * - Never creates a second service, notification, accessibility hook, or permanent poll loop.
 * - Passes only safe integer counts to [WhaleCapsuleView.bind].
 * - Clicks only re-validate and navigate to existing non-exported [NotificationConfirmActivity]
 *   (ACTION_APPROVE_VIEW with token extras) or [MainActivity] (existing session).
 */
internal object LocalIslandHost {
    private const val PREFS_NAME = "dsh_local_island"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_OFFSET_DP = "offset_dp"

    private const val CAPSULE_WIDTH_TARGET_DP = 212
    private const val CAPSULE_WIDTH_MIN_DP = 176
    private const val CAPSULE_WIDTH_MAX_DP = 240
    private const val CAPSULE_HEIGHT_DP = 44
    private const val CAPSULE_HORIZONTAL_MARGIN_DP = 24
    private const val MOUNTED_RECHECK_INTERVAL_MS = 5_000L
    private const val APP_HIDDEN_SETTLE_MS = 250L

    private val mainHandler = Handler(Looper.getMainLooper())

    private val visibleActivities: MutableSet<Activity> =
        Collections.newSetFromMap(WeakHashMap())
    private var lifecycleRegistered = false
    private var appVisible = false
    private var deferredAppHiddenPending = false

    private var activeServiceRef: WeakReference<Service>? = null
    private var appContext: Context? = null
    private var bindingScope: CoroutineScope? = null
    private var collectJob: Job? = null
    private var recheckJob: Job? = null
    private var receiverRegistered = false

    private var mountedOverlayContext: Context? = null
    private var mountedWindowManager: WindowManager? = null
    private var capsuleView: WhaleCapsuleView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var removingView = false
    private var addFailedBlocked = false

    private var lastAllowed = false
    private var lastBoundCounts: Triple<Int, Int, Int>? = null
    private var lastWidthPx = 0
    private var lastOffsetPx = 0

    private var dismissState = IslandDismissState()
    private var currentRenderState: IslandRenderState? = null
    private var pressedRenderState: IslandRenderState? = null
    private var pressGen = 0L
    private var cancelingViewTouch = false
    private var touchBlockedUntilDown = false

    private val deferredAppHiddenRunnable = Runnable {
        deferredAppHiddenPending = false
        if (visibleActivities.isNotEmpty()) return@Runnable
        appVisible = false
        reconcileOnMain()
    }

    private val appLifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

        override fun onActivityStarted(activity: Activity) {
            runOnMain {
                visibleActivities.add(activity)
                if (deferredAppHiddenPending) {
                    mainHandler.removeCallbacks(deferredAppHiddenRunnable)
                    deferredAppHiddenPending = false
                }
                if (!appVisible) {
                    appVisible = true
                    addFailedBlocked = false
                    hideOverlayLocked()
                }
            }
        }

        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) {
            runOnMain { handleActivityNoLongerVisible(activity) }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) {
            runOnMain { handleActivityNoLongerVisible(activity) }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> runOnMain { hideOverlayLocked() }
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT,
                -> runOnMain {
                    addFailedBlocked = false
                    reconcileOnMain()
                }
            }
        }
    }

    internal fun registerAppLifecycle(application: Application) {
        if (lifecycleRegistered) return
        val ok = runCatching {
            application.registerActivityLifecycleCallbacks(appLifecycleCallbacks)
        }.isSuccess
        if (ok) {
            lifecycleRegistered = true
        }
    }

    private fun handleActivityNoLongerVisible(activity: Activity) {
        visibleActivities.remove(activity)
        if (visibleActivities.isEmpty() && appVisible && !deferredAppHiddenPending) {
            deferredAppHiddenPending = true
            mainHandler.postDelayed(deferredAppHiddenRunnable, APP_HIDDEN_SETTLE_MS)
        }
    }

    fun start(service: Service) {
        runOnMain {
            val existing = activeServiceRef?.get()
            if (existing === service) {
                addFailedBlocked = false
                reconcileOnMain()
                return@runOnMain
            }
            if (existing != null || appContext != null) {
                teardownOnMain()
            }
            bindServiceOnMain(service)
        }
    }

    fun stop(service: Service) {
        runOnMain {
            val existing = activeServiceRef?.get()
            // Strict instance identity check prevents a dying old service from tearing down a newer one.
            if (existing !== service) return@runOnMain
            teardownOnMain()
        }
    }

    fun isAllowed(context: Context): Boolean {
        val ctx = context.applicationContext ?: context
        return runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)
    }

    fun isEnabled(context: Context): Boolean = runCatching {
        prefs(context).getBoolean(KEY_ENABLED, false)
    }.getOrDefault(false)

    fun setEnabled(context: Context, enabled: Boolean) {
        runCatching {
            prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        }
        runOnMain {
            if (!enabled) {
                dismissState = IslandDismissState()
                addFailedBlocked = false
            } else {
                addFailedBlocked = false
            }
            reconcileOnMain()
        }
    }

    fun offsetDp(context: Context): Int = runCatching {
        clampIslandOffsetDp(prefs(context).getInt(KEY_OFFSET_DP, ISLAND_OFFSET_DEFAULT_DP))
    }.getOrDefault(ISLAND_OFFSET_DEFAULT_DP)

    fun setOffsetDp(context: Context, value: Int) {
        val clamped = clampIslandOffsetDp(value)
        runCatching {
            prefs(context).edit().putInt(KEY_OFFSET_DP, clamped).apply()
        }
        refresh()
    }

    fun refresh() {
        runOnMain {
            addFailedBlocked = false
            reconcileOnMain()
        }
    }

    private fun prefs(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun bindServiceOnMain(service: Service) {
        val ctx = service.applicationContext ?: service
        activeServiceRef = WeakReference(service)
        appContext = ctx
        addFailedBlocked = false
        lastAllowed = false

        registerScreenReceiver(ctx)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        bindingScope = scope
        collectJob = scope.launch {
            runCatching {
                combine(
                    LiveTaskHub.progress,
                    NotificationActionBus.quickApprovalState,
                ) { progress, feed ->
                    progress to feed
                }.collect {
                    reconcileOnMain()
                }
            }
        }
        reconcileOnMain()
    }

    private fun teardownOnMain() {
        recheckJob?.cancel()
        recheckJob = null
        collectJob?.cancel()
        collectJob = null
        bindingScope?.cancel()
        bindingScope = null
        if (deferredAppHiddenPending) {
            mainHandler.removeCallbacks(deferredAppHiddenRunnable)
            deferredAppHiddenPending = false
        }
        appVisible = visibleActivities.isNotEmpty()

        hideOverlayLocked()

        val ctx = appContext
        if (ctx != null && receiverRegistered) {
            runCatching { ctx.unregisterReceiver(screenReceiver) }
        }
        receiverRegistered = false
        mountedOverlayContext = null
        mountedWindowManager = null
        appContext = null
        activeServiceRef = null
        addFailedBlocked = false
        lastAllowed = false
    }

    private fun registerScreenReceiver(ctx: Context) {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        val registered = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(screenReceiver, filter)
            }
        }.isSuccess
        receiverRegistered = registered
    }

    private fun isScreenInteractive(ctx: Context): Boolean = runCatching {
        ctx.getSystemService(PowerManager::class.java)?.isInteractive == true
    }.getOrDefault(false)

    private fun isUnlocked(ctx: Context): Boolean = runCatching {
        val km = ctx.getSystemService(KeyguardManager::class.java) ?: return@runCatching false
        !km.isKeyguardLocked && !km.isDeviceLocked
    }.getOrDefault(false)

    private fun IslandProgress.toSnapshot(): IslandTaskSnapshot = IslandTaskSnapshot(
        key = IslandTaskKey(hostId = hostId, connectionGen = connectionGen, sessionId = sessionId),
        done = done,
        total = total,
    )

    private fun reconcileOnMain() {
        val ctx = appContext ?: return
        if (activeServiceRef?.get() == null) {
            teardownOnMain()
            return
        }

        val enabled = isEnabled(ctx)
        if (!enabled) {
            lastAllowed = false
            addFailedBlocked = false
            hideOverlayLocked()
            return
        }

        val feed = NotificationActionBus.quickApprovalState.value
        val progress = LiveTaskHub.progress.value?.toSnapshot()

        if (appVisible) {
            val resolution = IslandVisibilityPolicy.resolve(
                enabled = true,
                allowed = false,
                screenOn = false,
                unlocked = false,
                feed = feed,
                progress = progress,
                dismiss = dismissState,
                appVisible = true,
            )
            dismissState = resolution.dismiss
            addFailedBlocked = false
            hideOverlayLocked()
            return
        }

        val allowed = isAllowed(ctx)
        if (!allowed) {
            val resolution = IslandVisibilityPolicy.resolve(
                enabled = true,
                allowed = false,
                screenOn = false,
                unlocked = false,
                feed = feed,
                progress = progress,
                dismiss = dismissState,
                appVisible = false,
            )
            dismissState = resolution.dismiss
            lastAllowed = false
            addFailedBlocked = false
            hideOverlayLocked()
            return
        }
        if (!lastAllowed) {
            addFailedBlocked = false
        }
        lastAllowed = true

        val screenOn = isScreenInteractive(ctx)
        if (!screenOn) {
            val resolution = IslandVisibilityPolicy.resolve(
                enabled = true,
                allowed = true,
                screenOn = false,
                unlocked = false,
                feed = feed,
                progress = progress,
                dismiss = dismissState,
                appVisible = false,
            )
            dismissState = resolution.dismiss
            addFailedBlocked = false
            hideOverlayLocked()
            return
        }

        val unlocked = isUnlocked(ctx)
        val resolution = IslandVisibilityPolicy.resolve(
            enabled = true,
            allowed = true,
            screenOn = true,
            unlocked = unlocked,
            feed = feed,
            progress = progress,
            dismiss = dismissState,
            appVisible = false,
        )
        dismissState = resolution.dismiss

        val target = resolution.render
        if (target == null) {
            addFailedBlocked = false
            hideOverlayLocked()
            return
        }
        if (addFailedBlocked) {
            return
        }

        showOrUpdateOverlayLocked(ctx, target)
    }

    private fun resolveOverlayContext(ctx: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return runCatching {
                val display = ctx.getSystemService(DisplayManager::class.java)
                    ?.getDisplay(Display.DEFAULT_DISPLAY)
                    ?: return@runCatching ctx
                ctx.createWindowContext(
                    display,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    null,
                )
            }.getOrDefault(ctx)
        }
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R) {
            return runCatching {
                val display = ctx.getSystemService(DisplayManager::class.java)
                    ?.getDisplay(Display.DEFAULT_DISPLAY)
                    ?: return@runCatching ctx
                ctx.createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            }.getOrDefault(ctx)
        }
        return ctx
    }

    private fun cancelViewTouch(view: WhaleCapsuleView) {
        pressedRenderState = null
        touchBlockedUntilDown = true
        if (cancelingViewTouch) return
        val now = SystemClock.uptimeMillis()
        val cancelEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        cancelingViewTouch = true
        try {
            view.dispatchTouchEvent(cancelEvent)
        } finally {
            cancelingViewTouch = false
            cancelEvent.recycle()
        }
    }

    private fun showOrUpdateOverlayLocked(ctx: Context, target: IslandRenderState) {
        val existingView = capsuleView
        val existingLp = layoutParams
        if (existingView != null && existingLp != null) {
            val wm = mountedWindowManager ?: run {
                hideOverlayLocked()
                return
            }
            val uiCtx = mountedOverlayContext ?: ctx
            val widthPx = computeCapsuleWidthPx(uiCtx, wm)
            val heightPx = dpToPx(uiCtx, CAPSULE_HEIGHT_DP)
            val offsetPx = dpToPx(uiCtx, offsetDp(ctx))

            if (!IslandVisibilityPolicy.sameTargetIdentity(currentRenderState, target)) {
                cancelViewTouch(existingView)
            }
            currentRenderState = target
            bindCountsIfChanged(existingView, target)
            if (widthPx != lastWidthPx || offsetPx != lastOffsetPx) {
                existingLp.width = widthPx
                existingLp.height = heightPx
                existingLp.y = offsetPx
                val updated = runCatching { wm.updateViewLayout(existingView, existingLp) }.isSuccess
                if (updated) {
                    lastWidthPx = widthPx
                    lastOffsetPx = offsetPx
                } else {
                    addFailedBlocked = true
                    hideOverlayLocked()
                    return
                }
            }
            ensureMountedRecheckLoop()
            return
        }

        val overlayCtx = resolveOverlayContext(ctx)
        val wm = runCatching { overlayCtx.getSystemService(WindowManager::class.java) }.getOrNull()
            ?: runCatching { ctx.getSystemService(WindowManager::class.java) }.getOrNull()
            ?: return
        val widthPx = computeCapsuleWidthPx(overlayCtx, wm)
        val heightPx = dpToPx(overlayCtx, CAPSULE_HEIGHT_DP)
        val offsetPx = dpToPx(overlayCtx, offsetDp(ctx))

        val view = WhaleCapsuleView(overlayCtx)
        view.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit

                override fun onViewDetachedFromWindow(v: View) {
                    if (removingView || capsuleView !== v) return
                    // System removed or hid the window; clean up without fighting to re-add it.
                    capsuleView = null
                    layoutParams = null
                    mountedWindowManager = null
                    mountedOverlayContext = null
                    currentRenderState = null
                    pressedRenderState = null
                    touchBlockedUntilDown = false
                    cancelingViewTouch = false
                    lastBoundCounts = null
                    lastWidthPx = 0
                    lastOffsetPx = 0
                    addFailedBlocked = true
                    cancelMountedRecheckLoop()
                }
            },
        )
        view.setOnTouchListener { v, event ->
            if (capsuleView !== v) return@setOnTouchListener false
            if (cancelingViewTouch) {
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    pressedRenderState = null
                }
                return@setOnTouchListener false
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchBlockedUntilDown = false
                    pressGen += 1L
                    pressedRenderState = currentRenderState
                    false
                }
                MotionEvent.ACTION_MOVE -> touchBlockedUntilDown
                MotionEvent.ACTION_UP -> {
                    if (touchBlockedUntilDown) {
                        touchBlockedUntilDown = false
                        pressedRenderState = null
                        return@setOnTouchListener true
                    }
                    val genAtUp = pressGen
                    v.post {
                        if (capsuleView === v && pressGen == genAtUp) {
                            pressedRenderState = null
                        }
                    }
                    false
                }
                MotionEvent.ACTION_CANCEL -> {
                    touchBlockedUntilDown = false
                    pressedRenderState = null
                    false
                }
                else -> false
            }
        }
        view.onOpen = {
            if (capsuleView === view) {
                val snapshot = pressedRenderState ?: currentRenderState
                pressedRenderState = null
                handleOpenOnMain(snapshot)
            }
        }
        view.onDismiss = {
            if (capsuleView === view) {
                val snapshot = pressedRenderState ?: currentRenderState
                pressedRenderState = null
                handleDismissOnMain(snapshot)
            }
        }

        val lp = buildLayoutParams(widthPx, heightPx, offsetPx)
        currentRenderState = target
        pressedRenderState = null
        touchBlockedUntilDown = false
        cancelingViewTouch = false
        view.bind(target.done, target.total, target.pending)
        lastBoundCounts = Triple(target.done, target.total, target.pending)

        val added = runCatching { wm.addView(view, lp) }.isSuccess
        if (!added) {
            view.onOpen = null
            view.onDismiss = null
            view.setOnTouchListener(null)
            currentRenderState = null
            pressedRenderState = null
            lastBoundCounts = null
            addFailedBlocked = true
            cancelMountedRecheckLoop()
            return
        }

        capsuleView = view
        layoutParams = lp
        mountedOverlayContext = overlayCtx
        mountedWindowManager = wm
        lastWidthPx = widthPx
        lastOffsetPx = offsetPx
        ensureMountedRecheckLoop()
    }

    private fun hideOverlayLocked() {
        cancelMountedRecheckLoop()
        val view = capsuleView
        val wm = mountedWindowManager
        capsuleView = null
        layoutParams = null
        mountedWindowManager = null
        mountedOverlayContext = null
        currentRenderState = null
        pressedRenderState = null
        touchBlockedUntilDown = false
        cancelingViewTouch = false
        lastBoundCounts = null
        lastWidthPx = 0
        lastOffsetPx = 0
        if (view != null) {
            view.onOpen = null
            view.onDismiss = null
            view.setOnTouchListener(null)
            removingView = true
            try {
                runCatching { wm?.removeViewImmediate(view) }
            } finally {
                removingView = false
            }
        }
    }

    private fun bindCountsIfChanged(view: WhaleCapsuleView, target: IslandRenderState) {
        val next = Triple(target.done, target.total, target.pending)
        if (next != lastBoundCounts) {
            view.bind(target.done, target.total, target.pending)
            lastBoundCounts = next
        }
    }

    private fun ensureMountedRecheckLoop() {
        if (recheckJob?.isActive == true) return
        val scope = bindingScope ?: return
        recheckJob = scope.launch {
            while (isActive && capsuleView != null) {
                delay(MOUNTED_RECHECK_INTERVAL_MS)
                val ctx = appContext ?: break
                if (appVisible || !isEnabled(ctx) || !isAllowed(ctx) || !isScreenInteractive(ctx) || !isUnlocked(ctx)) {
                    hideOverlayLocked()
                    break
                }
            }
        }
    }

    private fun cancelMountedRecheckLoop() {
        recheckJob?.cancel()
        recheckJob = null
    }

    private fun handleDismissOnMain(snapshot: IslandRenderState?) {
        val next = IslandVisibilityPolicy.dismissGestureTarget(
            pressedSnapshot = snapshot,
            current = currentRenderState,
            dismiss = dismissState,
        )
        if (next === dismissState && !IslandVisibilityPolicy.sameTargetIdentity(snapshot, currentRenderState)) {
            return
        }
        dismissState = next
        reconcileOnMain()
    }

    private fun handleOpenOnMain(snapshot: IslandRenderState?) {
        val ctx = appContext ?: return
        if (!isEnabled(ctx) || appVisible) {
            reconcileOnMain()
            return
        }
        val allowed = isAllowed(ctx)
        val screenOn = isScreenInteractive(ctx)
        val unlocked = screenOn && isUnlocked(ctx)
        val feed = NotificationActionBus.quickApprovalState.value
        val progress = LiveTaskHub.progress.value?.toSnapshot()

        val action = IslandVisibilityPolicy.resolveGestureClickAction(
            pressedSnapshot = snapshot,
            current = currentRenderState,
            enabled = true,
            allowed = allowed,
            screenOn = screenOn,
            unlocked = unlocked,
            feed = feed,
            progress = progress,
            appVisible = appVisible,
        )
        when (action) {
            IslandClickAction.None -> reconcileOnMain()
            is IslandClickAction.OpenApproval -> openQuickApprovalCard(ctx, action.token)
            is IslandClickAction.OpenProgress -> openMainSession(ctx, action.hostId, action.sessionId)
        }
    }

    private fun openQuickApprovalCard(ctx: Context, token: ApprovalToken) {
        val intent = Intent(ctx, NotificationConfirmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .setAction(Notifier.ACTION_APPROVE_VIEW)
            .setData(Uri.parse(token.actionUriString("content")))
            .putExtra(Notifier.EXTRA_HOST_ID, token.hostId)
            .putExtra(Notifier.EXTRA_CONNECTION_GEN, token.connectionGen)
            .putExtra(Notifier.EXTRA_SESSION_ID, token.sessionId)
            .putExtra(Notifier.EXTRA_EVENT_ID, token.eventId)
        runCatching { ctx.startActivity(intent) }
    }

    private fun openMainSession(ctx: Context, hostId: String, sessionId: String) {
        val intent = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(Notifier.EXTRA_SESSION_ID, sessionId)
            .putExtra(Notifier.EXTRA_HOST_ID, hostId)
        runCatching { ctx.startActivity(intent) }
    }

    private fun buildLayoutParams(widthPx: Int, heightPx: Int, offsetPx: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            widthPx,
            heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = offsetPx
            title = "DSH Capsule"
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            }
            if (Build.VERSION.SDK_INT >= 30) {
                fitInsetsTypes = WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
                fitInsetsSides = WindowInsets.Side.TOP or WindowInsets.Side.LEFT or WindowInsets.Side.RIGHT
            }
        }

    private fun computeCapsuleWidthPx(ctx: Context, wm: WindowManager): Int {
        val availableWidthPx = if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                val metrics = wm.currentWindowMetrics
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                )
                metrics.bounds.width() - insets.left - insets.right
            }.getOrDefault(ctx.resources.displayMetrics.widthPixels)
        } else {
            ctx.resources.displayMetrics.widthPixels
        }
        val targetPx = dpToPx(ctx, CAPSULE_WIDTH_TARGET_DP)
        val minPx = dpToPx(ctx, CAPSULE_WIDTH_MIN_DP)
        val maxPx = dpToPx(ctx, CAPSULE_WIDTH_MAX_DP)
        val maxFitPx = (availableWidthPx - dpToPx(ctx, CAPSULE_HORIZONTAL_MARGIN_DP)).coerceAtLeast(1)
        if (maxFitPx < minPx) return maxFitPx
        return targetPx.coerceIn(minPx, maxOf(minPx, minOf(maxPx, maxFitPx)))
    }

    private fun dpToPx(ctx: Context, dp: Int): Int =
        (dp * ctx.resources.displayMetrics.density + 0.5f).toInt()
}
