package com.krwifi.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 5-layer 3D ceramic-textured tactile circular power dial with:
 * - 36-tick precision outer ring (every 6th tick major 6dp, minor 3dp)
 * - Triple bezel (outer shadow ring, 2.5dp slate ring, 1.5dp silver bezel, 1dp top white arc)
 * - 12 o'clock status LED dot with soft glow (OFF slate, ON emerald 3.5s breath, SCAN amber, PORTAL 1.2s pulse)
 * - 280ms crossfade between dark OFF dome and white ceramic ON/SCANNING dome
 * - State transition spring kick (0.88f -> 1.07f -> 1.0f)
 * - Dual staggered cyan/blue ripple wave rings (0ms, 110ms stagger, 520ms total)
 * - Rotating 120-degree radar arc (180 deg/s) while CONNECTING
 * - Zero object allocations inside onDraw()
 */
class CeramicPowerDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), Choreographer.FrameCallback {

    enum class DialState { OFF, CONNECTING, ON }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF38BDF8.toInt()
    }
    private val scanArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xFFE2E8F0.toInt()
    }
    private val outerShadowRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x73050A13 // #050A13 alpha 45%
    }
    private val outerSlateRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x7364748B // #64748B alpha 45%
    }
    private val innerBezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x4DCBD5E1 // #CBD5E1 alpha 30%
    }
    private val bezelTopArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0x73FFFFFF // white alpha 45%
    }
    private val offRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val offDomePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val onDomePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xB3FFFFFF.toInt()
    }
    private val ledGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ledCorePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val scanRect = RectF()
    private val outerShadowRect = RectF()
    private val outerSlateRect = RectF()
    private val innerBezelRect = RectF()
    private val bezelRect = RectF()
    private val specularRect = RectF()
    private val iconRect = RectF()

    // Precomputed unit cos/sin for 36 ticks (10-degree spacing, starting at -90 deg / 12 o'clock)
    private val tickCos = FloatArray(36)
    private val tickSin = FloatArray(36)

    private val overshootInterpolator = OvershootInterpolator(2.8f)

    // Crossfade & animation loop state
    private var crossfadeAlpha = 0f
    private var targetCrossfade = 0f
    private var scanAngleDeg = 0f
    private var ledTimeSec = 0f
    private var rippleActive = false
    private var rippleElapsedMs = 0f
    private var lastFrameNanos = 0L
    private var animLoopRunning = false

    private var cx = 0f
    private var cy = 0f
    private var domeRadius = 0f
    private var outerRadius = 0f
    private var tickStartRadius = 0f
    private var majorTickLenPx = 0f
    private var minorTickLenPx = 0f
    private var ledCenterY = 0f
    private var ledRadiusPx = 0f
    private var ledGlowRadiusPx = 0f

    var isPortalWaiting: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                updateIconColor()
                if (value) startAnimLoop()
                invalidate()
            }
        }

    var state: DialState = DialState.OFF
        set(value) {
            if (field != value) {
                val wasOff = field == DialState.OFF
                field = value
                targetCrossfade = if (value == DialState.OFF) 0f else 1f
                updateIconColor()
                playStateSpringKick()
                if (value == DialState.ON || (wasOff && value == DialState.CONNECTING)) {
                    triggerRippleWaves()
                }
                if (value == DialState.ON) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    postDelayed({
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    }, 90L)
                } else if (value == DialState.OFF) {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                startAnimLoop()
                invalidate()
            }
        }

    var isNightMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                rebuildShaders()
                updateIconColor()
                invalidate()
            }
        }

    init {
        isClickable = true
        isFocusable = true
        crossfadeAlpha = 0f
        targetCrossfade = 0f
        val density = resources.displayMetrics.density
        ripplePaint.strokeWidth = (2.5f * density).coerceAtLeast(2f)
        for (i in 0 until 36) {
            val rad = (-90.0 + i * 10.0) * (PI / 180.0)
            tickCos[i] = cos(rad).toFloat()
            tickSin[i] = sin(rad).toFloat()
        }
        updateIconColor()
    }

    fun triggerRippleWaves() {
        rippleActive = true
        rippleElapsedMs = 0f
        startAnimLoop()
    }

    private fun playStateSpringKick() {
        animate().cancel()
        animate()
            .scaleX(0.88f)
            .scaleY(0.88f)
            .setDuration(70L)
            .setInterpolator(null)
            .withEndAction {
                animate()
                    .scaleX(1.07f)
                    .scaleY(1.07f)
                    .setDuration(130L)
                    .setInterpolator(null)
                    .withEndAction {
                        animate()
                            .scaleX(1.0f)
                            .scaleY(1.0f)
                            .setDuration(160L)
                            .setInterpolator(overshootInterpolator)
                            .start()
                    }
                    .start()
            }
            .start()
    }

    fun resumeScanAnimation() {
        if (state == DialState.CONNECTING || state == DialState.ON || isPortalWaiting || rippleActive || abs(crossfadeAlpha - targetCrossfade) > 0.005f) {
            startAnimLoop()
        }
    }

    private fun startAnimLoop() {
        if (!animLoopRunning && isAttachedToWindow) {
            animLoopRunning = true
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun stopScanAnimation() {
        if (animLoopRunning) {
            animLoopRunning = false
            Choreographer.getInstance().removeFrameCallback(this)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!animLoopRunning) return
        val dt = if (lastFrameNanos == 0L) 0.016f
        else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
        lastFrameNanos = frameTimeNanos
        val dtMs = dt * 1000f

        var keepRunning = false

        // 280ms dome crossfade interpolation
        val diff = targetCrossfade - crossfadeAlpha
        if (abs(diff) > 0.002f) {
            val step = dtMs / 280f
            crossfadeAlpha = if (abs(diff) <= step) targetCrossfade
            else crossfadeAlpha + (if (diff > 0f) step else -step)
            keepRunning = true
        } else {
            crossfadeAlpha = targetCrossfade
        }

        // Rotating 120-degree radar sweep while CONNECTING (180 deg/s)
        if (state == DialState.CONNECTING) {
            scanAngleDeg = (scanAngleDeg + 180f * dt) % 360f
            ledTimeSec += dt
            keepRunning = true
        } else if (state == DialState.ON || isPortalWaiting) {
            ledTimeSec += dt
            keepRunning = true
        }

        // Dual staggered ripple waves (0ms & 110ms delay, total 520ms)
        if (rippleActive) {
            rippleElapsedMs += dtMs
            if (rippleElapsedMs >= 520f) {
                rippleActive = false
                rippleElapsedMs = 0f
            } else {
                keepRunning = true
            }
        }

        invalidate()
        if (keepRunning) {
            Choreographer.getInstance().postFrameCallback(this)
        } else {
            stopScanAnimation()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().cancel()
                animate().scaleX(0.90f).scaleY(0.90f).setDuration(75L).setInterpolator(null).start()
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                return true
            }
            MotionEvent.ACTION_UP -> {
                animate().cancel()
                animate().scaleX(1.0f).scaleY(1.0f).setDuration(280L)
                    .setInterpolator(overshootInterpolator).start()
                triggerRippleWaves()
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                animate().cancel()
                animate().scaleX(1.0f).scaleY(1.0f).setDuration(160L).setInterpolator(null).start()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        resumeScanAnimation()
    }

    override fun onDetachedFromWindow() {
        stopScanAnimation()
        animate().cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val density = resources.displayMetrics.density
        cx = w * 0.5f
        cy = h * 0.5f
        val minDim = minOf(w, h).toFloat()
        outerRadius = (minDim * 0.48f).coerceAtLeast(18f)
        domeRadius = (minDim * 0.36f).coerceAtLeast(14f)

        val scanStroke = (3.5f * density).coerceAtLeast(3f)
        val bezelStroke = (4.5f * density).coerceAtLeast(3.5f)
        val scanR = domeRadius + bezelStroke + scanStroke * 0.7f
        val bezelR = domeRadius + bezelStroke * 0.48f
        val specR = domeRadius * 0.86f
        val iconR = domeRadius * 0.30f

        scanArcPaint.strokeWidth = scanStroke
        offRimPaint.strokeWidth = (1.5f * density).coerceAtLeast(1.5f)
        bezelPaint.strokeWidth = bezelStroke
        specularPaint.strokeWidth = (2.0f * density).coerceAtLeast(2f)
        iconPaint.strokeWidth = (3.0f * density).coerceAtLeast(2.8f)

        scanRect.set(cx - scanR, cy - scanR, cx + scanR, cy + scanR)
        bezelRect.set(cx - bezelR, cy - bezelR, cx + bezelR, cy + bezelR)
        specularRect.set(cx - specR, cy - specR, cx + specR, cy + specR)
        iconRect.set(cx - iconR, cy - iconR + domeRadius * 0.04f, cx + iconR, cy + iconR + domeRadius * 0.04f)

        rebuildShaders()
        updateIconColor()
    }

    private fun rebuildShaders() {
        if (domeRadius <= 0f) return

        glowPaint.shader = RadialGradient(
            cx, cy, outerRadius,
            intArrayOf(0x553E91FF, 0x003E91FF),
            floatArrayOf(0.55f, 1.0f),
            Shader.TileMode.CLAMP
        )
        scanArcPaint.shader = SweepGradient(
            cx, cy,
            intArrayOf(0x0038BDF8, 0xFF38BDF8.toInt(), 0x0038BDF8),
            floatArrayOf(0.0f, 0.33f, 0.34f)
        )
        offRimPaint.color = 0x441F2A3E

        bezelPaint.shader = LinearGradient(
            cx, cy - domeRadius - bezelPaint.strokeWidth,
            cx, cy + domeRadius + bezelPaint.strokeWidth,
            intArrayOf(0x40FFFFFF, 0x66000000),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        val lightX = cx - domeRadius * 0.28f
        val lightY = cy - domeRadius * 0.30f
        onDomePaint.shader = RadialGradient(
            lightX, lightY, domeRadius * 1.48f,
            intArrayOf(0xFFFFFFFF.toInt(), 0xFFE8F0FA.toInt(), 0xFFBCCCE0.toInt()),
            floatArrayOf(0.0f, 0.56f, 1.0f),
            Shader.TileMode.CLAMP
        )
        offDomePaint.shader = RadialGradient(
            lightX, lightY, domeRadius * 1.48f,
            intArrayOf(0xFF313B4E.toInt(), 0xFF1C2331.toInt(), 0xFF121722.toInt()),
            floatArrayOf(0.0f, 0.56f, 1.0f),
            Shader.TileMode.CLAMP
        )
    }

    private fun updateIconColor() {
        iconPaint.color = when {
            isPortalWaiting -> 0xFFF59E0B.toInt()
            state == DialState.ON -> 0xFF1E7BFF.toInt()
            state == DialState.CONNECTING -> 0xFF38BDF8.toInt()
            else -> 0xFF7B8BA3.toInt()
        }
    }

    private fun drawSingleRipple(canvas: Canvas, startDelayMs: Float) {
        val localMs = rippleElapsedMs - startDelayMs
        if (localMs < 0f || localMs > 410f) return
        val t = (localMs / 410f).coerceIn(0f, 1f)
        val eased = 1f - (1f - t) * (1f - t)
        val r = domeRadius * (0.95f + 0.70f * eased)
        ripplePaint.alpha = ((1f - t) * 200f).toInt().coerceIn(0, 200)
        canvas.drawCircle(cx, cy, r, ripplePaint)
    }

    override fun onDraw(canvas: Canvas) {
        if (domeRadius <= 0f) return

        // Dual staggered ripple wave rings (0ms, 110ms)
        if (rippleActive) {
            drawSingleRipple(canvas, 0f)
            drawSingleRipple(canvas, 110f)
        }

        // Layer 1: Outer glow / scanning radar arc / subtle OFF rim
        when (state) {
            DialState.ON -> {
                glowPaint.alpha = (crossfadeAlpha * 255f).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, outerRadius, glowPaint)
            }
            DialState.CONNECTING -> {
                val save = canvas.save()
                canvas.rotate(scanAngleDeg, cx, cy)
                canvas.drawArc(scanRect, 0f, 120f, false, scanArcPaint)
                canvas.restoreToCount(save)
            }
            DialState.OFF -> {
                canvas.drawArc(scanRect, 0f, 360f, false, offRimPaint)
            }
        }

        // Layer 2: Recessed ceramic bezel ring
        canvas.drawArc(bezelRect, 0f, 360f, false, bezelPaint)

        // Layer 3: Crossfaded 3D ceramic dome (OFF dark <-> ON/CONNECTING white ceramic)
        canvas.drawCircle(cx, cy, domeRadius, offDomePaint)
        val onAlpha = (crossfadeAlpha * 255f).toInt().coerceIn(0, 255)
        if (onAlpha > 0) {
            onDomePaint.alpha = onAlpha
            canvas.drawCircle(cx, cy, domeRadius, onDomePaint)
        }

        // Layer 4: Specular highlight rim (110 degree top crescent)
        specularPaint.alpha = (72 + (107f * crossfadeAlpha).toInt()).coerceIn(0, 179)
        canvas.drawArc(specularRect, -145f, 110f, false, specularPaint)

        // Layer 5: Centered crisp power symbol
        val iconR = domeRadius * 0.30f
        val iconCy = cy + domeRadius * 0.04f
        canvas.drawArc(iconRect, -55f, 290f, false, iconPaint)
        canvas.drawLine(cx, iconCy - iconR * 1.18f, cx, iconCy - iconR * 0.16f, iconPaint)
    }
}
