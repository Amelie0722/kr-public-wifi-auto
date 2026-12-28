package com.krwifi.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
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

/**
 * 5-layer 3D ceramic-textured circular power dial.
 * - Layer 1: Outer glow (ON: #553E91FF) / rotating 120-degree radar sweep (CONNECTING: 180 deg/s) / subtle dark rim (OFF)
 * - Layer 2: Recessed ceramic bezel ring (LinearGradient #40FFFFFF -> #66000000)
 * - Layer 3: 3D ceramic dome (top-left RadialGradient light or dark ceramic)
 * - Layer 4: Upper specular highlight crescent arc (110 degrees, #B3FFFFFF, 2dp)
 * - Layer 5: Centered crisp power symbol (ON: #1E7BFF, CONNECTING: #38BDF8, OFF: #7B8BA3)
 * Zero object allocations inside onDraw().
 */
class CeramicPowerDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), Choreographer.FrameCallback {

    enum class DialState { OFF, CONNECTING, ON }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scanArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val offRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val domePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xB3FFFFFF.toInt()
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val scanRect = RectF()
    private val bezelRect = RectF()
    private val specularRect = RectF()
    private val iconRect = RectF()

    private val overshootInterpolator = OvershootInterpolator(2.8f)

    private var scanAngleDeg = 0f
    private var lastFrameNanos = 0L
    private var scanLoopRunning = false

    private var cx = 0f
    private var cy = 0f
    private var domeRadius = 0f
    private var outerRadius = 0f

    var state: DialState = DialState.OFF
        set(value) {
            if (field != value) {
                field = value
                rebuildShaders()
                updateIconColor()
                if (value == DialState.CONNECTING) {
                    resumeScanAnimation()
                } else {
                    stopScanAnimation()
                }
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
        updateIconColor()
    }

    fun resumeScanAnimation() {
        if (state == DialState.CONNECTING && !scanLoopRunning && isAttachedToWindow) {
            scanLoopRunning = true
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun stopScanAnimation() {
        if (scanLoopRunning) {
            scanLoopRunning = false
            Choreographer.getInstance().removeFrameCallback(this)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!scanLoopRunning || state != DialState.CONNECTING) {
            stopScanAnimation()
            return
        }
        val dt = if (lastFrameNanos == 0L) 0.016f
        else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
        lastFrameNanos = frameTimeNanos

        scanAngleDeg = (scanAngleDeg + 180f * dt) % 360f
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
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
        if (state == DialState.CONNECTING) {
            resumeScanAnimation()
        }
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

        // Layer 1: Outer glow / radar sweep shader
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

        // Layer 2: Ceramic recessed bezel gradient
        bezelPaint.shader = LinearGradient(
            cx, cy - domeRadius - bezelPaint.strokeWidth,
            cx, cy + domeRadius + bezelPaint.strokeWidth,
            intArrayOf(0x40FFFFFF, 0x66000000),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        // Layer 3: 3D ceramic dome (top-left light offset)
        val lightX = cx - domeRadius * 0.28f
        val lightY = cy - domeRadius * 0.30f
        val domeColors = if (state == DialState.ON || state == DialState.CONNECTING) {
            intArrayOf(0xFFFFFFFF.toInt(), 0xFFE8F0FA.toInt(), 0xFFBCCCE0.toInt())
        } else {
            intArrayOf(0xFF313B4E.toInt(), 0xFF1C2331.toInt(), 0xFF121722.toInt())
        }
        domePaint.shader = RadialGradient(
            lightX, lightY, domeRadius * 1.48f,
            domeColors,
            floatArrayOf(0.0f, 0.56f, 1.0f),
            Shader.TileMode.CLAMP
        )
    }

    private fun updateIconColor() {
        iconPaint.color = when (state) {
            DialState.ON -> 0xFF1E7BFF.toInt()
            DialState.CONNECTING -> 0xFF38BDF8.toInt()
            DialState.OFF -> 0xFF7B8BA3.toInt()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (domeRadius <= 0f) return

        // Layer 1: Outer glow / scanning radar arc / subtle OFF rim
        when (state) {
            DialState.ON -> {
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

        // Layer 3: 3D ceramic dome
        canvas.drawCircle(cx, cy, domeRadius, domePaint)

        // Layer 4: Specular highlight rim (110 degree top crescent)
        canvas.drawArc(specularRect, -145f, 110f, false, specularPaint)

        // Layer 5: Centered crisp power symbol
        val iconR = domeRadius * 0.30f
        val iconCy = cy + domeRadius * 0.04f
        canvas.drawArc(iconRect, -55f, 290f, false, iconPaint)
        canvas.drawLine(cx, iconCy - iconR * 1.18f, cx, iconCy - iconR * 0.16f, iconPaint)
    }
}
