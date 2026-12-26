package com.krwifi.auto

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Option A Architectural Ambient Glass Design System (Phase 2 — Layout 2: Upper Showcase + Lower Thumb Zone).
 * - Data-driven VenueTheme registry with ARGB_8888 real photo decoding + 350ms crossfade.
 * - Crystal-clear upper showcase band (12%..48%) with zero heavy dimming over architectural focal points.
 * - Dynamic lower thumb-zone legibility ramp anchored directly to the live 156dp button coordinates.
 */
object OptionATokens {
    const val BG_BASE = 0xFF0B1018.toInt()
    const val SURFACE_GLASS = 0xC7141B26.toInt()       // #141B26 @ 78%
    const val SURFACE_SHEET = 0xED101620.toInt()       // #101620 @ 93%
    const val SURFACE_CARD = 0xCC182130.toInt()        // #182130 @ 80%
    const val BORDER_GLASS = 0x29FFFFFF                // #FFFFFF @ 16%
    const val BORDER_STRONG = 0x45FFFFFF               // #FFFFFF @ 27%

    const val TEXT_PRIMARY = 0xFFF8FAFC.toInt()
    const val TEXT_SECONDARY = 0xFFE2E8F0.toInt()
    const val TEXT_MUTED = 0xFF94A3B8.toInt()

    const val ACCENT_IDLE = 0xFF3B82F6.toInt()
    const val ACCENT_SCANNING = 0xFF60A5FA.toInt()
    const val ACCENT_SECURE = 0xFF10B981.toInt()
    const val ACCENT_OPEN_WARN = 0xFFF59E0B.toInt()

    fun stateAccent(state: ConnectionVisualState): Int = when (state) {
        ConnectionVisualState.IDLE -> ACCENT_IDLE
        ConnectionVisualState.SCANNING -> ACCENT_SCANNING
        ConnectionVisualState.SECURE_CONNECTED -> ACCENT_SECURE
        ConnectionVisualState.OPEN_WARNING -> ACCENT_OPEN_WARN
    }

    fun venueAmbientTint(venueId: String): Int = VenueThemeRegistry.of(venueId).accentColor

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

data class VenueTheme(
    val id: String,
    val dayLayers: List<String>,
    val nightLayers: List<String>,
    val accentColor: Int,
    val dayTopColor: Int,
    val dayBottomColor: Int,
    val nightTopColor: Int,
    val nightBottomColor: Int,
    val lowerScrimStrength: Float = 0.72f
)

object VenueThemeRegistry {
    private val themes: Map<String, VenueTheme> = listOf(
        // 5 Confirmed Real WebP Stages in drawable-nodpi/ (Method X: live verify first)
        VenueTheme(
            id = "open",
            dayLayers = listOf("stage_open_day"),
            nightLayers = listOf("stage_open_night"),
            accentColor = 0xFF38BDF8.toInt(),
            dayTopColor = 0xFF1E3A5F.toInt(),
            dayBottomColor = 0xFF0F2942.toInt(),
            nightTopColor = 0xFF0F1E36.toInt(),
            nightBottomColor = 0xFF08101C.toInt(),
            lowerScrimStrength = 0.72f
        ),
        VenueTheme(
            id = "rail",
            dayLayers = listOf("stage_rail_day"),
            nightLayers = listOf("stage_rail_night"),
            accentColor = 0xFF3B82F6.toInt(),
            dayTopColor = 0xFF1D4ED8.toInt(),
            dayBottomColor = 0xFF0F2447.toInt(),
            nightTopColor = 0xFF102042.toInt(),
            nightBottomColor = 0xFF090F1E.toInt(),
            lowerScrimStrength = 0.74f
        ),
        VenueTheme(
            id = "subway",
            dayLayers = listOf("stage_subway_tunnel_day", "stage_subway_psd_day", "stage_subway_fg_day"),
            nightLayers = listOf("stage_subway_tunnel_night", "stage_subway_psd_night", "stage_subway_fg_night"),
            accentColor = 0xFF14B8A6.toInt(),
            dayTopColor = 0xFF134E4A.toInt(),
            dayBottomColor = 0xFF0D282A.toInt(),
            nightTopColor = 0xFF0C2A2C.toInt(),
            nightBottomColor = 0xFF071317.toInt(),
            lowerScrimStrength = 0.76f
        ),
        VenueTheme(
            id = "cafe",
            dayLayers = listOf("stage_cafe_day"),
            nightLayers = listOf("stage_cafe_night"),
            accentColor = 0xFFF59E0B.toInt(),
            dayTopColor = 0xFF78350F.toInt(),
            dayBottomColor = 0xFF2E1A12.toInt(),
            nightTopColor = 0xFF3A1E12.toInt(),
            nightBottomColor = 0xFF140D0B.toInt(),
            lowerScrimStrength = 0.74f
        ),
        VenueTheme(
            id = "public",
            dayLayers = listOf("stage_public_day"),
            nightLayers = listOf("stage_public_night"),
            accentColor = 0xFF10B981.toInt(),
            dayTopColor = 0xFF0F766E.toInt(),
            dayBottomColor = 0xFF0D2B2C.toInt(),
            nightTopColor = 0xFF0D2F30.toInt(),
            nightBottomColor = 0xFF081418.toInt(),
            lowerScrimStrength = 0.74f
        ),
        // 6 Pre-wired Stages (auto-load WebP in Phase 2B; distinct color ambiance until bundled)
        VenueTheme(
            id = "airport",
            dayLayers = listOf("stage_airport_day"),
            nightLayers = listOf("stage_airport_night"),
            accentColor = 0xFF0EA5E9.toInt(),
            dayTopColor = 0xFF1E4E79.toInt(),
            dayBottomColor = 0xFF162C46.toInt(),
            nightTopColor = 0xFF122C4A.toInt(),
            nightBottomColor = 0xFF0B1626.toInt(),
            lowerScrimStrength = 0.72f
        ),
        VenueTheme(
            id = "mall",
            dayLayers = listOf("stage_mall_day"),
            nightLayers = listOf("stage_mall_night"),
            accentColor = 0xFFA78BFA.toInt(),
            dayTopColor = 0xFF6B4E3D.toInt(),
            dayBottomColor = 0xFF2B2238.toInt(),
            nightTopColor = 0xFF35244F.toInt(),
            nightBottomColor = 0xFF141024.toInt(),
            lowerScrimStrength = 0.74f
        ),
        VenueTheme(
            id = "bus",
            dayLayers = listOf("stage_bus_day"),
            nightLayers = listOf("stage_bus_night"),
            accentColor = 0xFF60A5FA.toInt(),
            dayTopColor = 0xFF1E3A8A.toInt(),
            dayBottomColor = 0xFF172542.toInt(),
            nightTopColor = 0xFF13244A.toInt(),
            nightBottomColor = 0xFF0A1120.toInt(),
            lowerScrimStrength = 0.72f
        ),
        VenueTheme(
            id = "groundrail",
            dayLayers = listOf("stage_groundrail_day"),
            nightLayers = listOf("stage_groundrail_night"),
            accentColor = 0xFF2DD4BF.toInt(),
            dayTopColor = 0xFF155E75.toInt(),
            dayBottomColor = 0xFF1B3A4B.toInt(),
            nightTopColor = 0xFF103848.toInt(),
            nightBottomColor = 0xFF0A1722.toInt(),
            lowerScrimStrength = 0.72f
        ),
        VenueTheme(
            id = "store",
            dayLayers = listOf("stage_store_day"),
            nightLayers = listOf("stage_store_night"),
            accentColor = 0xFF34D399.toInt(),
            dayTopColor = 0xFF423228.toInt(),
            dayBottomColor = 0xFF1A2624.toInt(),
            nightTopColor = 0xFF29211E.toInt(),
            nightBottomColor = 0xFF0F1616.toInt(),
            lowerScrimStrength = 0.74f
        ),
        VenueTheme(
            id = "campus",
            dayLayers = listOf("stage_campus_day"),
            nightLayers = listOf("stage_campus_night"),
            accentColor = 0xFF818CF8.toInt(),
            dayTopColor = 0xFF2E5A4C.toInt(),
            dayBottomColor = 0xFF1D2F3B.toInt(),
            nightTopColor = 0xFF1C3042.toInt(),
            nightBottomColor = 0xFF0D1524.toInt(),
            lowerScrimStrength = 0.74f
        )
    ).associateBy { it.id }

    fun of(venueId: String): VenueTheme = themes[venueId] ?: themes.getValue("open")

    fun hasDrawableAsset(context: Context, venueId: String, isNight: Boolean): Boolean {
        val theme = of(venueId)
        val layers = if (isNight) theme.nightLayers else theme.dayLayers
        val primary = layers.firstOrNull() ?: return false
        return context.resources.getIdentifier(primary, "drawable", context.packageName) != 0
    }
}

/**
 * Full-screen Option A real architectural photography backdrop aligned to Layout 2 (5-Band Grid).
 * - Band 1 (0..13%): Subtle top vignette for status bar & pills.
 * - Band 2 (13..~48%): Unobstructed crystal-clear architectural photo showcase (0% darkening).
 * - Band 3..5 (~48..100%): Smooth legibility ramp dynamically locked to the 156dp core button anchor.
 */
class AmbientBackdropView(context: Context) : View(context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private val requestSeq = AtomicInteger(0)

    private val bitmapCache = object : LruCache<String, Bitmap>(6) {}

    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val photoPaintPrev = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val photoPaintCurr = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val drawMatrix = Matrix()
    private val evaluator = ArgbEvaluator()

    private var activeVenueId: String = ""
    private var activeIsNight: Boolean = true
    private var activeLowerStrength: Float = 0.74f

    private var currentVenueTint = OptionATokens.venueAmbientTint("open")
    private var currentStateTint = OptionATokens.ACCENT_IDLE
    private var currentTopBg = VenueThemeRegistry.of("open").nightTopColor
    private var currentBottomBg = VenueThemeRegistry.of("open").nightBottomColor

    // Live Layout 2 anchor synced from V1HomeActivity's coreButton position
    private var coreButtonCenterY: Float = -1f
    private var coreButtonTopY: Float = -1f

    private var prevBitmap: Bitmap? = null
    private var currBitmap: Bitmap? = null
    private var crossfadeFraction: Float = 1f

    private var tintAnimator: ValueAnimator? = null
    private var photoAnimator: ValueAnimator? = null

    init {
        val cm = ColorMatrix().apply { setSaturation(0.95f) }
        val filter = ColorMatrixColorFilter(cm)
        photoPaintPrev.colorFilter = filter
        photoPaintCurr.colorFilter = filter
    }

    fun setCoreFocalAnchor(buttonCenterY: Float, buttonTopY: Float) {
        if (abs(coreButtonCenterY - buttonCenterY) < 1f && abs(coreButtonTopY - buttonTopY) < 1f) return
        coreButtonCenterY = buttonCenterY
        coreButtonTopY = buttonTopY
        invalidate()
    }

    fun transitionTo(
        venueId: String,
        state: ConnectionVisualState,
        isNight: Boolean,
        animate: Boolean = true
    ) {
        val theme = VenueThemeRegistry.of(venueId)
        val targetVenueTint = theme.accentColor
        val targetStateTint = OptionATokens.stateAccent(state)
        val targetTop = if (isNight) theme.nightTopColor else theme.dayTopColor
        val targetBottom = if (isNight) theme.nightBottomColor else theme.dayBottomColor
        activeLowerStrength = theme.lowerScrimStrength

        val needTintChange = targetVenueTint != currentVenueTint ||
            targetStateTint != currentStateTint ||
            targetTop != currentTopBg ||
            targetBottom != currentBottomBg

        if (needTintChange) {
            tintAnimator?.cancel()
            if (!animate) {
                currentVenueTint = targetVenueTint
                currentStateTint = targetStateTint
                currentTopBg = targetTop
                currentBottomBg = targetBottom
                invalidate()
            } else {
                val sVenue = currentVenueTint
                val sState = currentStateTint
                val sTop = currentTopBg
                val sBottom = currentBottomBg
                tintAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 350L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { anim ->
                        val f = anim.animatedValue as Float
                        currentVenueTint = evaluator.evaluate(f, sVenue, targetVenueTint) as Int
                        currentStateTint = evaluator.evaluate(f, sState, targetStateTint) as Int
                        currentTopBg = evaluator.evaluate(f, sTop, targetTop) as Int
                        currentBottomBg = evaluator.evaluate(f, sBottom, targetBottom) as Int
                        invalidate()
                    }
                    start()
                }
            }
        }

        val stageChanged = (venueId != activeVenueId) || (isNight != activeIsNight)
        if (!stageChanged) return
        activeVenueId = venueId
        activeIsNight = isNight

        val cacheKey = "${theme.id}:${if (isNight) "night" else "day"}"
        val cached = bitmapCache.get(cacheKey)
        if (cached != null && !cached.isRecycled) {
            applyNewBitmap(cached, animate)
            return
        }

        val token = requestSeq.incrementAndGet()
        val layers = if (isNight) theme.nightLayers else theme.dayLayers
        decodeExecutor.execute {
            val decoded = decodeThemeBitmap(layers)
            if (decoded != null) {
                bitmapCache.put(cacheKey, decoded)
            }
            mainHandler.post {
                if (token != requestSeq.get()) return@post
                applyNewBitmap(decoded, animate)
            }
        }
    }

    private fun applyNewBitmap(next: Bitmap?, animate: Boolean) {
        if (next === currBitmap) {
            invalidate()
            return
        }
        photoAnimator?.cancel()
        prevBitmap = currBitmap
        currBitmap = next

        if (!animate || (prevBitmap == null && currBitmap == null)) {
            crossfadeFraction = 1f
            prevBitmap = null
            invalidate()
            return
        }

        crossfadeFraction = 0f
        photoAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 350L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                crossfadeFraction = anim.animatedValue as Float
                if (crossfadeFraction >= 0.999f) {
                    prevBitmap = null
                }
                invalidate()
            }
            start()
        }
    }

    private fun decodeThemeBitmap(layerNames: List<String>): Bitmap? {
        if (layerNames.isEmpty()) return null
        val res = appContext.resources
        val pkg = appContext.packageName
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }

        val resIds = layerNames.mapNotNull { name ->
            res.getIdentifier(name, "drawable", pkg).takeIf { it != 0 }
        }
        if (resIds.isEmpty()) return null

        if (resIds.size == 1) {
            return runCatching { BitmapFactory.decodeResource(res, resIds[0], opts) }.getOrNull()
        }

        val base = runCatching { BitmapFactory.decodeResource(res, resIds[0], opts) }.getOrNull()
            ?: return null
        val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(base, 0f, 0f, p)
        base.recycle()

        for (i in 1 until resIds.size) {
            val layer = runCatching { BitmapFactory.decodeResource(res, resIds[i], opts) }.getOrNull()
                ?: continue
            val dstRect = RectF(0f, 0f, out.width.toFloat(), out.height.toFloat())
            canvas.drawBitmap(layer, null, dstRect, p)
            layer.recycle()
        }
        return out
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val anchorCenterY = if (coreButtonCenterY > 0f) coreButtonCenterY else h * 0.62f
        val anchorTopY = if (coreButtonTopY > 0f) coreButtonTopY else h * 0.52f

        // 1. Distinct architectural color ambiance base (fallback for unbundled venues)
        fallbackPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(currentTopBg, currentBottomBg, OptionATokens.BG_BASE),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, fallbackPaint)

        if (currBitmap == null && prevBitmap == null) {
            glowPaint.shader = RadialGradient(
                w * 0.5f, h * 0.28f, w * 0.90f,
                intArrayOf(
                    applyAlpha(currentVenueTint, 0x7A),
                    applyAlpha(currentVenueTint, 0x28),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, glowPaint)
        }

        // 2. Real Architectural Photo Layer (Center-Crop + 350ms Crossfade)
        val prev = prevBitmap
        val curr = currBitmap
        if (prev != null && !prev.isRecycled && crossfadeFraction < 1f) {
            photoPaintPrev.alpha = if (curr == null) {
                ((1f - crossfadeFraction) * 255f).toInt().coerceIn(0, 255)
            } else {
                255
            }
            drawCenterCrop(canvas, prev, w, h, photoPaintPrev)
        }
        if (curr != null && !curr.isRecycled) {
            photoPaintCurr.alpha = (crossfadeFraction * 255f).toInt().coerceIn(0, 255)
            drawCenterCrop(canvas, curr, w, h, photoPaintCurr)
        }

        // 3. Band 1 Top Vignette ONLY (0..18%): keeps status bar & venue pill crisp while leaving Band 2 clear
        scrimPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.20f,
            intArrayOf(
                applyAlpha(OptionATokens.BG_BASE, 0xA6),
                applyAlpha(OptionATokens.BG_BASE, 0x38),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h * 0.20f, scrimPaint)

        // 4. Band 3..5 Lower Thumb-Zone Legibility Ramp (starts cleanly just above coreButton top)
        val rampStart = ((anchorTopY - h * 0.08f) / h).coerceIn(0.32f, 0.56f)
        val rampMid = (anchorCenterY / h).coerceIn(rampStart + 0.08f, 0.78f)
        val rampText = ((anchorCenterY + h * 0.14f) / h).coerceIn(rampMid + 0.08f, 0.92f)

        val midAlpha = (activeLowerStrength * 165f).toInt().coerceIn(90, 160)
        val textAlpha = (activeLowerStrength * 255f).toInt().coerceIn(155, 215)

        scrimPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                applyAlpha(OptionATokens.BG_BASE, midAlpha),
                applyAlpha(OptionATokens.BG_BASE, textAlpha),
                applyAlpha(OptionATokens.BG_BASE, 0xEB)
            ),
            floatArrayOf(0f, rampStart, rampMid, rampText, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, scrimPaint)

        // 5. Soft State Accent Halo locked pixel-accurately behind the 156dp core button
        glowPaint.shader = RadialGradient(
            w * 0.5f, anchorCenterY, w * 0.52f,
            intArrayOf(applyAlpha(currentStateTint, 0x38), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, glowPaint)
    }

    private fun drawCenterCrop(canvas: Canvas, bmp: Bitmap, vw: Float, vh: Float, paint: Paint) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val scale = max(vw / bw, vh / bh)
        val dx = (vw - bw * scale) * 0.5f
        val dy = (vh - bh * scale) * 0.5f
        drawMatrix.reset()
        drawMatrix.postScale(scale, scale)
        drawMatrix.postTranslate(dx, dy)
        canvas.drawBitmap(bmp, drawMatrix, paint)
    }

    override fun onDetachedFromWindow() {
        tintAnimator?.cancel()
        photoAnimator?.cancel()
        tintAnimator = null
        photoAnimator = null
        super.onDetachedFromWindow()
    }

    fun release() {
        tintAnimator?.cancel()
        photoAnimator?.cancel()
        decodeExecutor.shutdownNow()
    }

    private fun applyAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
    }
}

/**
 * 156dp circular glass-core Wi-Fi Connect/Disconnect button placed in the Layout 2 thumb zone.
 * - 4 states: IDLE (#3B82F6), SCANNING (#60A5FA + pulse), SECURE_CONNECTED (#10B981), OPEN_WARNING (#F59E0B).
 * - Permissionless View.performHapticFeedback on tap.
 */
class CoreWifiButtonView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val evaluator = ArgbEvaluator()

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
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

        // 0. Soft dark grounding shadow behind glass sphere
        shadowPaint.shader = RadialGradient(
            cx, cy, radius + 10f * density,
            intArrayOf(0xA6060A10.toInt(), Color.TRANSPARENT),
            floatArrayOf(0.75f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius + 10f * density, shadowPaint)

        // 1. Scanning animated halo ring
        if (state == ConnectionVisualState.SCANNING) {
            val haloR = radius + (10f * density * pulseFraction)
            val alpha = ((1f - pulseFraction) * 185).toInt().coerceIn(0, 255)
            haloPaint.color = (currentAccent and 0x00FFFFFF) or (alpha shl 24)
            haloPaint.strokeWidth = 2.6f * density
            canvas.drawCircle(cx, cy, haloR, haloPaint)
        } else {
            haloPaint.color = (currentAccent and 0x00FFFFFF) or (0x42 shl 24)
            haloPaint.strokeWidth = 6f * density
            canvas.drawCircle(cx, cy, radius + 2f * density, haloPaint)
        }

        // 2. Frosted dark glass sphere fill
        glassFillPaint.shader = RadialGradient(
            cx, cy - radius * 0.35f, radius * 1.25f,
            intArrayOf(
                blendColor(0xFF1E293B.toInt(), currentAccent, 0.24f),
                0xDA111827.toInt(),
                0xEB0B1018.toInt()
            ),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, glassFillPaint)

        // 3. Outer accent border + inner glass highlight rim
        ringPaint.color = currentAccent
        ringPaint.strokeWidth = 2.5f * density
        canvas.drawCircle(cx, cy, radius, ringPaint)

        innerRimPaint.color = OptionATokens.BORDER_GLASS
        innerRimPaint.strokeWidth = 1f * density
        canvas.drawCircle(cx, cy, radius - 3f * density, innerRimPaint)

        // 4. Crisp vector Wi-Fi glyph
        val iconCy = cy + 6f * density
        wifiPaint.strokeWidth = 3.8f * density
        wifiPaint.color = OptionATokens.TEXT_PRIMARY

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
        return Color.argb(232, r, g, b)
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
