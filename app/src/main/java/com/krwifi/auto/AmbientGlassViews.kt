package com.krwifi.auto

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Adaptive Light/Dark Theme Palette (Option 3: System Light/Dark Auto-Sync).
 * - Light mode: Pure white 100% opaque deck/sheets on soft cool-gray utility accents.
 * - Dark mode: Deep charcoal 100% opaque deck/sheets with crisp WCAG AA contrast.
 */
data class ShellPalette(
    val isDark: Boolean,
    val bgCanvas: Int,
    val deckSurface: Int,
    val cardSurface: Int,
    val chipSurface: Int,
    val secondaryBtnBg: Int,
    val divider: Int,
    val scrimDim: Int,
    val handleBar: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val textMuted: Int,
    val accentBlue: Int,
    val accentScan: Int,
    val accentSecure: Int,
    val accentWarn: Int,
    val accentPaused: Int,
    val topPillFill: Int,
    val topPillText: Int,
    val topPillStroke: Int
)

object ShellTheme {
    fun resolve(context: Context): ShellPalette {
        val nightMask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val isDark = nightMask == Configuration.UI_MODE_NIGHT_YES
        return if (isDark) DARK else LIGHT
    }

    val LIGHT = ShellPalette(
        isDark = false,
        bgCanvas = 0xFFF2F4F8.toInt(),
        deckSurface = 0xFFFFFFFF.toInt(),
        cardSurface = 0xFFF4F6FA.toInt(),
        chipSurface = 0xFFECEFF4.toInt(),
        secondaryBtnBg = 0xFFEFF2F7.toInt(),
        divider = 0x160F172A,
        scrimDim = 0x99000000.toInt(),
        handleBar = 0x4D64748B,
        textPrimary = 0xFF111827.toInt(),
        textSecondary = 0xFF4B5563.toInt(),
        textMuted = 0xFF6B7280.toInt(),
        accentBlue = 0xFF2563EB.toInt(),
        accentScan = 0xFF3B82F6.toInt(),
        accentSecure = 0xFF059669.toInt(),
        accentWarn = 0xFFD97706.toInt(),
        accentPaused = 0xFF64748B.toInt(),
        topPillFill = 0xEBFFFFFF.toInt(),
        topPillText = 0xFF111827.toInt(),
        topPillStroke = 0x1F0F172A
    )

    val DARK = ShellPalette(
        isDark = true,
        bgCanvas = 0xFF0D0F14.toInt(),
        deckSurface = 0xFF161A22.toInt(),
        cardSurface = 0xFF1E2430.toInt(),
        chipSurface = 0xFF252C3A.toInt(),
        secondaryBtnBg = 0xFF252C3A.toInt(),
        divider = 0x1AFFFFFF,
        scrimDim = 0xB8000000.toInt(),
        handleBar = 0x55CBD5E1,
        textPrimary = 0xFFF8FAFC.toInt(),
        textSecondary = 0xFFCBD5E1.toInt(),
        textMuted = 0xFF94A3B8.toInt(),
        accentBlue = 0xFF3B82F6.toInt(),
        accentScan = 0xFF60A5FA.toInt(),
        accentSecure = 0xFF10B981.toInt(),
        accentWarn = 0xFFF59E0B.toInt(),
        accentPaused = 0xFF64748B.toInt(),
        topPillFill = 0xCC141923.toInt(),
        topPillText = 0xFFF8FAFC.toInt(),
        topPillStroke = 0x26FFFFFF
    )

    fun stateAccent(palette: ShellPalette, state: ConnectionVisualState, masterPaused: Boolean): Int = when (state) {
        ConnectionVisualState.IDLE -> if (masterPaused) palette.accentPaused else palette.accentBlue
        ConnectionVisualState.SCANNING -> palette.accentScan
        ConnectionVisualState.SECURE_CONNECTED -> palette.accentSecure
        ConnectionVisualState.OPEN_WARNING -> palette.accentWarn
    }

    fun roundedSurface(
        density: Float,
        fillColor: Int,
        radiusDp: Float = 20f,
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
        fillColor: Int,
        topRadiusDp: Float = 28f
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        val r = topRadiusDp * density
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }

    fun pillDrawable(
        density: Float,
        fillColor: Int,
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

    /** Clean, single Korean venue label (decoupled slot ready for future DB categories). */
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

    /** Attaches tactile 0.96x press spring animation + haptic feedback to any clickable view. */
    fun attachTactileSpring(view: View, pressedScale: Float = 0.96f) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(pressedScale).scaleY(pressedScale).setDuration(95L).start()
                }
                MotionEvent.ACTION_UP -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(160L)
                        .setInterpolator(DecelerateInterpolator()).start()
                    v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                }
            }
            false
        }
    }
}

/**
 * Pluggable Diorama Stage Slot Registry.
 * - Decoupled from final category list: automatically resolves `diorama_<id>_*` first (future 3D dioramas),
 *   then existing `stage_<id>_*` WebPs in drawable-nodpi/, and falls back smoothly to rich atmospheric color gradients.
 */
data class StageSlotVisual(
    val id: String,
    val motionType: String, // "transit" | "steam" | "ripple"
    val dayTop: Int,
    val dayBottom: Int,
    val nightTop: Int,
    val nightBottom: Int,
    val accentColor: Int
)

object DioramaStageRegistry {
    private val slots: Map<String, StageSlotVisual> = listOf(
        StageSlotVisual("open", "ripple", 0xFF38BDF8.toInt(), 0xFF0F2942.toInt(), 0xFF152947.toInt(), 0xFF091220.toInt(), 0xFF38BDF8.toInt()),
        StageSlotVisual("subway", "transit", 0xFF0D9488.toInt(), 0xFF134E4A.toInt(), 0xFF0F383A.toInt(), 0xFF07191D.toInt(), 0xFF14B8A6.toInt()),
        StageSlotVisual("rail", "transit", 0xFF2563EB.toInt(), 0xFF1E3A8A.toInt(), 0xFF142A5C.toInt(), 0xFF0A142B.toInt(), 0xFF3B82F6.toInt()),
        StageSlotVisual("groundrail", "transit", 0xFF0891B2.toInt(), 0xFF164E63.toInt(), 0xFF103747.toInt(), 0xFF091822.toInt(), 0xFF2DD4BF.toInt()),
        StageSlotVisual("bus", "transit", 0xFF3B82F6.toInt(), 0xFF1E3A8A.toInt(), 0xFF16274F.toInt(), 0xFF0A1324.toInt(), 0xFF60A5FA.toInt()),
        StageSlotVisual("airport", "transit", 0xFF0284C7.toInt(), 0xFF0C4A6E.toInt(), 0xFF123052.toInt(), 0xFF091729.toInt(), 0xFF38BDF8.toInt()),
        StageSlotVisual("cafe", "steam", 0xFFD97706.toInt(), 0xFF78350F.toInt(), 0xFF422313.toInt(), 0xFF1A100B.toInt(), 0xFFF59E0B.toInt()),
        StageSlotVisual("public", "ripple", 0xFF059669.toInt(), 0xFF065F46.toInt(), 0xFF0F3530.toInt(), 0xFF081716.toInt(), 0xFF10B981.toInt()),
        StageSlotVisual("mall", "ripple", 0xFF7C3AED.toInt(), 0xFF4C1D95.toInt(), 0xFF312052.toInt(), 0xFF151026.toInt(), 0xFFA78BFA.toInt()),
        StageSlotVisual("store", "ripple", 0xFF10B981.toInt(), 0xFF065F46.toInt(), 0xFF1C2E2B.toInt(), 0xFF0D1716.toInt(), 0xFF34D399.toInt()),
        StageSlotVisual("campus", "ripple", 0xFF4F46E5.toInt(), 0xFF312E81.toInt(), 0xFF1E2D4A.toInt(), 0xFF0D1526.toInt(), 0xFF818CF8.toInt())
    ).associateBy { it.id }

    fun of(venueId: String): StageSlotVisual = slots[venueId.lowercase()] ?: slots.getValue("open")

    /**
     * Resolves drawable layers dynamically so future 3D diorama WebPs (`diorama_<id>_day/night`)
     * drop in with zero Kotlin code changes, falling back to existing `stage_<id>_*` assets.
     */
    fun candidateLayerGroups(venueId: String, isDark: Boolean): List<List<String>> {
        val id = venueId.lowercase()
        val suffix = if (isDark) "night" else "day"
        val altSuffix = if (isDark) "day" else "night"
        val groups = ArrayList<List<String>>()

        // Priority 1: Future dedicated 3D Diorama WebP slot (single file)
        groups.add(listOf("diorama_${id}_$suffix"))
        groups.add(listOf("diorama_${id}"))
        groups.add(listOf("diorama_${id}_$altSuffix"))

        // Priority 2: Existing real WebP stage assets in drawable-nodpi/
        if (id == "subway") {
            groups.add(listOf("stage_subway_tunnel_$suffix", "stage_subway_psd_$suffix", "stage_subway_fg_$suffix"))
            groups.add(listOf("stage_subway_tunnel_$altSuffix", "stage_subway_psd_$altSuffix", "stage_subway_fg_$altSuffix"))
        } else {
            groups.add(listOf("stage_${id}_$suffix"))
            groups.add(listOf("stage_${id}_$altSuffix"))
        }
        return groups
    }
}

/**
 * Upper 55% Full-Bleed Diorama Stage View with Always-Alive Lightweight 120Hz Motion:
 * - Continuous subtle breathing zoom (1.00x <-> 1.045x) so the diorama feels alive even when IDLE/CONNECTED.
 * - Venue-matched minimalist luminous overlay (transit light trails / cafe steam curves / Wi-Fi ripples).
 * - Smooth 350ms crossfade between venues & automatic lifecycle pause when app goes to background.
 */
class ShellDioramaStageView(context: Context) : View(context) {
    private val appContext = context.applicationContext
    private val density = resources.displayMetrics.density
    private val mainHandler = Handler(Looper.getMainLooper())
    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private val requestSeq = AtomicInteger(0)
    private val bitmapCache = object : LruCache<String, Bitmap>(6) {}

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val photoPaintPrev = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val photoPaintCurr = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val fxPath = Path()
    private val drawMatrix = Matrix()
    private val evaluator = ArgbEvaluator()

    private var activeVenueId: String = ""
    private var activeDark: Boolean = false
    private var activeState: ConnectionVisualState = ConnectionVisualState.IDLE
    private var activeMasterPaused: Boolean = false
    private var activeMotionType: String = "ripple"

    private var currTopColor: Int = DioramaStageRegistry.of("open").dayTop
    private var currBottomColor: Int = DioramaStageRegistry.of("open").dayBottom
    private var currAccent: Int = DioramaStageRegistry.of("open").accentColor

    private var prevBitmap: Bitmap? = null
    private var currBitmap: Bitmap? = null
    private var crossfadeFraction: Float = 1f

    // Always-alive ambient clock (0f..1f looping smoothly)
    private var ambientPhase: Float = 0f
    private var ambientAnimator: ValueAnimator? = null
    private var crossfadeAnimator: ValueAnimator? = null
    private var colorAnimator: ValueAnimator? = null
    private var animationsEnabled: Boolean = true

    fun setAnimationsActive(active: Boolean) {
        animationsEnabled = active
        if (active) {
            ensureAmbientRunning()
        } else {
            ambientAnimator?.cancel()
            ambientAnimator = null
        }
    }

    fun updateStage(
        venueId: String,
        state: ConnectionVisualState,
        isDark: Boolean,
        masterPaused: Boolean,
        animate: Boolean = true
    ) {
        val slot = DioramaStageRegistry.of(venueId)
        activeState = state
        activeMasterPaused = masterPaused
        activeMotionType = slot.motionType

        val targetTop = if (isDark) slot.nightTop else slot.dayTop
        val targetBottom = if (isDark) slot.nightBottom else slot.dayBottom
        val targetAccent = when (state) {
            ConnectionVisualState.SECURE_CONNECTED -> 0xFF10B981.toInt()
            ConnectionVisualState.OPEN_WARNING -> 0xFFF59E0B.toInt()
            ConnectionVisualState.SCANNING -> 0xFF60A5FA.toInt()
            ConnectionVisualState.IDLE -> if (masterPaused) 0xFF64748B.toInt() else slot.accentColor
        }

        if (targetTop != currTopColor || targetBottom != currBottomColor || targetAccent != currAccent) {
            colorAnimator?.cancel()
            if (!animate) {
                currTopColor = targetTop
                currBottomColor = targetBottom
                currAccent = targetAccent
                invalidate()
            } else {
                val sTop = currTopColor
                val sBot = currBottomColor
                val sAcc = currAccent
                colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 320L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { a ->
                        val f = a.animatedValue as Float
                        currTopColor = evaluator.evaluate(f, sTop, targetTop) as Int
                        currBottomColor = evaluator.evaluate(f, sBot, targetBottom) as Int
                        currAccent = evaluator.evaluate(f, sAcc, targetAccent) as Int
                        invalidate()
                    }
                    start()
                }
            }
        }

        ensureAmbientRunning()

        val stageChanged = (venueId != activeVenueId) || (isDark != activeDark)
        if (!stageChanged) return
        activeVenueId = venueId
        activeDark = isDark

        val cacheKey = "${venueId.lowercase()}:${if (isDark) "dark" else "light"}"
        val cached = bitmapCache.get(cacheKey)
        if (cached != null && !cached.isRecycled) {
            applyNewBitmap(cached, animate)
            return
        }

        val token = requestSeq.incrementAndGet()
        val candidateGroups = DioramaStageRegistry.candidateLayerGroups(venueId, isDark)
        decodeExecutor.execute {
            val decoded = decodeFirstAvailableGroup(candidateGroups)
            if (decoded != null) {
                bitmapCache.put(cacheKey, decoded)
            }
            mainHandler.post {
                if (token != requestSeq.get()) return@post
                applyNewBitmap(decoded, animate)
            }
        }
    }

    private fun ensureAmbientRunning() {
        if (!animationsEnabled) return
        if (ambientAnimator?.isRunning == true) return
        ambientAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 9000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                ambientPhase = a.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun applyNewBitmap(next: Bitmap?, animate: Boolean) {
        if (next === currBitmap) {
            invalidate()
            return
        }
        crossfadeAnimator?.cancel()
        prevBitmap = currBitmap
        currBitmap = next

        if (!animate || (prevBitmap == null && currBitmap == null)) {
            crossfadeFraction = 1f
            prevBitmap = null
            invalidate()
            return
        }
        crossfadeFraction = 0f
        crossfadeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 350L
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                crossfadeFraction = a.animatedValue as Float
                if (crossfadeFraction >= 0.999f) {
                    prevBitmap = null
                }
                invalidate()
            }
            start()
        }
    }

    private fun decodeFirstAvailableGroup(groups: List<List<String>>): Bitmap? {
        val res = appContext.resources
        val pkg = appContext.packageName
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        for (layerNames in groups) {
            val resIds = layerNames.mapNotNull { name ->
                res.getIdentifier(name, "drawable", pkg).takeIf { it != 0 }
            }
            if (resIds.size != layerNames.size || resIds.isEmpty()) continue
            if (resIds.size == 1) {
                return runCatching { BitmapFactory.decodeResource(res, resIds[0], opts) }.getOrNull()
            }
            val base = runCatching { BitmapFactory.decodeResource(res, resIds[0], opts) }.getOrNull() ?: continue
            val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(base, 0f, 0f, p)
            base.recycle()
            for (i in 1 until resIds.size) {
                val layer = runCatching { BitmapFactory.decodeResource(res, resIds[i], opts) }.getOrNull() ?: continue
                canvas.drawBitmap(layer, null, RectF(0f, 0f, out.width.toFloat(), out.height.toFloat()), p)
                layer.recycle()
            }
            return out
        }
        return null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Atmospheric gradient base (also serves as clean fallback when a category has no image yet)
        val wave = sin(ambientPhase * 2.0 * PI).toFloat()
        bgPaint.shader = LinearGradient(
            0f, 0f, w * 0.25f, h,
            intArrayOf(currTopColor, currBottomColor),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Subtle drifting ambient orb behind fallback / empty diorama slots
        if (currBitmap == null && prevBitmap == null) {
            fxFillPaint.shader = RadialGradient(
                w * (0.5f + 0.08f * wave),
                h * (0.42f + 0.04f * cos(ambientPhase * 2.0 * PI).toFloat()),
                w * 0.65f,
                intArrayOf(ShellTheme.tintedFill(currAccent, 0x55), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, fxFillPaint)
            fxFillPaint.shader = null
        }

        // 2. Full-bleed Diorama Bitmap with subtle living breathing zoom (1.00x <-> 1.045x)
        val breathScale = if (activeMasterPaused && activeState == ConnectionVisualState.IDLE) {
            1.005f
        } else {
            1.022f + 0.022f * wave
        }
        val prev = prevBitmap
        val curr = currBitmap
        if (prev != null && !prev.isRecycled && crossfadeFraction < 1f) {
            photoPaintPrev.alpha = if (curr == null) ((1f - crossfadeFraction) * 255f).toInt().coerceIn(0, 255) else 255
            drawBreathingCenterCrop(canvas, prev, w, h, breathScale, photoPaintPrev)
        }
        if (curr != null && !curr.isRecycled) {
            photoPaintCurr.alpha = (crossfadeFraction * 255f).toInt().coerceIn(0, 255)
            drawBreathingCenterCrop(canvas, curr, w, h, breathScale, photoPaintCurr)
        }

        // 3. Minimalist Top Vignette ONLY (0..22%) for crisp status bar & venue pill legibility
        vignettePaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.24f,
            intArrayOf(0x8A080C14.toInt(), 0x28080C14, Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h * 0.24f, vignettePaint)

        // 4. Lightweight Venue-Responsive Ambient Motion Overlay (120Hz, zero clutter)
        if (!(activeMasterPaused && activeState == ConnectionVisualState.IDLE)) {
            drawAmbientOverlay(canvas, w, h)
        }
    }

    private fun drawAmbientOverlay(canvas: Canvas, w: Float, h: Float) {
        val isBoost = activeState == ConnectionVisualState.SCANNING ||
            activeState == ConnectionVisualState.SECURE_CONNECTED

        when (activeMotionType) {
            "transit" -> {
                // Sleek gliding light streaks (subway/KTX wind-light motion)
                val speed = if (isBoost) 2f else 1f
                for (i in 0..2) {
                    val p = ((ambientPhase * speed + i * 0.33f) % 1f)
                    val y = h * (0.30f + i * 0.14f)
                    val tailLen = w * (0.24f + i * 0.06f)
                    val headX = -tailLen + (w + tailLen * 2f) * p
                    val alpha = (sin(p * PI).toFloat() * (if (isBoost) 95f else 62f)).toInt().coerceIn(0, 120)
                    fxPaint.strokeWidth = (1.6f + i * 0.4f) * density
                    fxPaint.shader = LinearGradient(
                        headX - tailLen, y, headX, y,
                        intArrayOf(Color.TRANSPARENT, ShellTheme.tintedFill(0xFFFFFFFF.toInt(), alpha)),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawLine(headX - tailLen, y, headX, y, fxPaint)
                }
                fxPaint.shader = null
            }
            "steam" -> {
                // Delicate translucent rising steam ribbons for cafe scenes
                for (i in 0..1) {
                    val p = (ambientPhase + i * 0.5f) % 1f
                    val baseX = w * (0.44f + i * 0.14f)
                    val startY = h * (0.72f - p * 0.34f)
                    val alpha = (sin(p * PI).toFloat() * 78f).toInt().coerceIn(0, 95)
                    fxPath.reset()
                    fxPath.moveTo(baseX, startY)
                    val sway = sin((p * 2.0 + i) * PI).toFloat() * 14f * density
                    fxPath.cubicTo(
                        baseX + sway, startY - 28f * density,
                        baseX - sway, startY - 62f * density,
                        baseX + sway * 0.5f, startY - 92f * density
                    )
                    fxPaint.shader = null
                    fxPaint.color = ShellTheme.tintedFill(0xFFFFFBEB.toInt(), alpha)
                    fxPaint.strokeWidth = 2.4f * density
                    canvas.drawPath(fxPath, fxPaint)
                }
            }
            else -> {
                // Gentle breathing signal ripples centered smoothly in the diorama air space
                val cx = w * 0.5f
                val cy = h * 0.48f
                val maxR = min(w, h) * 0.30f
                val rings = if (activeState == ConnectionVisualState.SCANNING) 3 else 2
                for (i in 0 until rings) {
                    val p = (ambientPhase * (if (isBoost) 2f else 1f) + i.toFloat() / rings) % 1f
                    val r = maxR * (0.28f + 0.72f * p)
                    val alpha = ((1f - p) * (if (isBoost) 105f else 68f)).toInt().coerceIn(0, 120)
                    fxPaint.shader = null
                    fxPaint.color = ShellTheme.tintedFill(0xFFFFFFFF.toInt(), alpha)
                    fxPaint.strokeWidth = 1.8f * density
                    canvas.drawCircle(cx, cy, r, fxPaint)
                }
            }
        }
    }

    private fun drawBreathingCenterCrop(
        canvas: Canvas,
        bmp: Bitmap,
        vw: Float,
        vh: Float,
        extraZoom: Float,
        paint: Paint
    ) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val scale = max(vw / bw, vh / bh) * extraZoom
        val dx = (vw - bw * scale) * 0.5f
        val dy = (vh - bh * scale) * 0.44f
        drawMatrix.reset()
        drawMatrix.postScale(scale, scale)
        drawMatrix.postTranslate(dx, dy)
        canvas.drawBitmap(bmp, drawMatrix, paint)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureAmbientRunning()
    }

    override fun onDetachedFromWindow() {
        ambientAnimator?.cancel()
        crossfadeAnimator?.cancel()
        colorAnimator?.cancel()
        ambientAnimator = null
        crossfadeAnimator = null
        colorAnimator = null
        super.onDetachedFromWindow()
    }

    fun release() {
        ambientAnimator?.cancel()
        crossfadeAnimator?.cancel()
        colorAnimator?.cancel()
        decodeExecutor.shutdownNow()
    }
}

/**
 * Minimal single-stroke 24dp vector venue symbols (Material Symbols style, zero library dependency).
 */
class VenueSymbolIconView(context: Context) : View(context) {
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF111827.toInt()
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF111827.toInt()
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
        strokePaint.strokeWidth = 2f * s

        when (venueId) {
            "rail", "subway", "groundrail" -> {
                rect.set(5f * s, 3.5f * s, 19f * s, 17f * s)
                canvas.drawRoundRect(rect, 3f * s, 3f * s, strokePaint)
                canvas.drawLine(5f * s, 11f * s, 19f * s, 11f * s, strokePaint)
                canvas.drawCircle(8.5f * s, 14f * s, 1.1f * s, fillPaint)
                canvas.drawCircle(15.5f * s, 14f * s, 1.1f * s, fillPaint)
                canvas.drawLine(8f * s, 17f * s, 6f * s, 20.5f * s, strokePaint)
                canvas.drawLine(16f * s, 17f * s, 18f * s, 20.5f * s, strokePaint)
            }
            "bus" -> {
                rect.set(4.5f * s, 4f * s, 19.5f * s, 17.5f * s)
                canvas.drawRoundRect(rect, 2.5f * s, 2.5f * s, strokePaint)
                canvas.drawLine(4.5f * s, 11.5f * s, 19.5f * s, 11.5f * s, strokePaint)
                canvas.drawCircle(8f * s, 14.5f * s, 1.1f * s, fillPaint)
                canvas.drawCircle(16f * s, 14.5f * s, 1.1f * s, fillPaint)
                canvas.drawLine(7f * s, 17.5f * s, 7f * s, 20f * s, strokePaint)
                canvas.drawLine(17f * s, 17.5f * s, 17f * s, 20f * s, strokePaint)
            }
            "airport" -> {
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
                rect.set(4f * s, 6f * s, 16f * s, 15.5f * s)
                canvas.drawRoundRect(rect, 2f * s, 3f * s, strokePaint)
                rect.set(16f * s, 7.5f * s, 20f * s, 12.5f * s)
                canvas.drawArc(rect, -90f, 180f, false, strokePaint)
                canvas.drawLine(4f * s, 19f * s, 18f * s, 19f * s, strokePaint)
            }
            "mall" -> {
                rect.set(5f * s, 8f * s, 19f * s, 20f * s)
                canvas.drawRoundRect(rect, 2f * s, 2f * s, strokePaint)
                rect.set(8.5f * s, 4f * s, 15.5f * s, 11f * s)
                canvas.drawArc(rect, 180f, 180f, false, strokePaint)
            }
            "store" -> {
                canvas.drawLine(4f * s, 7f * s, 20f * s, 7f * s, strokePaint)
                rect.set(5f * s, 7f * s, 19f * s, 19.5f * s)
                canvas.drawRoundRect(rect, 1.5f * s, 1.5f * s, strokePaint)
                canvas.drawLine(10f * s, 19.5f * s, 10f * s, 13.5f * s, strokePaint)
                canvas.drawLine(14f * s, 19.5f * s, 14f * s, 13.5f * s, strokePaint)
                canvas.drawLine(10f * s, 13.5f * s, 14f * s, 13.5f * s, strokePaint)
            }
            "campus" -> {
                rect.set(4.5f * s, 4.5f * s, 19.5f * s, 19.5f * s)
                canvas.drawRoundRect(rect, 3f * s, 3f * s, strokePaint)
                canvas.drawLine(12f * s, 8f * s, 12f * s, 16f * s, strokePaint)
                canvas.drawLine(8f * s, 12f * s, 16f * s, 12f * s, strokePaint)
            }
            "public" -> {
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

/** Crisp programmatic Settings gear icon supporting adaptive Light/Dark tint. */
class SettingsGearIconView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF111827.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }

    fun setIconTint(color: Int) {
        paint.color = color
        invalidate()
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
