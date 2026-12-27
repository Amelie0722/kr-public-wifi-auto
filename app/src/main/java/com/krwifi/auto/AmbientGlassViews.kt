package com.krwifi.auto

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Samsung One UI + Material 3 Clean Native Utility Design System (Pure Android Framework Views).
 * - Zero photorealistic backgrounds, zero neon glows, zero colorful AI borders.
 * - Solid surfaces (#0D0F14 canvas / #191D24 cards / #161A22 100% opaque bottom sheet).
 * - Subtle top status wash (<= 11% alpha) + crisp 24dp Material Symbols-style vector venue icons.
 */
object OneUiTokens {
    const val BG_CANVAS = 0xFF0D0F14.toInt()
    const val SURFACE_CARD = 0xFF191D24.toInt()          // 100% opaque focus block
    const val SURFACE_CARD_ALT = 0xFF212631.toInt()      // subtle inner tile / pressed fill
    const val SURFACE_SHEET = 0xFF161A22.toInt()         // 100% opaque bottom sheet (0% bleed-through)
    const val SURFACE_DIALOG = 0xFF13171F.toInt()        // 100% opaque settings sheet
    const val SURFACE_CHIP = 0xFF232833.toInt()
    const val SCRIM_DIM = 0xB8000000.toInt()             // 72% modal dim behind bottom sheet
    const val DIVIDER_HAIRLINE = 0x18FFFFFF              // subtle 1dp list hairline

    const val TEXT_PRIMARY = 0xFFF8FAFC.toInt()          // >= 15:1 contrast on #191D24
    const val TEXT_SECONDARY = 0xFFCBD5E1.toInt()        // >= 10:1 contrast
    const val TEXT_MUTED = 0xFF94A3B8.toInt()            // >= 5.5:1 contrast (>= 4.5:1 WCAG AA)

    const val ACCENT_BLUE = 0xFF3B82F6.toInt()
    const val ACCENT_SCAN = 0xFF60A5FA.toInt()
    const val ACCENT_SECURE = 0xFF10B981.toInt()
    const val ACCENT_WARN = 0xFFF59E0B.toInt()
    const val ACCENT_PAUSED = 0xFF64748B.toInt()
    const val ACCENT_DANGER = 0xFFEF4444.toInt()

    fun stateAccent(state: ConnectionVisualState, masterPaused: Boolean = false): Int = when (state) {
        ConnectionVisualState.IDLE -> if (masterPaused) ACCENT_PAUSED else ACCENT_BLUE
        ConnectionVisualState.SCANNING -> ACCENT_SCAN
        ConnectionVisualState.SECURE_CONNECTED -> ACCENT_SECURE
        ConnectionVisualState.OPEN_WARNING -> ACCENT_WARN
    }

    /** Clean, single Korean venue label (eliminates any "후보 · 후보" duplicate suffixes). */
    fun cleanVenueLabel(venueId: String, fallbackLabel: String? = null): String {
        val mapped = when (venueId.lowercase()) {
            "rail" -> "고속철도"
            "subway" -> "지하철"
            "groundrail" -> "지상철 · 철교"
            "bus" -> "시내 · 고속버스"
            "airport" -> "공항 · 터미널"
            "public" -> "공공 공간"
            "cafe" -> "카페"
            "mall" -> "쇼핑몰 · 복합시설"
            "store" -> "편의점 · 매장"
            "campus" -> "병원 · 캠퍼스"
            "open" -> "주변 공간"
            else -> null
        }
        if (mapped != null) return mapped
        val cleaned = fallbackLabel.orEmpty()
            .replace("후보", "")
            .replace("대기 중", "")
            .split("·")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" · ")
        return cleaned.ifBlank { "주변 공간" }
    }

    fun roundedSurface(
        density: Float,
        fillColor: Int = SURFACE_CARD,
        radiusDp: Float = 24f,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthDp: Float = 0f
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = radiusDp * density
        if (strokeWidthDp > 0f && strokeColor != Color.TRANSPARENT) {
            setStroke((strokeWidthDp * density).toInt().coerceAtLeast(1), strokeColor)
        }
    }

    fun topRoundedSurface(
        density: Float,
        fillColor: Int = SURFACE_SHEET,
        topRadiusDp: Float = 28f
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        val r = topRadiusDp * density
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }

    fun pillDrawable(
        density: Float,
        fillColor: Int = SURFACE_CHIP,
        strokeColor: Int = Color.TRANSPARENT
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = 999f * density
        if (strokeColor != Color.TRANSPARENT) {
            setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
        }
    }

    fun tintedFill(accent: Int, alpha: Int): Int {
        return (accent and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
    }
}

/**
 * Calm solid canvas (#0D0F14) with an ultra-subtle top status gradient (max 11% alpha).
 * Zero bitmap decoding, zero blur hacks, constant 120Hz.
 */
class OneUiSurfaceBackdropView(context: Context) : View(context) {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val evaluator = ArgbEvaluator()

    private var currentWashColor: Int = OneUiTokens.tintedFill(OneUiTokens.ACCENT_BLUE, 0x1A)
    private var animator: ValueAnimator? = null

    fun setStateTint(state: ConnectionVisualState, masterPaused: Boolean, wifiEnabled: Boolean, animate: Boolean = true) {
        val targetColor = when {
            !wifiEnabled || (state == ConnectionVisualState.IDLE && masterPaused) -> Color.TRANSPARENT
            state == ConnectionVisualState.SECURE_CONNECTED -> OneUiTokens.tintedFill(OneUiTokens.ACCENT_SECURE, 0x1E)
            state == ConnectionVisualState.OPEN_WARNING -> OneUiTokens.tintedFill(OneUiTokens.ACCENT_WARN, 0x1C)
            state == ConnectionVisualState.SCANNING -> OneUiTokens.tintedFill(OneUiTokens.ACCENT_SCAN, 0x1E)
            else -> OneUiTokens.tintedFill(OneUiTokens.ACCENT_BLUE, 0x18)
        }
        if (targetColor == currentWashColor) return

        animator?.cancel()
        if (!animate) {
            currentWashColor = targetColor
            invalidate()
            return
        }
        val start = currentWashColor
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                currentWashColor = evaluator.evaluate(it.animatedValue as Float, start, targetColor) as Int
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

        canvas.drawColor(OneUiTokens.BG_CANVAS)
        if (Color.alpha(currentWashColor) > 0) {
            bgPaint.shader = LinearGradient(
                0f, 0f, 0f, h * 0.34f,
                intArrayOf(currentWashColor, Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h * 0.34f, bgPaint)
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}

/**
 * Calm 60dp solid circular Wi-Fi status icon for the primary One UI status card (zero neon glow).
 */
class OneUiStatusIconView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val evaluator = ArgbEvaluator()

    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val wifiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arcRect = RectF()

    private var currentAccent: Int = OneUiTokens.ACCENT_BLUE
    private var isScanning: Boolean = false
    private var pulsePhase: Float = 0f

    private var colorAnim: ValueAnimator? = null
    private var pulseAnim: ValueAnimator? = null

    fun setVisualState(state: ConnectionVisualState, masterPaused: Boolean, animate: Boolean = true) {
        val target = OneUiTokens.stateAccent(state, masterPaused)
        isScanning = state == ConnectionVisualState.SCANNING

        if (animate && target != currentAccent) {
            colorAnim?.cancel()
            val start = currentAccent
            colorAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 250L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    currentAccent = evaluator.evaluate(it.animatedValue as Float, start, target) as Int
                    invalidate()
                }
                start()
            }
        } else {
            currentAccent = target
        }

        if (isScanning) {
            if (pulseAnim?.isRunning != true) {
                pulseAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1300L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        pulsePhase = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        } else {
            pulseAnim?.cancel()
            pulseAnim = null
            pulsePhase = 0f
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val r = min(width, height) * 0.5f - 4f * density
        if (r <= 0f) return

        // Tinted soft badge fill (One UI icon container)
        circlePaint.color = OneUiTokens.tintedFill(currentAccent, 0x26)
        canvas.drawCircle(cx, cy, r, circlePaint)

        // Subtle scanning progress ring
        if (isScanning) {
            val alpha = ((1f - pulsePhase) * 160).toInt().coerceIn(0, 255)
            ringPaint.color = OneUiTokens.tintedFill(currentAccent, alpha)
            ringPaint.strokeWidth = 2f * density
            canvas.drawCircle(cx, cy, r * (0.88f + 0.16f * pulsePhase), ringPaint)
        }

        // Crisp 3-arc Wi-Fi glyph
        val iconCy = cy + 6.5f * density
        wifiPaint.color = currentAccent
        wifiPaint.strokeWidth = 2.6f * density
        val radii = floatArrayOf(7.5f * density, 13f * density, 18.5f * density)
        for (rad in radii) {
            arcRect.set(cx - rad, iconCy - rad, cx + rad, iconCy + rad)
            canvas.drawArc(arcRect, -135f, 90f, false, wifiPaint)
        }
        dotPaint.color = currentAccent
        canvas.drawCircle(cx, iconCy - 0.5f * density, 2.4f * density, dotPaint)
    }

    override fun onDetachedFromWindow() {
        colorAnim?.cancel()
        pulseAnim?.cancel()
        super.onDetachedFromWindow()
    }
}

/**
 * Minimal single-stroke vector icons mapped 1:1 to Google Material Symbols 11 venue categories
 * (pure Canvas on 24dp grid, zero external icon library dependency).
 */
class VenueSymbolIconView(context: Context) : View(context) {
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = OneUiTokens.TEXT_PRIMARY
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = OneUiTokens.TEXT_PRIMARY
    }
    private val path = Path()
    private val rect = RectF()

    private var venueId: String = "open"

    fun setVenue(id: String, tintColor: Int) {
        venueId = id.lowercase()
        strokePaint.color = tintColor
        fillPaint.color = tintColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = min(width, height) / 24f
        if (s <= 0f) return
        val ox = (width - 24f * s) * 0.5f
        val oy = (height - 24f * s) * 0.5f

        canvas.save()
        canvas.translate(ox, oy)
        strokePaint.strokeWidth = 1.9f * s

        when (venueId) {
            "rail", "subway", "groundrail" -> {
                // train / subway / tram front outline
                rect.set(5f * s, 3.5f * s, 19f * s, 17f * s)
                canvas.drawRoundRect(rect, 3f * s, 3f * s, strokePaint)
                canvas.drawLine(5f * s, 11f * s, 19f * s, 11f * s, strokePaint)
                canvas.drawCircle(8.5f * s, 14f * s, 1.1f * s, fillPaint)
                canvas.drawCircle(15.5f * s, 14f * s, 1.1f * s, fillPaint)
                canvas.drawLine(8f * s, 17f * s, 6f * s, 20.5f * s, strokePaint)
                canvas.drawLine(16f * s, 17f * s, 18f * s, 20.5f * s, strokePaint)
                if (venueId == "groundrail") {
                    canvas.drawLine(9f * s, 2f * s, 15f * s, 2f * s, strokePaint)
                }
            }
            "bus" -> {
                // directions_bus
                rect.set(4.5f * s, 4f * s, 19.5f * s, 17.5f * s)
                canvas.drawRoundRect(rect, 2.5f * s, 2.5f * s, strokePaint)
                canvas.drawLine(4.5f * s, 11.5f * s, 19.5f * s, 11.5f * s, strokePaint)
                canvas.drawCircle(8f * s, 14.5f * s, 1.1f * s, fillPaint)
                canvas.drawCircle(16f * s, 14.5f * s, 1.1f * s, fillPaint)
                canvas.drawLine(7f * s, 17.5f * s, 7f * s, 20f * s, strokePaint)
                canvas.drawLine(17f * s, 17.5f * s, 17f * s, 20f * s, strokePaint)
            }
            "airport" -> {
                // flight
                path.reset()
                path.moveTo(12f * s, 3f * s)
                path.lineTo(12f * s, 20.5f * s)
                path.moveTo(4f * s, 12.5f * s)
                path.lineTo(12f * s, 8.5f * s)
                path.lineTo(20f * s, 12.5f * s)
                path.moveTo(8.5f * s, 19f * s)
                path.lineTo(12f * s, 17.5f * s)
                path.lineTo(15.5f * s, 19f * s)
                canvas.drawPath(path, strokePaint)
            }
            "cafe" -> {
                // local_cafe
                rect.set(4f * s, 6f * s, 16f * s, 15.5f * s)
                canvas.drawRoundRect(rect, 2f * s, 3f * s, strokePaint)
                rect.set(16f * s, 7.5f * s, 20f * s, 12.5f * s)
                canvas.drawArc(rect, -90f, 180f, false, strokePaint)
                canvas.drawLine(4f * s, 19f * s, 18f * s, 19f * s, strokePaint)
            }
            "mall" -> {
                // local_mall
                rect.set(5f * s, 8f * s, 19f * s, 20f * s)
                canvas.drawRoundRect(rect, 2f * s, 2f * s, strokePaint)
                rect.set(8.5f * s, 4f * s, 15.5f * s, 11f * s)
                canvas.drawArc(rect, 180f, 180f, false, strokePaint)
            }
            "store" -> {
                // storefront / local_convenience_store
                canvas.drawLine(4f * s, 7f * s, 20f * s, 7f * s, strokePaint)
                rect.set(5f * s, 7f * s, 19f * s, 19.5f * s)
                canvas.drawRoundRect(rect, 1.5f * s, 1.5f * s, strokePaint)
                canvas.drawLine(10f * s, 19.5f * s, 10f * s, 13.5f * s, strokePaint)
                canvas.drawLine(14f * s, 19.5f * s, 14f * s, 13.5f * s, strokePaint)
                canvas.drawLine(10f * s, 13.5f * s, 14f * s, 13.5f * s, strokePaint)
            }
            "campus" -> {
                // local_hospital
                rect.set(4.5f * s, 4.5f * s, 19.5f * s, 19.5f * s)
                canvas.drawRoundRect(rect, 3f * s, 3f * s, strokePaint)
                canvas.drawLine(12f * s, 8f * s, 12f * s, 16f * s, strokePaint)
                canvas.drawLine(8f * s, 12f * s, 16f * s, 12f * s, strokePaint)
            }
            "public" -> {
                // account_balance / public civic icon
                path.reset()
                path.moveTo(4f * s, 9f * s)
                path.lineTo(12f * s, 4f * s)
                path.lineTo(20f * s, 9f * s)
                path.close()
                canvas.drawPath(path, strokePaint)
                canvas.drawLine(6.5f * s, 11.5f * s, 6.5f * s, 17f * s, strokePaint)
                canvas.drawLine(12f * s, 11.5f * s, 12f * s, 17f * s, strokePaint)
                canvas.drawLine(17.5f * s, 11.5f * s, 17.5f * s, 17f * s, strokePaint)
                canvas.drawLine(4f * s, 19.5f * s, 20f * s, 19.5f * s, strokePaint)
            }
            else -> {
                // location_searching
                canvas.drawCircle(12f * s, 12f * s, 6.5f * s, strokePaint)
                canvas.drawCircle(12f * s, 12f * s, 2f * s, fillPaint)
                canvas.drawLine(12f * s, 2.5f * s, 12f * s, 5.5f * s, strokePaint)
                canvas.drawLine(12f * s, 18.5f * s, 12f * s, 21.5f * s, strokePaint)
                canvas.drawLine(2.5f * s, 12f * s, 5.5f * s, 12f * s, strokePaint)
                canvas.drawLine(18.5f * s, 12f * s, 21.5f * s, 12f * s, strokePaint)
            }
        }
        canvas.restore()
    }
}

/** Crisp programmatic Settings gear icon (zero external drawable dependency). */
class SettingsGearIconView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OneUiTokens.TEXT_PRIMARY
        style = Paint.Style.STROKE
        strokeWidth = 1.9f * density
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val innerR = 3.8f * density
        val outerR = 7.6f * density
        val toothOuter = 9.8f * density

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
