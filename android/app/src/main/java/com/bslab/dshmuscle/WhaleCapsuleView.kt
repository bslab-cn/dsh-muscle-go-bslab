package com.bslab.dshmuscle

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal class WhaleCapsuleView(context: Context) : View(context) {

    var onOpen: (() -> Unit)? = null
    var onDismiss: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()

    // Bound task state (only compact counters; never task titles or message bodies).
    private var doneCount: Int = 0
    private var totalCount: Int = 0
    private var pendingCount: Int = 0
    private var hasBound: Boolean = false

    // One-shot animation states (no infinite loops).
    private var enterProgress: Float = 1f
    private var enterPending: Boolean = true
    private var leapProgress: Float = 0f
    private var displayedProgress: Float = 0f
    private var modeBlend: Float = 0f
    private var pendingPulse: Float = 0f
    private var pressScale: Float = 1f

    private var enterAnimator: ValueAnimator? = null
    private var leapAnimator: ValueAnimator? = null
    private var progressAnimator: ValueAnimator? = null
    private var modeAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null
    private var pressAnimator: ValueAnimator? = null

    private val fastOutSlowIn = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val enterInterpolator = OvershootInterpolator(1.05f)
    private val pressReleaseInterpolator = OvershootInterpolator(1.5f)
    private val decelerate = DecelerateInterpolator()
    private val linear = LinearInterpolator()

    // Touch tracking.
    private var isPressedInside: Boolean = false
    private var longPressTriggered: Boolean = false
    private var downX: Float = 0f
    private var downY: Float = 0f

    private val longPressRunnable = Runnable {
        if (!isPressedInside || !isAttachedToWindow || !isShown) return@Runnable
        longPressTriggered = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        performLongClick()
    }

    // Reusable drawing geometry.
    private val capsuleRect = RectF()
    private val sheenRect = RectF()
    private val glowRect = RectF()
    private val badgeRect = RectF()
    private val ringRect = RectF()
    private val dropletRect = RectF()
    private val rippleRect = RectF()
    private val badgeClipPath = Path()
    private val waterPath = Path()
    private val crestPath = Path()
    private val tailPath = Path()
    private val tailRidgePath = Path()
    private val tailEdgePath = Path()
    private val sparkPath = Path()

    // Reusable paints.
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val badgeRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val waterFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val waterCrestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tailRidgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tailEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dropletPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ringArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val indicatorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val countPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }

    // Shader caches to avoid per-frame allocations.
    private var cachedCapW = -1f
    private var cachedCapH = -1f
    private var cachedModeKey = -1
    private var cachedTailUnit = -1f
    private var cachedTailModeKey = -1
    private var cachedTailDoneKey = -1
    private var cachedBadgeCx = -1f
    private var cachedBadgeCy = -1f
    private var cachedBadgeR = -1f
    private var cachedBadgeModeKey = -1
    private var cachedRingKey = -1

    init {
        isClickable = true
        isLongClickable = true
        isFocusable = true
        filterTouchesWhenObscured = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        updateTextSizes()
        updateContentDescription()
    }

    fun bind(done: Int, total: Int, pending: Int) {
        val safeDone = done.coerceAtLeast(0)
        val safeTotal = total.coerceAtLeast(0)
        val safePending = pending.coerceAtLeast(0)

        val wasBound = hasBound
        val prevDone = doneCount
        val prevTotal = totalCount
        val prevPending = pendingCount
        val wasPendingMode = prevPending > 0
        val isPendingMode = safePending > 0

        if (wasBound && safeDone == prevDone && safeTotal == prevTotal && safePending == prevPending) {
            return
        }

        doneCount = safeDone
        totalCount = safeTotal
        pendingCount = safePending
        hasBound = true

        val targetRatio = computeRatio(safeDone, safeTotal)
        val targetMode = if (isPendingMode) 1f else 0f
        val valueChanged = !wasBound || safeDone != prevDone || safeTotal != prevTotal || safePending != prevPending
        val becamePending = isPendingMode && (!wasBound || !wasPendingMode || safePending > prevPending)
        val animEnabled = canAnimateNow()

        updateContentDescription()

        if (!wasBound) {
            // Initial bind prepares clean starting state before entrance or renders settled when hidden/disabled.
            if (animEnabled) {
                displayedProgress = targetRatio
                modeBlend = targetMode
                if (enterPending) {
                    enterPending = false
                    startEnterAnimation()
                }
                startLeapAnimation()
                if (isPendingMode) {
                    startPendingPulse()
                }
            } else {
                snapToSettled(targetRatio, targetMode)
            }
            requestLayout()
            invalidate()
            return
        }

        if (animEnabled) {
            if (safeTotal > 0 && (safeDone != prevDone || safeTotal != prevTotal)) {
                startProgressAnimation(targetRatio)
            } else if (safeTotal <= 0) {
                progressAnimator?.cancel()
                displayedProgress = 0f
            }

            if (isPendingMode != wasPendingMode) {
                startModeAnimation(targetMode)
            }

            if (valueChanged) {
                startLeapAnimation()
            }

            if (becamePending) {
                startPendingPulse()
            }
        } else {
            snapToSettled(targetRatio, targetMode)
        }

        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        updateTextSizes()
        val minW = dp(MIN_WIDTH_DP).roundToInt()
        val maxW = dp(MAX_WIDTH_DP).roundToInt()
        val fixedH = dp(HEIGHT_DP).roundToInt()

        val desiredW = computeDesiredWidth().coerceIn(minW, maxW)
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val resolvedW = when (widthMode) {
            MeasureSpec.EXACTLY -> widthSize
            MeasureSpec.AT_MOST -> min(desiredW, widthSize)
            else -> desiredW
        }

        val resolvedH = resolveSize(fixedH, heightMeasureSpec)
        setMeasuredDimension(max(0, resolvedW), max(0, resolvedH))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidateShaderCaches()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (enterPending && hasBound) {
            if (canAnimateNow()) {
                enterPending = false
                startEnterAnimation()
                startLeapAnimation()
                if (pendingCount > 0) {
                    startPendingPulse()
                }
            } else if (isShown) {
                enterPending = false
                snapToSettled(computeRatio(doneCount, totalCount), if (pendingCount > 0) 1f else 0f)
            }
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) {
            cancelTouchState()
            cancelAllAnimators()
            snapToSettled(computeRatio(doneCount, totalCount), if (pendingCount > 0) 1f else 0f)
        } else if (enterPending && hasBound && canAnimateNow()) {
            enterPending = false
            startEnterAnimation()
            startLeapAnimation()
            if (pendingCount > 0) {
                startPendingPulse()
            }
        }
    }

    override fun onDetachedFromWindow() {
        cancelTouchState()
        cancelAllAnimators()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isObscured(event)) {
            cancelTouchState()
            return false
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!isEnabled || !isShown) return false
                downX = event.x
                downY = event.y
                isPressedInside = true
                longPressTriggered = false
                animatePress(PRESS_SCALE_DOWN, 90L, decelerate)
                removeCallbacks(longPressRunnable)
                postDelayed(longPressRunnable, longPressTimeoutMs)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isPressedInside) return false
                val dist = hypot(event.x - downX, event.y - downY)
                val inside = event.x >= 0f && event.x <= width && event.y >= 0f && event.y <= height
                if (dist > touchSlop || !inside) {
                    cancelTouchState()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                animatePress(1f, 190L, pressReleaseInterpolator)
                val shouldClick = isPressedInside && !longPressTriggered && !isObscured(event)
                isPressedInside = false
                longPressTriggered = false
                if (shouldClick) {
                    performClick()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelTouchState()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        playSoundEffect(SoundEffectConstants.CLICK)
        onOpen?.invoke()
        return true
    }

    override fun performLongClick(): Boolean {
        val handled = super.performLongClick()
        onDismiss?.invoke()
        return handled || onDismiss != null
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.view.View"
        info.isClickable = true
        info.isLongClickable = true
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_CLICK,
                "打开 DSH",
            ),
        )
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_LONG_CLICK,
                "本次隐藏悬浮胶囊",
            ),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val glowInset = dp(2.2f)
        val capH = (h - glowInset * 2f).coerceAtLeast(dp(24f))
        val capW = (w - glowInset * 2f).coerceAtLeast(capH)
        val capLeft = (w - capW) * 0.5f
        val capTop = (h - capH) * 0.5f
        val capRight = capLeft + capW
        val capBottom = capTop + capH
        val radius = capH * 0.5f
        val cx = w * 0.5f
        val cy = h * 0.5f

        capsuleRect.set(capLeft, capTop, capRight, capBottom)

        val m = modeBlend.coerceIn(0f, 1f)
        val pulse = pendingPulse.coerceIn(0f, 1f)
        val enter = enterProgress.coerceIn(0f, 1.15f)
        val alphaFactor = if (enterProgress < 1f) {
            (enterProgress / 0.42f).coerceIn(0f, 1f)
        } else {
            1f
        }

        val scaleX = (0.84f + 0.16f * enter) * pressScale
        val scaleY = (0.91f + 0.09f * enter) * pressScale

        ensureCapsuleShaders(capW, capH, m)

        val outerSave = canvas.save()
        canvas.scale(scaleX, scaleY, cx, cy)
        val contentAlpha = (255f * alphaFactor).roundToInt().coerceIn(0, 255)

        drawOuterGlow(canvas, radius, m, pulse, alphaFactor)

        // Capsule glass body.
        bgPaint.alpha = contentAlpha
        canvas.drawRoundRect(capsuleRect, radius, radius, bgPaint)

        // Subtle upper liquid-glass sheen.
        val sheenInset = dp(1f)
        sheenRect.set(
            capLeft + sheenInset,
            capTop + sheenInset,
            capRight - sheenInset,
            capTop + capH * 0.54f,
        )
        sheenPaint.alpha = (contentAlpha * (0.88f + 0.12f * pulse)).roundToInt().coerceIn(0, 255)
        canvas.drawRoundRect(sheenRect, radius - sheenInset, radius - sheenInset, sheenPaint)

        // Reflective gradient rim border.
        borderPaint.strokeWidth = dp(1.05f + 0.35f * pulse)
        borderPaint.alpha = contentAlpha
        canvas.drawRoundRect(capsuleRect, radius, radius, borderPaint)

        // Horizontal slot metrics tailored for 176dp..240dp and graceful narrow fallback.
        val compact = w < dp(184f)
        val sidePad = if (compact) dp(6f) else dp(7f)
        val badgeSize = min(dp(30f), capH - dp(9f)).coerceAtLeast(dp(22f))
        val badgeR = badgeSize * 0.5f
        val badgeCx = capLeft + sidePad + badgeR
        val badgeRight = badgeCx + badgeR

        val rightIndicatorSize = min(dp(19.5f), capH - dp(15f)).coerceAtLeast(dp(15f))
        val rightIndicatorR = rightIndicatorSize * 0.5f
        val rightMargin = if (compact) dp(9f) else dp(11f)
        val indicatorCx = capRight - rightMargin - rightIndicatorR
        val indicatorLeft = indicatorCx - rightIndicatorR

        val countText = formatBadgeCount(compact)
        val rawCountWidth = if (countText.isEmpty()) 0f else countPaint.measureText(countText)
        val countGap = if (countText.isEmpty()) 0f else if (compact) dp(4.5f) else dp(6f)
        val labelGap = if (compact) dp(6f) else dp(8f)
        val maxCountWidth = (indicatorLeft - countGap - (badgeRight + labelGap)).coerceAtLeast(0f)
        val drawCountText = if (countText.isNotEmpty() && rawCountWidth <= maxCountWidth) {
            countText
        } else if (countText.isNotEmpty() && maxCountWidth > dp(8f)) {
            TextUtils.ellipsize(countText, countPaint, maxCountWidth, TextUtils.TruncateAt.END).toString()
        } else {
            ""
        }
        val countWidth = if (drawCountText.isEmpty()) 0f else countPaint.measureText(drawCountText)
        val effectiveCountGap = if (drawCountText.isEmpty()) 0f else countGap
        val rightClusterLeft = indicatorLeft - effectiveCountGap - countWidth

        val labelLeft = badgeRight + labelGap
        val labelRight = rightClusterLeft - labelGap
        val labelAvail = (labelRight - labelLeft).coerceAtLeast(0f)

        // Left: animated DSH whale tail badge.
        drawWhaleBadge(canvas, badgeCx, cy, badgeR, m, pulse, alphaFactor)

        // Center: concise status label (never task body or title).
        drawStatusLabel(canvas, labelLeft, labelAvail, cy, m, alphaFactor)

        // Right: compact counter + progress ring or warm amber exclamation.
        drawRightCluster(
            canvas = canvas,
            countText = drawCountText,
            countRight = indicatorLeft - effectiveCountGap,
            indicatorCx = indicatorCx,
            cy = cy,
            indicatorR = rightIndicatorR,
            mode = m,
            pulse = pulse,
            alphaFactor = alphaFactor,
        )

        canvas.restoreToCount(outerSave)
    }

    private fun drawOuterGlow(
        canvas: Canvas,
        radius: Float,
        mode: Float,
        pulse: Float,
        alphaFactor: Float,
    ) {
        val baseGlowColor = lerpColor(COLOR_GLOW_RUNNING, COLOR_GLOW_PENDING, mode)
        val pulseBoost = 1f + 0.85f * pulse

        // Outer soft halo stroke.
        glowPaint.strokeWidth = dp(2.4f)
        glowPaint.color = withAlpha(baseGlowColor, ((24f + 22f * pulse) * alphaFactor).roundToInt())
        val out1 = dp(1.5f)
        glowRect.set(
            capsuleRect.left - out1,
            capsuleRect.top - out1,
            capsuleRect.right + out1,
            capsuleRect.bottom + out1,
        )
        canvas.drawRoundRect(glowRect, radius + out1, radius + out1, glowPaint)

        // Inner crisp glow hug.
        glowPaint.strokeWidth = dp(1.3f)
        glowPaint.color = withAlpha(baseGlowColor, ((40f * pulseBoost) * alphaFactor).roundToInt())
        val out2 = dp(0.6f)
        glowRect.set(
            capsuleRect.left - out2,
            capsuleRect.top - out2,
            capsuleRect.right + out2,
            capsuleRect.bottom + out2,
        )
        canvas.drawRoundRect(glowRect, radius + out2, radius + out2, glowPaint)
    }

    private fun drawWhaleBadge(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        mode: Float,
        pulse: Float,
        alphaFactor: Float,
    ) {
        ensureBadgeShaders(cx, cy, r, mode)

        badgeRect.set(cx - r, cy - r, cx + r, cy + r)
        badgeBgPaint.alpha = (255f * alphaFactor).roundToInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r, badgeBgPaint)

        val clipSave = canvas.save()
        badgeClipPath.reset()
        badgeClipPath.addCircle(cx, cy, r - dp(0.6f), Path.Direction.CW)
        canvas.clipPath(badgeClipPath)

        val u = r * 0.68f
        val waterY = cy + r * 0.34f
        val isComplete = pendingCount <= 0 && totalCount > 0 && doneCount >= totalCount
        val progressLift = if (pendingCount <= 0 && totalCount > 0) {
            displayedProgress.coerceIn(0f, 1f) * dp(0.85f)
        } else {
            0f
        }

        // Tail leap motion curves (one-shot, returns to calm perched whale tail).
        val t = leapProgress.coerceIn(0f, 1f)
        val leapOffsetY: Float
        val leapRotationDeg: Float
        val leapScaleY: Float
        val leapScaleX: Float
        if (t > 0f && t < 1f) {
            val liftEnvelope = when {
                t < 0.36f -> sin((t / 0.36f) * (PI * 0.5)).toFloat()
                t < 0.74f -> {
                    val u2 = (t - 0.36f) / 0.38f
                    1f - u2 * u2 * (3f - 2f * u2) * 1.16f
                }
                else -> {
                    val u3 = (t - 0.74f) / 0.26f
                    -0.16f * (1f - u3 * u3 * (3f - 2f * u3))
                }
            }
            val tiltEnvelope = when {
                t < 0.34f -> sin((t / 0.34f) * (PI * 0.5)).toFloat()
                else -> {
                    val u2 = (t - 0.34f) / 0.66f
                    (1f - u2) * (1f - u2)
                }
            }
            leapOffsetY = -liftEnvelope * (r * 0.24f)
            leapRotationDeg = tiltEnvelope * 13f
            leapScaleY = 1f + liftEnvelope.coerceAtLeast(0f) * 0.07f
            leapScaleX = 1f - liftEnvelope.coerceAtLeast(0f) * 0.025f
        } else {
            leapOffsetY = 0f
            leapRotationDeg = if (mode > 0.5f) 3.5f else 2f
            leapScaleY = 1f
            leapScaleX = 1f
        }

        // Subtle crest swell while tail breaks the surface.
        val waveAmp = if (t > 0f && t < 1f) sin(t * PI).toFloat() * dp(1.2f) else dp(0.35f)

        // Draw tail clipped above the lower water surface so the stem emerges cleanly from deep water.
        val tailClipSave = canvas.save()
        waterPath.reset()
        waterPath.moveTo(cx - r * 1.2f, cy - r * 1.2f)
        waterPath.lineTo(cx + r * 1.2f, cy - r * 1.2f)
        waterPath.lineTo(cx + r * 1.2f, waterY + dp(0.9f))
        waterPath.quadTo(cx, waterY - waveAmp, cx - r * 1.2f, waterY + dp(0.9f))
        waterPath.close()
        canvas.clipPath(waterPath)

        val tailSave = canvas.save()
        val tailOriginY = cy + r * 0.04f - progressLift + leapOffsetY
        canvas.translate(cx, tailOriginY)
        canvas.rotate(leapRotationDeg, 0f, u * 0.34f)
        canvas.scale(leapScaleX, leapScaleY, 0f, u * 0.34f)

        ensureTailPathsAndShader(u, mode, isComplete)
        tailPaint.alpha = (255f * alphaFactor).roundToInt().coerceIn(0, 255)
        canvas.drawPath(tailPath, tailPaint)

        tailRidgePaint.strokeWidth = max(dp(0.8f), u * 0.075f)
        tailRidgePaint.color = withAlpha(
            lerpColor(Color.rgb(225, 255, 246), Color.rgb(255, 246, 222), mode),
            (118f * alphaFactor).roundToInt(),
        )
        canvas.drawPath(tailRidgePath, tailRidgePaint)

        tailEdgePaint.strokeWidth = max(dp(0.75f), u * 0.065f)
        tailEdgePaint.color = withAlpha(
            lerpColor(Color.rgb(206, 255, 242), Color.rgb(255, 236, 186), mode),
            ((145f + 45f * pulse) * alphaFactor).roundToInt(),
        )
        canvas.drawPath(tailEdgePath, tailEdgePaint)
        canvas.restoreToCount(tailSave)
        canvas.restoreToCount(tailClipSave)

        // Deep-blue water body foreground covering the stem base.
        waterPath.reset()
        waterPath.moveTo(cx - r * 1.15f, cy + r * 1.25f)
        waterPath.lineTo(cx - r * 1.15f, waterY + dp(0.8f))
        waterPath.quadTo(cx, waterY - waveAmp, cx + r * 1.15f, waterY + dp(0.8f))
        waterPath.lineTo(cx + r * 1.15f, cy + r * 1.25f)
        waterPath.close()
        waterFillPaint.color = withAlpha(
            lerpColor(COLOR_WATER_DEEP, COLOR_WATER_DEEP_PENDING, mode),
            (226f * alphaFactor).roundToInt(),
        )
        canvas.drawPath(waterPath, waterFillPaint)

        // Luminous waterline crest.
        crestPath.reset()
        crestPath.moveTo(cx - r * 0.92f, waterY + dp(0.5f))
        crestPath.quadTo(cx, waterY - waveAmp, cx + r * 0.92f, waterY + dp(0.5f))
        waterCrestPaint.strokeWidth = dp(1.05f)
        waterCrestPaint.color = withAlpha(
            lerpColor(COLOR_MINT, COLOR_AMBER, mode),
            ((170f + 50f * pulse) * alphaFactor).roundToInt(),
        )
        canvas.drawPath(crestPath, waterCrestPaint)

        // Two thin concentric ripples expanding during the leap settle.
        if (t > 0.18f && t < 0.98f) {
            drawRipple(canvas, cx, waterY + dp(1.4f), r, (t - 0.18f) / 0.56f, mode, alphaFactor)
            if (t > 0.36f) {
                drawRipple(canvas, cx, waterY + dp(1.8f), r, (t - 0.36f) / 0.58f, mode, alphaFactor)
            }
        }

        // Crisp arcing water droplets during leap.
        if (t > 0.16f && t < 0.88f) {
            val dt = (t - 0.16f) / 0.72f
            drawDroplets(canvas, cx, waterY - dp(1.6f), r, dt, mode, alphaFactor)
        }

        // Calm understated 4-point spark echo (from app icon) when progress is 100% done.
        if (isComplete && t <= 0.001f) {
            val sparkCx = cx + r * 0.50f
            val sparkCy = cy - r * 0.46f
            val sparkR = r * 0.19f
            buildSparkPath(sparkCx, sparkCy, sparkR)
            sparkPaint.color = withAlpha(COLOR_MINT_BRIGHT, (215f * alphaFactor).roundToInt())
            canvas.drawPath(sparkPath, sparkPaint)
        }

        canvas.restoreToCount(clipSave)

        // Fine badge rim stroke.
        badgeRimPaint.strokeWidth = dp(0.9f)
        badgeRimPaint.color = withAlpha(
            lerpColor(Color.rgb(138, 210, 232), COLOR_AMBER_LIGHT, mode),
            ((115f + 60f * pulse) * alphaFactor).roundToInt(),
        )
        canvas.drawCircle(cx, cy, r - dp(0.45f), badgeRimPaint)
    }

    private fun drawRipple(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        p: Float,
        mode: Float,
        alphaFactor: Float,
    ) {
        if (p <= 0f || p >= 1f) return
        val eased = 1f - (1f - p) * (1f - p)
        val rx = r * (0.28f + 0.68f * eased)
        val ry = r * (0.09f + 0.16f * eased)
        val alpha = (1f - p) * (1f - p) * 185f * alphaFactor
        ripplePaint.strokeWidth = dp(0.85f)
        ripplePaint.color = withAlpha(lerpColor(COLOR_MINT_BRIGHT, COLOR_AMBER_LIGHT, mode), alpha.roundToInt())
        rippleRect.set(cx - rx, cy - ry, cx + rx, cy + ry)
        canvas.drawOval(rippleRect, ripplePaint)
    }

    private fun drawDroplets(
        canvas: Canvas,
        cx: Float,
        originY: Float,
        r: Float,
        dt: Float,
        mode: Float,
        alphaFactor: Float,
    ) {
        val dropColor = lerpColor(COLOR_MINT_BRIGHT, COLOR_AMBER_LIGHT, mode)
        for (i in DROPLET_CONFIGS.indices) {
            val cfg = DROPLET_CONFIGS[i]
            val localT = ((dt - cfg.delay) / cfg.span).coerceIn(-1f, 1.1f)
            if (localT <= 0f || localT >= 1f) continue
            val x = cx + r * (cfg.startX + cfg.velX * localT)
            val arc = 4f * localT * (1f - localT)
            val y = originY - r * (cfg.peakY * arc) + r * cfg.endDropY * localT * localT
            val dropR = dp(cfg.radiusDp) * (1f - 0.35f * localT)
            val alpha = sin(localT * PI).toFloat().coerceIn(0f, 1f) * 230f * alphaFactor
            dropletPaint.color = withAlpha(dropColor, alpha.roundToInt())
            dropletRect.set(x - dropR, y - dropR, x + dropR, y + dropR)
            canvas.drawOval(dropletRect, dropletPaint)
        }
    }

    private fun drawStatusLabel(
        canvas: Canvas,
        left: Float,
        availableWidth: Float,
        cy: Float,
        mode: Float,
        alphaFactor: Float,
    ) {
        if (availableWidth <= dp(24f)) return
        val isPending = pendingCount > 0
        val fullText = if (isPending) "DSH 待确认" else "DSH 执行中"
        val shortText = if (isPending) "待确认" else "执行中"

        val chosen = when {
            labelPaint.measureText(fullText) <= availableWidth -> fullText
            labelPaint.measureText(shortText) <= availableWidth -> shortText
            else -> TextUtils.ellipsize(shortText, labelPaint, availableWidth, TextUtils.TruncateAt.END).toString()
        }

        labelPaint.color = withAlpha(
            lerpColor(COLOR_TEXT_PRIMARY, COLOR_TEXT_PENDING, mode),
            (250f * alphaFactor).roundToInt(),
        )
        val fm = labelPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(chosen, left, baseline, labelPaint)
    }

    private fun drawRightCluster(
        canvas: Canvas,
        countText: String,
        countRight: Float,
        indicatorCx: Float,
        cy: Float,
        indicatorR: Float,
        mode: Float,
        pulse: Float,
        alphaFactor: Float,
    ) {
        if (countText.isNotEmpty()) {
            countPaint.color = withAlpha(
                lerpColor(COLOR_COUNT_RUNNING, COLOR_AMBER_LIGHT, mode),
                (238f * alphaFactor).roundToInt(),
            )
            val cw = countPaint.measureText(countText)
            val fm = countPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(countText, countRight - cw, baseline, countPaint)
        }

        val strokeW = dp(2.0f)
        val ringR = (indicatorR - strokeW * 0.5f).coerceAtLeast(dp(4f))
        ringRect.set(indicatorCx - ringR, cy - ringR, indicatorCx + ringR, cy + ringR)

        if (pendingCount > 0) {
            // Amber attention ring + crisp geometric exclamation mark.
            ringTrackPaint.strokeWidth = strokeW
            ringTrackPaint.color = withAlpha(COLOR_AMBER, (68f * alphaFactor).roundToInt())
            canvas.drawCircle(indicatorCx, cy, ringR, ringTrackPaint)

            ringArcPaint.shader = null
            cachedRingKey = -1
            ringArcPaint.strokeWidth = strokeW
            ringArcPaint.color = withAlpha(
                lerpColor(COLOR_AMBER, COLOR_AMBER_LIGHT, 0.35f + 0.65f * pulse),
                (245f * alphaFactor).roundToInt(),
            )
            canvas.drawCircle(indicatorCx, cy, ringR, ringArcPaint)

            val markColor = withAlpha(COLOR_AMBER_LIGHT, (250f * alphaFactor).roundToInt())
            indicatorFillPaint.color = markColor
            val barW = dp(2.0f)
            val barTop = cy - ringR * 0.52f
            val barBottom = cy + ringR * 0.14f
            dropletRect.set(indicatorCx - barW * 0.5f, barTop, indicatorCx + barW * 0.5f, barBottom)
            canvas.drawRoundRect(dropletRect, barW * 0.5f, barW * 0.5f, indicatorFillPaint)

            val dotR = dp(1.15f)
            canvas.drawCircle(indicatorCx, cy + ringR * 0.44f, dotR, indicatorFillPaint)
            return
        }

        // Running state: honest ring (no fake completion percentage when total is unknown).
        ringTrackPaint.strokeWidth = strokeW
        ringTrackPaint.color = withAlpha(Color.WHITE, (38f * alphaFactor).roundToInt())
        canvas.drawCircle(indicatorCx, cy, ringR, ringTrackPaint)

        if (totalCount > 0) {
            val sweep = (displayedProgress.coerceIn(0f, 1f) * 360f)
            if (sweep > 1f) {
                ensureRingShader(indicatorCx, cy, ringR)
                ringArcPaint.strokeWidth = strokeW
                ringArcPaint.alpha = (255f * alphaFactor).roundToInt().coerceIn(0, 255)
                canvas.drawArc(ringRect, -90f, sweep, false, ringArcPaint)
            }
        } else {
            // Unknown denominator: draw a subtle calm non-progress open crescent instead of a fake percentage.
            ringArcPaint.shader = null
            cachedRingKey = -1
            ringArcPaint.strokeWidth = strokeW
            ringArcPaint.color = withAlpha(COLOR_MINT, (96f * alphaFactor).roundToInt())
            canvas.drawArc(ringRect, -62f, 56f, false, ringArcPaint)
        }
    }

    private fun buildSparkPath(cx: Float, cy: Float, r: Float) {
        val inner = r * 0.32f
        sparkPath.reset()
        sparkPath.moveTo(cx, cy - r)
        sparkPath.lineTo(cx + inner, cy - inner)
        sparkPath.lineTo(cx + r, cy)
        sparkPath.lineTo(cx + inner, cy + inner)
        sparkPath.lineTo(cx, cy + r)
        sparkPath.lineTo(cx - inner, cy + inner)
        sparkPath.lineTo(cx - r, cy)
        sparkPath.lineTo(cx - inner, cy - inner)
        sparkPath.close()
    }

    private fun ensureCapsuleShaders(w: Float, h: Float, mode: Float) {
        val modeKey = (mode * 100f).roundToInt()
        if (w == cachedCapW && h == cachedCapH && modeKey == cachedModeKey) return
        cachedCapW = w
        cachedCapH = h
        cachedModeKey = modeKey

        val topBg = lerpColor(COLOR_BG_TOP_RUNNING, COLOR_BG_TOP_PENDING, mode)
        val bottomBg = lerpColor(COLOR_BG_BOTTOM_RUNNING, COLOR_BG_BOTTOM_PENDING, mode)
        bgPaint.shader = LinearGradient(
            capsuleRect.left,
            capsuleRect.top,
            capsuleRect.left,
            capsuleRect.bottom,
            topBg,
            bottomBg,
            Shader.TileMode.CLAMP,
        )

        val sheenTop = lerpColor(
            Color.argb(42, 166, 224, 255),
            Color.argb(48, 255, 220, 148),
            mode,
        )
        sheenPaint.shader = LinearGradient(
            capsuleRect.left,
            capsuleRect.top,
            capsuleRect.left,
            capsuleRect.top + h * 0.54f,
            sheenTop,
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )

        val borderColors = intArrayOf(
            lerpColor(COLOR_BORDER_A_RUNNING, COLOR_BORDER_A_PENDING, mode),
            lerpColor(COLOR_BORDER_B_RUNNING, COLOR_BORDER_B_PENDING, mode),
            lerpColor(COLOR_BORDER_C_RUNNING, COLOR_BORDER_C_PENDING, mode),
            lerpColor(COLOR_BORDER_D_RUNNING, COLOR_BORDER_D_PENDING, mode),
        )
        borderPaint.shader = LinearGradient(
            capsuleRect.left,
            capsuleRect.top,
            capsuleRect.right,
            capsuleRect.bottom,
            borderColors,
            floatArrayOf(0f, 0.34f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    private fun ensureBadgeShaders(cx: Float, cy: Float, r: Float, mode: Float) {
        val modeKey = (mode * 100f).roundToInt()
        if (cx == cachedBadgeCx && cy == cachedBadgeCy && r == cachedBadgeR && modeKey == cachedBadgeModeKey) {
            return
        }
        cachedBadgeCx = cx
        cachedBadgeCy = cy
        cachedBadgeR = r
        cachedBadgeModeKey = modeKey

        val centerColor = lerpColor(COLOR_BADGE_CENTER_RUNNING, COLOR_BADGE_CENTER_PENDING, mode)
        val edgeColor = lerpColor(COLOR_BADGE_EDGE_RUNNING, COLOR_BADGE_EDGE_PENDING, mode)
        badgeBgPaint.shader = RadialGradient(
            cx - r * 0.16f,
            cy - r * 0.22f,
            r * 1.25f,
            centerColor,
            edgeColor,
            Shader.TileMode.CLAMP,
        )
    }

    private fun ensureTailPathsAndShader(u: Float, mode: Float, isComplete: Boolean) {
        val modeKey = (mode * 100f).roundToInt()
        val doneKey = if (isComplete) 1 else 0
        if (abs(u - cachedTailUnit) > 0.05f) {
            cachedTailUnit = u

            // Original DSH whale tail: two sweeping crescent flukes narrowing into a graceful stem.
            tailPath.reset()
            tailPath.moveTo(-0.20f * u, 1.12f * u)
            tailPath.cubicTo(
                -0.14f * u, 0.44f * u,
                -0.20f * u, 0.08f * u,
                -0.46f * u, -0.08f * u,
            )
            tailPath.cubicTo(
                -0.70f * u, -0.22f * u,
                -0.90f * u, -0.32f * u,
                -0.97f * u, -0.49f * u,
            )
            tailPath.cubicTo(
                -1.00f * u, -0.57f * u,
                -0.91f * u, -0.60f * u,
                -0.81f * u, -0.56f * u,
            )
            tailPath.cubicTo(
                -0.55f * u, -0.47f * u,
                -0.26f * u, -0.42f * u,
                -0.05f * u, -0.21f * u,
            )
            tailPath.cubicTo(
                -0.02f * u, -0.17f * u,
                0.02f * u, -0.17f * u,
                0.05f * u, -0.21f * u,
            )
            tailPath.cubicTo(
                0.26f * u, -0.42f * u,
                0.55f * u, -0.47f * u,
                0.81f * u, -0.56f * u,
            )
            tailPath.cubicTo(
                0.91f * u, -0.60f * u,
                1.00f * u, -0.57f * u,
                0.97f * u, -0.49f * u,
            )
            tailPath.cubicTo(
                0.90f * u, -0.32f * u,
                0.70f * u, -0.22f * u,
                0.46f * u, -0.08f * u,
            )
            tailPath.cubicTo(
                0.20f * u, 0.08f * u,
                0.14f * u, 0.44f * u,
                0.20f * u, 1.12f * u,
            )
            tailPath.close()

            // Subtle inner spine highlight branching gracefully toward both fluke tips.
            tailRidgePath.reset()
            tailRidgePath.moveTo(0f, 0.50f * u)
            tailRidgePath.quadTo(-0.04f * u, -0.05f * u, -0.62f * u, -0.39f * u)
            tailRidgePath.moveTo(0f, 0.34f * u)
            tailRidgePath.quadTo(0.06f * u, -0.08f * u, 0.62f * u, -0.39f * u)

            // Crisp top specular crest along both wings.
            tailEdgePath.reset()
            tailEdgePath.moveTo(-0.82f * u, -0.53f * u)
            tailEdgePath.cubicTo(
                -0.55f * u, -0.45f * u,
                -0.26f * u, -0.40f * u,
                -0.05f * u, -0.20f * u,
            )
            tailEdgePath.cubicTo(
                -0.02f * u, -0.16f * u,
                0.02f * u, -0.16f * u,
                0.05f * u, -0.20f * u,
            )
            tailEdgePath.cubicTo(
                0.26f * u, -0.40f * u,
                0.55f * u, -0.45f * u,
                0.82f * u, -0.53f * u,
            )
            cachedTailModeKey = -1
        }

        if (modeKey != cachedTailModeKey || doneKey != cachedTailDoneKey) {
            cachedTailModeKey = modeKey
            cachedTailDoneKey = doneKey
            val topRunning = if (isComplete) COLOR_TAIL_TOP_COMPLETE else COLOR_TAIL_TOP_RUNNING
            val topColor = lerpColor(topRunning, COLOR_TAIL_TOP_PENDING, mode)
            val midColor = lerpColor(COLOR_TAIL_MID_RUNNING, COLOR_TAIL_MID_PENDING, mode)
            val baseColor = lerpColor(COLOR_TAIL_BASE_RUNNING, COLOR_TAIL_BASE_PENDING, mode)
            tailPaint.shader = LinearGradient(
                -0.85f * u,
                -0.58f * u,
                0.55f * u,
                0.78f * u,
                intArrayOf(topColor, midColor, baseColor),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
    }

    private fun ensureRingShader(cx: Float, cy: Float, r: Float) {
        val key = (cx.roundToInt() shl 16) xor (cy.roundToInt() shl 8) xor r.roundToInt()
        if (key == cachedRingKey && ringArcPaint.shader != null) return
        cachedRingKey = key
        ringArcPaint.shader = LinearGradient(
            cx - r,
            cy - r,
            cx + r,
            cy + r,
            COLOR_MINT_BRIGHT,
            COLOR_PERIWINKLE,
            Shader.TileMode.CLAMP,
        )
    }

    private fun invalidateShaderCaches() {
        cachedCapW = -1f
        cachedCapH = -1f
        cachedModeKey = -1
        cachedTailUnit = -1f
        cachedTailModeKey = -1
        cachedTailDoneKey = -1
        cachedBadgeCx = -1f
        cachedBadgeCy = -1f
        cachedBadgeR = -1f
        cachedBadgeModeKey = -1
        cachedRingKey = -1
    }

    private fun updateTextSizes() {
        // Keep typography crisp inside the fixed 44dp capsule even under oversized system font scales.
        labelPaint.textSize = min(sp(13f), dp(14.5f))
        countPaint.textSize = min(sp(11.5f), dp(12.8f))
    }

    private fun computeDesiredWidth(): Int {
        val badgePart = dp(7f + 30f + 8f)
        val labelText = if (pendingCount > 0) "DSH 待确认" else "DSH 执行中"
        val labelW = labelPaint.measureText(labelText)
        val countText = formatBadgeCount(compact = false)
        val countPart = if (countText.isEmpty()) 0f else countPaint.measureText(countText) + dp(6f)
        val rightPart = dp(8f + 19.5f + 11f)
        val glowPart = dp(4.4f)
        return (badgePart + labelW + countPart + rightPart + glowPart).roundToInt()
    }

    private fun formatBadgeCount(compact: Boolean): String {
        if (pendingCount > 0) {
            val num = if (pendingCount >= 100) "99+" else pendingCount.toString()
            return if (compact) num else "$num 项"
        }
        if (totalCount > 0) {
            return "${formatCompact(doneCount)}/${formatCompact(totalCount)}"
        }
        if (doneCount > 0) {
            val num = formatCompact(doneCount)
            return if (compact) num else "$num 项"
        }
        return ""
    }

    private fun formatCompact(value: Int): String = when {
        value < 1_000 -> value.toString()
        value < 10_000 -> {
            val whole = value / 1_000
            val tenth = (value % 1_000) / 100
            if (tenth == 0) "${whole}k" else "${whole}.${tenth}k"
        }
        value < 1_000_000 -> "${value / 1_000}k"
        else -> "999k+"
    }

    private fun computeRatio(done: Int, total: Int): Float {
        if (total <= 0) return 0f
        return (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    }

    private fun updateContentDescription() {
        contentDescription = when {
            pendingCount > 0 -> {
                val n = if (pendingCount >= 100) "超过 99" else pendingCount.toString()
                "DSH 待确认，$n 项。点按打开，长按本次隐藏。"
            }
            totalCount > 0 -> {
                "DSH 执行中，已完成 ${formatCompact(doneCount)}/${formatCompact(totalCount)}。点按打开，长按本次隐藏。"
            }
            doneCount > 0 -> {
                "DSH 执行中，已处理 ${formatCompact(doneCount)} 项。点按打开，长按本次隐藏。"
            }
            else -> "DSH 执行中。点按打开，长按本次隐藏。"
        }
    }

    private fun startEnterAnimation() {
        enterAnimator?.cancel()
        enterProgress = 0f
        enterAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ENTER_DURATION_MS
            interpolator = enterInterpolator
            addUpdateListener { anim ->
                enterProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun startLeapAnimation() {
        leapAnimator?.cancel()
        leapProgress = 0f
        leapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = LEAP_DURATION_MS
            interpolator = linear
            addUpdateListener { anim ->
                leapProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun startProgressAnimation(target: Float) {
        progressAnimator?.cancel()
        val start = displayedProgress
        if (abs(target - start) < 0.001f) {
            displayedProgress = target
            return
        }
        progressAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = PROGRESS_DURATION_MS
            interpolator = fastOutSlowIn
            addUpdateListener { anim ->
                displayedProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun startModeAnimation(target: Float) {
        modeAnimator?.cancel()
        val start = modeBlend
        if (abs(target - start) < 0.001f) {
            modeBlend = target
            return
        }
        modeAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = MODE_DURATION_MS
            interpolator = fastOutSlowIn
            addUpdateListener { anim ->
                modeBlend = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun startPendingPulse() {
        pulseAnimator?.cancel()
        pendingPulse = 0f
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PULSE_DURATION_MS
            interpolator = linear
            addUpdateListener { anim ->
                val p = anim.animatedValue as Float
                pendingPulse = sin(p * PI).toFloat().coerceIn(0f, 1f)
                invalidate()
            }
            start()
        }
    }

    private fun animatePress(target: Float, durationMs: Long, interp: android.animation.TimeInterpolator) {
        if (!canAnimateNow()) {
            pressAnimator?.cancel()
            pressScale = target
            invalidate()
            return
        }
        pressAnimator?.cancel()
        pressAnimator = ValueAnimator.ofFloat(pressScale, target).apply {
            duration = durationMs
            interpolator = interp
            addUpdateListener { anim ->
                pressScale = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun snapToSettled(ratio: Float, mode: Float) {
        enterProgress = 1f
        leapProgress = 0f
        displayedProgress = ratio
        modeBlend = mode
        pendingPulse = 0f
        pressScale = 1f
        invalidate()
    }

    private fun cancelTouchState() {
        removeCallbacks(longPressRunnable)
        isPressedInside = false
        longPressTriggered = false
        if (pressScale != 1f) {
            animatePress(1f, 140L, decelerate)
        }
    }

    private fun cancelAllAnimators() {
        enterAnimator?.cancel()
        leapAnimator?.cancel()
        progressAnimator?.cancel()
        modeAnimator?.cancel()
        pulseAnimator?.cancel()
        pressAnimator?.cancel()
        enterAnimator = null
        leapAnimator = null
        progressAnimator = null
        modeAnimator = null
        pulseAnimator = null
        pressAnimator = null
    }

    private fun canAnimateNow(): Boolean =
        isAttachedToWindow && isShown && windowVisibility == VISIBLE && ValueAnimator.areAnimatorsEnabled()

    private fun isObscured(event: MotionEvent): Boolean {
        val flags = event.flags
        if ((flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            (flags and MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0
        ) {
            return true
        }
        return false
    }

    private fun dp(value: Float): Float = value * density
    private fun sp(value: Float): Float = value * scaledDensity

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun lerpColor(start: Int, end: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(start) + (Color.alpha(end) - Color.alpha(start)) * f).roundToInt()
        val r = (Color.red(start) + (Color.red(end) - Color.red(start)) * f).roundToInt()
        val g = (Color.green(start) + (Color.green(end) - Color.green(start)) * f).roundToInt()
        val b = (Color.blue(start) + (Color.blue(end) - Color.blue(start)) * f).roundToInt()
        return Color.argb(a, r, g, b)
    }

    private data class DropletConfig(
        val startX: Float,
        val velX: Float,
        val peakY: Float,
        val endDropY: Float,
        val radiusDp: Float,
        val delay: Float,
        val span: Float,
    )

    private companion object {
        const val MIN_WIDTH_DP = 176f
        const val MAX_WIDTH_DP = 240f
        const val HEIGHT_DP = 44f

        const val ENTER_DURATION_MS = 640L
        const val LEAP_DURATION_MS = 780L
        const val PROGRESS_DURATION_MS = 380L
        const val MODE_DURATION_MS = 320L
        const val PULSE_DURATION_MS = 760L
        const val PRESS_SCALE_DOWN = 0.965f

        // Palette anchored to ic_launcher_foreground.xml (#0D1017, #6FE3C1, #8EA2FF) + warm amber.
        val COLOR_BG_TOP_RUNNING = Color.rgb(16, 26, 44)
        val COLOR_BG_BOTTOM_RUNNING = Color.rgb(8, 12, 22)
        val COLOR_BG_TOP_PENDING = Color.rgb(30, 22, 13)
        val COLOR_BG_BOTTOM_PENDING = Color.rgb(14, 11, 8)

        val COLOR_BORDER_A_RUNNING = Color.argb(235, 162, 246, 224)
        val COLOR_BORDER_B_RUNNING = Color.argb(200, 142, 162, 255)
        val COLOR_BORDER_C_RUNNING = Color.argb(140, 44, 68, 108)
        val COLOR_BORDER_D_RUNNING = Color.argb(190, 96, 214, 192)

        val COLOR_BORDER_A_PENDING = Color.argb(242, 255, 232, 174)
        val COLOR_BORDER_B_PENDING = Color.argb(225, 245, 192, 107)
        val COLOR_BORDER_C_PENDING = Color.argb(145, 118, 76, 24)
        val COLOR_BORDER_D_PENDING = Color.argb(210, 245, 192, 107)

        val COLOR_GLOW_RUNNING = Color.rgb(111, 227, 193)
        val COLOR_GLOW_PENDING = Color.rgb(245, 192, 107)

        val COLOR_BADGE_CENTER_RUNNING = Color.rgb(20, 44, 72)
        val COLOR_BADGE_EDGE_RUNNING = Color.rgb(7, 14, 27)
        val COLOR_BADGE_CENTER_PENDING = Color.rgb(54, 37, 16)
        val COLOR_BADGE_EDGE_PENDING = Color.rgb(16, 12, 9)

        val COLOR_WATER_DEEP = Color.rgb(8, 22, 42)
        val COLOR_WATER_DEEP_PENDING = Color.rgb(32, 21, 10)

        val COLOR_MINT = Color.rgb(111, 227, 193)
        val COLOR_MINT_BRIGHT = Color.rgb(172, 249, 227)
        val COLOR_PERIWINKLE = Color.rgb(142, 162, 255)
        val COLOR_AMBER = Color.rgb(245, 192, 107)
        val COLOR_AMBER_LIGHT = Color.rgb(255, 230, 172)

        val COLOR_TAIL_TOP_RUNNING = Color.rgb(154, 248, 222)
        val COLOR_TAIL_TOP_COMPLETE = Color.rgb(184, 255, 234)
        val COLOR_TAIL_MID_RUNNING = Color.rgb(86, 192, 222)
        val COLOR_TAIL_BASE_RUNNING = Color.rgb(34, 76, 142)

        val COLOR_TAIL_TOP_PENDING = Color.rgb(255, 232, 176)
        val COLOR_TAIL_MID_PENDING = Color.rgb(240, 176, 78)
        val COLOR_TAIL_BASE_PENDING = Color.rgb(122, 70, 22)

        val COLOR_TEXT_PRIMARY = Color.rgb(239, 244, 252)
        val COLOR_TEXT_PENDING = Color.rgb(255, 244, 222)
        val COLOR_COUNT_RUNNING = Color.rgb(198, 232, 236)

        val DROPLET_CONFIGS = arrayOf(
            DropletConfig(startX = -0.34f, velX = -0.38f, peakY = 0.56f, endDropY = 0.14f, radiusDp = 1.1f, delay = 0.00f, span = 0.80f),
            DropletConfig(startX = -0.14f, velX = -0.22f, peakY = 0.72f, endDropY = 0.10f, radiusDp = 0.85f, delay = 0.10f, span = 0.74f),
            DropletConfig(startX = 0.24f, velX = 0.42f, peakY = 0.68f, endDropY = 0.14f, radiusDp = 1.15f, delay = 0.04f, span = 0.82f),
            DropletConfig(startX = 0.40f, velX = 0.26f, peakY = 0.48f, endDropY = 0.12f, radiusDp = 0.82f, delay = 0.16f, span = 0.72f),
        )
    }
}
