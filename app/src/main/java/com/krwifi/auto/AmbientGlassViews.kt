package com.krwifi.auto

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Option A Architectural Ambient Glass Design System (Phase 1 Locked Tokens).
 * - Zero fake venue Canvas shapes (no ellipses, steam curves, KTX streaks, or radar).
 * - Unified 350ms venue crossfade ready for Phase 2 WebP attachment.
 */
object OptionATokens {
    const val BG_BASE = 0xFF0B1018.toInt()
    const val SURFACE_GLASS = 0xC7141B26.toInt()       // #141B26 @ 78%
    const val SURFACE_SHEET = 0xEB101620.toInt()       // #101620 @ 92%
    const val SURFACE_CARD = 0xCC182130.toInt()        // #182130 @ 80%
    const val BORDER_GLASS = 0x1FFFFFFF                // #FFFFFF @ 12%
    const val BORDER_STRONG = 0x33FFFFFF               // #FFFFFF @ 20%

    const val TEXT_PRIMARY = 0xFFF8FAFC.toInt()
    const val TEXT_SECONDARY = 0xFFCBD5E1.toInt()
    const val TEXT_MUTED = 0xFF94A3B8.toInt()

    const val ACCENT_IDLE = 0xFF3B82F6.toInt()
    const val ACCENT_SCANNING = 0xFF60A5FA.toInt()
    const val ACCENT_SECURE = 0xFF10B981.toInt()
    const val ACCENT_OPEN_WARN = 0xFFF59E0B.toInt()

    const val SCRIM_TOP = 0xB80B1018.toInt()           // 72%
    const val SCRIM_MID = 0x8C0B1018.toInt()           // 55%
    const val SCRIM_BOTTOM = 0xD90B1018.toInt()        // 85%

    fun stateAccent(state: ConnectionVisualState): Int = when (state) {
        ConnectionVisualState.IDLE -> ACCENT_IDLE
        ConnectionVisualState.SCANNING -> ACCENT_SCANNING
        ConnectionVisualState.SECURE_CONNECTED -> ACCENT_SECURE
        ConnectionVisualState.OPEN_WARNING -> ACCENT_OPEN_WARN
    }

    fun venueAmbientTint(venueId: String): Int = when (venueId) {
        "rail" -> 0xFF1D4ED8.toInt()
        "subway" -> 0xFF0F766E.toInt()
        "groundrail" -> 0xFF0369A1.toInt()
        "bus" -> 0xFF2563EB.toInt()
        "airport" -> 0xFF0284C7.toInt()
        "public" -> 0xFF0D9488.toInt()
        "cafe" -> 0xFFB45309.toInt()
        "mall" -> 0xFF6D28D9.toInt()
        "store" -> 0xFF059669.toInt()
        "campus" -> 0xFF4338CA.toInt()
        else -> 0xFF1E3A5F.toInt()
    }

    fun glassCardDrawable(
        density: Float,
        fillColor: Int = SURFACE_GLASS,
        strokeColor: Int = BORDER_GLASS,
        radiusDp: Float = 20f
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
        cornerRadius = radiusDp * density
    }

    fun pillDrawable(
        density: Float,
        fillColor: Int = SURFACE_GLASS,
        strokeColor: Int = BORDER_GLASS
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
        cornerRadius = 999f * density
    }
}

/**
 * Full-screen Option A ambient backdrop with 350ms smooth crossfade between venues/states.
 * Phase 2 will attach ARGB_8888 post-processed WebPs behind the identical vignette scrim.
 */
class AmbientBackdropView(context: Context) : View(context) {
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val evaluator = ArgbEvaluator()

    private var currentVenueTint = OptionATokens.venueAmbientTint("open")
    private var currentStateTint = OptionATokens.ACCENT_IDLE
    private var tintAnimator: ValueAnimator? = null

    fun transitionTo(venueId: String, state: ConnectionVisualState, animate: Boolean = true) {
        val targetVenue = OptionATokens.venueAmbientTint(venueId)
        val targetState = OptionATokens.stateAccent(state)
        if (targetVenue == currentVenueTint && targetState == currentStateTint) return

        tintAnimator?.cancel()
        if (!animate) {
            currentVenueTint = targetVenue
            currentStateTint = targetState
            invalidate()
            return
        }

        val startVenue = currentVenueTint
        val startState = currentStateTint
        tintAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 350L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                currentVenueTint = evaluator.evaluate(f, startVenue, targetVenue) as Int
                currentStateTint = evaluator.evaluate(f, startState, targetState) as Int
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Deep architectural slate base
        basePaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(0xFF0E1624.toInt(), OptionATokens.BG_BASE, 0xFF070B11.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, basePaint)

        // 2. Soft upper ambient venue aura (non-figurative atmospheric depth)
        val venueGlow = applyAlpha(currentVenueTint, 0x47) // ~28%
        glowPaint.shader = RadialGradient(
            w * 0.5f, h * 0.24f, w * 0.85f,
            intArrayOf(venueGlow, applyAlpha(currentVenueTint, 0x16), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, glowPaint)

        // 3. Center core state aura behind the 156dp Wi-Fi button
        val stateGlow = applyAlpha(currentStateTint, 0x38) // ~22%
        glowPaint.shader = RadialGradient(
            w * 0.5f, h * 0.44f, w * 0.62f,
            intArrayOf(stateGlow, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, glowPaint)

        // 4. Unified vignette scrim (top 72% -> mid 55% -> bottom 85%)
        scrimPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                applyAlpha(OptionATokens.BG_BASE, 0x8C),
                applyAlpha(OptionATokens.BG_BASE, 0x24),
                applyAlpha(OptionATokens.BG_BASE, 0xC4)
            ),
            floatArrayOf(0f, 0.46f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, scrimPaint)
    }

    override fun onDetachedFromWindow() {
        tintAnimator?.cancel()
        tintAnimator = null
        super.onDetachedFromWindow()
    }

    private fun applyAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
    }
}

/**
 * Dead-center 156dp circular glass-core Wi-Fi Connect/Disconnect button.
 * - 4 states: IDLE (#3B82F6), SCANNING (#60A5FA + pulse), SECURE_CONNECTED (#10B981), OPEN_WARNING (#F59E0B).
 * - Permissionless View.performHapticFeedback on tap.
 */
class CoreWifiButtonView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val evaluator = ArgbEvaluator()

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glassFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val wifiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = OptionATokens.TEXT_PRIMARY
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = OptionATokens.TEXT_PRIMARY
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OptionATokens.TEXT_SECONDARY
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
        isFakeBoldText = true
    }

    private val arcRect = RectF()
    private var state: ConnectionVisualState = ConnectionVisualState.IDLE
    private var currentAccent: Int = OptionATokens.ACCENT_IDLE
    private var pulseFraction: Float = 0f

    private var colorAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Wi-Fi 연결 또는 해제"
    }

    fun setVisualState(newState: ConnectionVisualState, animate: Boolean = true) {
        val targetColor = OptionATokens.stateAccent(newState)
        val stateChanged = state != newState
        state = newState

        if (animate && stateChanged) {
            colorAnimator?.cancel()
            val startColor = currentAccent
            colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 300L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    currentAccent = evaluator.evaluate(it.animatedValue as Float, startColor, targetColor) as Int
                    invalidate()
                }
                start()
            }
        } else {
            currentAccent = targetColor
        }

        if (newState == ConnectionVisualState.SCANNING) {
            startPulse()
        } else {
            stopPulse()
        }

        contentDescription = when (newState) {
            ConnectionVisualState.IDLE -> "탭하여 공공 Wi-Fi 연결"
            ConnectionVisualState.SCANNING -> "주변 공공 Wi-Fi 탐색 중"
            ConnectionVisualState.SECURE_CONNECTED -> "안심 보안 Wi-Fi 연결됨. 탭하여 해제"
            ConnectionVisualState.OPEN_WARNING -> "개방형 Wi-Fi 연결됨. 탭하여 해제"
        }
        invalidate()
    }

    private fun startPulse() {
        if (pulseAnimator?.isRunning == true) return
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                pulseFraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        pulseFraction = 0f
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().scaleX(0.94f).scaleY(0.94f).setDuration(110L).start()
            }
            MotionEvent.ACTION_UP -> {
                animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            }
            MotionEvent.ACTION_CANCEL -> {
                animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = min(width, height) * 0.5f - 10f * density
        if (radius <= 0f) return

        // 1. Scanning animated halo ring
        if (state == ConnectionVisualState.SCANNING) {
            val haloR = radius + (10f * density * pulseFraction)
            val alpha = ((1f - pulseFraction) * 165).toInt().coerceIn(0, 255)
            haloPaint.color = (currentAccent and 0x00FFFFFF) or (alpha shl 24)
            haloPaint.strokeWidth = 2.5f * density
            canvas.drawCircle(cx, cy, haloR, haloPaint)
        } else {
            // Subtle static ambient ring
            haloPaint.color = (currentAccent and 0x00FFFFFF) or (0x2E shl 24)
            haloPaint.strokeWidth = 6f * density
            canvas.drawCircle(cx, cy, radius + 2f * density, haloPaint)
        }

        // 2. Glass sphere fill
        glassFillPaint.shader = RadialGradient(
            cx, cy - radius * 0.35f, radius * 1.25f,
            intArrayOf(
                blendColor(0xFF1E293B.toInt(), currentAccent, 0.22f),
                0xE0111827.toInt(),
                0xF00B1018.toInt()
            ),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, glassFillPaint)

        // 3. Outer accent border + inner glass highlight rim
        ringPaint.color = currentAccent
        ringPaint.strokeWidth = 2.4f * density
        canvas.drawCircle(cx, cy, radius, ringPaint)

        innerRimPaint.color = OptionATokens.BORDER_GLASS
        innerRimPaint.strokeWidth = 1f * density
        canvas.drawCircle(cx, cy, radius - 3f * density, innerRimPaint)

        // 4. Crisp vector Wi-Fi glyph (shifted slightly up to give room for action label)
        val iconCy = cy + 6f * density
        val strokeW = 3.8f * density
        wifiPaint.strokeWidth = strokeW
        wifiPaint.color = if (state == ConnectionVisualState.IDLE) OptionATokens.TEXT_PRIMARY else OptionATokens.TEXT_PRIMARY

        val radii = floatArrayOf(13f * density, 23f * density, 33f * density)
        for (r in radii) {
            arcRect.set(cx - r, iconCy - r, cx + r, iconCy + r)
            canvas.drawArc(arcRect, -135f, 90f, false, wifiPaint)
        }
        dotPaint.color = currentAccent
        canvas.drawCircle(cx, iconCy - 1f * density, 4.2f * density, dotPaint)

        // 5. Compact action cue inside bottom of circle
        val actionCue = when (state) {
            ConnectionVisualState.IDLE -> "연결"
            ConnectionVisualState.SCANNING -> "탐색 중"
            ConnectionVisualState.SECURE_CONNECTED -> "연결 해제"
            ConnectionVisualState.OPEN_WARNING -> "연결 해제"
        }
        labelPaint.color = when (state) {
            ConnectionVisualState.SECURE_CONNECTED -> 0xFF6EE7B7.toInt()
            ConnectionVisualState.OPEN_WARNING -> 0xFFFCD34D.toInt()
            else -> OptionATokens.TEXT_SECONDARY
        }
        canvas.drawText(actionCue, cx, cy + radius * 0.56f, labelPaint)
    }

    override fun onDetachedFromWindow() {
        colorAnimator?.cancel()
        stopPulse()
        super.onDetachedFromWindow()
    }

    private fun blendColor(base: Int, tint: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val r = (Color.red(base) * inv + Color.red(tint) * ratio).toInt()
        val g = (Color.green(base) * inv + Color.green(tint) * ratio).toInt()
        val b = (Color.blue(base) * inv + Color.blue(tint) * ratio).toInt()
        return Color.argb(235, r, g, b)
    }
}

/** Crisp programmatic Settings gear icon (zero external drawable dependency). */
class SettingsGearIconView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OptionATokens.TEXT_PRIMARY
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val innerR = 4.2f * density
        val outerR = 8.2f * density
        val toothOuter = 10.6f * density

        canvas.drawCircle(cx, cy, innerR, paint)
        canvas.drawCircle(cx, cy, outerR, paint)
        for (i in 0 until 8) {
            val rad = Math.toRadians(i * 45.0)
            val sx = cx + (outerR - 0.5f * density) * cos(rad).toFloat()
            val sy = cy + (outerR - 0.5f * density) * sin(rad).toFloat()
            val ex = cx + toothOuter * cos(rad).toFloat()
            val ey = cy + toothOuter * sin(rad).toFloat()
            canvas.drawLine(sx, sy, ex, ey, paint)
        }
    }
}
