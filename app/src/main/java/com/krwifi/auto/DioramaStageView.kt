package com.krwifi.auto

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import java.io.File
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Multi-stage architectural diorama renderer (Phase 3A).
 * - Strictly isolates subway-only overlays (PSD, 2-car train, route LED, trackside signboard, lintel)
 * - Bespoke live animations for:
 *   - subway: 3D sliding PSD + 2-car departure + 5-zone line color sync
 *   - open:   Han River Lounge brushed-silver hub LED ring + radar sweep + tap pulse
 *   - rail:   KTX/SRT 300km/h window speed streaks + overhead dark-glass LED dot-matrix marquee
 *   - cafe:   Rising coffee steam wisps + warm brass pendant breathing + wall placard status
 *   - public: Civic atrium digital kiosk live Wi-Fi radar dashboard
 * - ARGB_8888 decoding (zero banding) + zero-permission performHapticFeedback
 */
class DioramaStageView(context: Context) : View(context) {

    enum class StagePhase {
        PARKED_OPEN,
        CLOSING_PSD,
        DEPARTING_TRAIN,
        EMPTY_TUNNEL,
        OPENING_PSD
    }

    private object BitmapPool {
        private val cache = LruCache<String, Bitmap>(18)
        private val tintedSpriteCache = LruCache<Int, Bitmap>(6)

        fun load(context: Context, name: String): Bitmap? {
            if (name.isBlank()) return null
            cache.get(name)?.let { if (!it.isRecycled) return it }
            val resId = context.resources.getIdentifier(name, "drawable", context.packageName)
            if (resId == 0) return null
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return runCatching { BitmapFactory.decodeResource(context.resources, resId, opts) }
                .getOrNull()
                ?.also { cache.put(name, it) }
        }

        fun getTintedSprite(base: Bitmap, lineColor: Int, topRatio: Float, bottomRatio: Float): Bitmap {
            tintedSpriteCache.get(lineColor)?.let { if (!it.isRecycled) return it }
            val w = base.width
            val h = base.height
            val copy = base.copy(Bitmap.Config.ARGB_8888, true)
            val y0 = (h * topRatio).toInt().coerceIn(0, h - 1)
            val y1 = (h * bottomRatio).toInt().coerceIn(y0 + 1, h)
            val rowCount = y1 - y0
            val pixels = IntArray(w * rowCount)
            copy.getPixels(pixels, 0, w, 0, y0, w, rowCount)

            val tr = Color.red(lineColor)
            val tg = Color.green(lineColor)
            val tb = Color.blue(lineColor)

            for (i in pixels.indices) {
                val c = pixels[i]
                val a = (c ushr 24) and 0xFF
                if (a < 180) continue
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val luma = (r + g + b) / 3
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                if (luma in 78..146 && (maxC - minC) <= 22) {
                    val shade = luma / 118f
                    val nr = (tr * shade).toInt().coerceIn(0, 255)
                    val ng = (tg * shade).toInt().coerceIn(0, 255)
                    val nb = (tb * shade).toInt().coerceIn(0, 255)
                    pixels[i] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
            }
            copy.setPixels(pixels, 0, w, 0, y0, w, rowCount)
            tintedSpriteCache.put(lineColor, copy)
            return copy
        }
    }

    private var manifest: StageManifest = StageLayoutSpecs.SUBWAY_MANIFEST
    private var atmosphere: Atmosphere = HomeAtmosphereResolver.resolve(context)
    private var visualState: ConnectionVisualState = ConnectionVisualState.IDLE
    private var lineSpec: SubwayLineSpec = SubwayLinePalette.byId(SkinMatchResolver.selectedSubwayLineId)
    private var trademarkSafeMode: Boolean = SkinMatchResolver.trademarkSafeMode

    var compactPreviewMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                recomputeGeometry(width.toFloat(), height.toFloat())
                invalidate()
            }
        }

    private var phase: StagePhase = StagePhase.PARKED_OPEN
    private var psdOpenFraction: Float = 1f
    private var trainProgress: Float = 0f
    private var ambientPhase: Float = 0f
    private var interactionBurst: Float = 0f // 0f = idle, >0..1 = active ripple/boost on non-subway stages

    private var seqAnimator: ValueAnimator? = null
    private var ambientAnimator: ValueAnimator? = null
    private var burstAnimator: ValueAnimator? = null
    private var visibleNow: Boolean = true

    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val steamPath = Path()
    private val clipPath = Path()

    private val stageDst = RectF()
    private val openingDst = RectF()
    private val headerAccentDst = RectF()
    private val routeSlotDst = RectF()
    private val leftStripeDst = RectF()
    private val rightStripeDst = RectF()
    private val signboardDst = RectF()
    private val signboardBarDst = RectF()
    private val signboardPillDst = RectF()
    private val psdSrcLeft = Rect()
    private val psdSrcRight = Rect()
    private val psdDstLeft = RectF()
    private val psdDstRight = RectF()
    private val trainDst1 = RectF()
    private val trainDst2 = RectF()
    private val gangwayDst = RectF()
    private val tempRect = RectF()

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    private fun isNightMode(): Boolean = atmosphere.dark || atmosphere.stars
    private fun isSubway(): Boolean = manifest.skinId == "subway"

    fun setManifest(next: StageManifest) {
        if (manifest.skinId != next.skinId) {
            cancelSequence()
            manifest = next
            phase = StagePhase.PARKED_OPEN
            psdOpenFraction = 1f
            trainProgress = 0f
            interactionBurst = 0f
            recomputeGeometry(width.toFloat(), height.toFloat())
            invalidate()
        }
    }

    fun setAtmosphere(next: Atmosphere) {
        atmosphere = next
        invalidate()
    }

    fun setSubwayLine(next: SubwayLineSpec) {
        if (lineSpec.id != next.id) {
            lineSpec = next
            safeHaptic(HapticFeedbackConstants.CLOCK_TICK)
            invalidate()
        }
    }

    fun setTrademarkSafeMode(safe: Boolean) {
        if (trademarkSafeMode != safe) {
            trademarkSafeMode = safe
            invalidate()
        }
    }

    fun setConnectionState(next: ConnectionVisualState, animateTransition: Boolean = true) {
        val prev = visualState
        visualState = next
        if (!isSubway()) {
            if (prev != next && animateTransition) {
                triggerInteractiveBurst()
            }
            invalidate()
            return
        }
        if (next == ConnectionVisualState.OPEN_WARNING) {
            safeHaptic(HapticFeedbackConstants.REJECT)
            if (animateTransition && phase == StagePhase.PARKED_OPEN) {
                startCloseAndDepart(departTrain = false)
            } else if (!animateTransition) {
                cancelSequence()
                phase = StagePhase.EMPTY_TUNNEL
                psdOpenFraction = 0f
                trainProgress = 1f
            }
        } else if (next == ConnectionVisualState.SCANNING) {
            if (animateTransition) {
                startCloseAndDepart(departTrain = true)
            }
        } else if (next == ConnectionVisualState.SECURE_CONNECTED) {
            if (prev != next) safeHaptic(HapticFeedbackConstants.CONFIRM)
            if (animateTransition && phase != StagePhase.PARKED_OPEN) {
                startOpenDoors()
            } else {
                cancelSequence()
                phase = StagePhase.PARKED_OPEN
                psdOpenFraction = 1f
                trainProgress = 0f
            }
        } else {
            if (!animateTransition) {
                cancelSequence()
                phase = StagePhase.PARKED_OPEN
                psdOpenFraction = 1f
                trainProgress = 0f
            }
        }
        invalidate()
    }

    /** Triggers the hero interaction of whichever 3D stage is currently active. */
    fun triggerDepartureCycle() {
        if (isSubway()) {
            when (phase) {
                StagePhase.PARKED_OPEN -> startCloseAndDepart(departTrain = true)
                StagePhase.EMPTY_TUNNEL -> startOpenDoors()
                else -> Unit
            }
        } else {
            triggerInteractiveBurst()
        }
    }

    private fun triggerInteractiveBurst() {
        safeHaptic(HapticFeedbackConstants.CLOCK_TICK)
        burstAnimator?.cancel()
        burstAnimator?.removeAllUpdateListeners()
        burstAnimator = ValueAnimator.ofFloat(0.01f, 1f).apply {
            duration = 1400L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                interactionBurst = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    interactionBurst = 0f
                    invalidate()
                }
            })
            start()
        }
    }

    fun hasLocalBrandSignPack(): Boolean {
        if (trademarkSafeMode) return false
        val dir = File(context.filesDir, "brand_signs")
        return dir.exists() && (dir.listFiles()?.isNotEmpty() == true)
    }

    private fun startCloseAndDepart(departTrain: Boolean) {
        cancelSequence()
        phase = StagePhase.CLOSING_PSD
        val startOpen = psdOpenFraction
        safeHaptic(HapticFeedbackConstants.CLOCK_TICK)
        seqAnimator = ValueAnimator.ofFloat(startOpen, 0f).apply {
            duration = (420L * startOpen.coerceAtLeast(0.25f)).toLong()
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                psdOpenFraction = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (phase != StagePhase.CLOSING_PSD) return
                    psdOpenFraction = 0f
                    safeHaptic(HapticFeedbackConstants.CONFIRM)
                    if (departTrain) startTwoCarDeparture()
                    else {
                        phase = StagePhase.EMPTY_TUNNEL
                        trainProgress = 1f
                        invalidate()
                    }
                }
            })
            start()
        }
    }

    private fun startTwoCarDeparture() {
        cancelSequence()
        phase = StagePhase.DEPARTING_TRAIN
        trainProgress = 0f
        seqAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2350L
            interpolator = AccelerateInterpolator(2.15f)
            addUpdateListener {
                trainProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (phase != StagePhase.DEPARTING_TRAIN) return
                    trainProgress = 1f
                    phase = StagePhase.EMPTY_TUNNEL
                    invalidate()
                }
            })
            start()
        }
    }

    private fun startOpenDoors() {
        cancelSequence()
        phase = StagePhase.OPENING_PSD
        trainProgress = 0f
        val startOpen = psdOpenFraction
        safeHaptic(HapticFeedbackConstants.CLOCK_TICK)
        seqAnimator = ValueAnimator.ofFloat(startOpen, 1f).apply {
            duration = (420L * (1f - startOpen).coerceAtLeast(0.25f)).toLong()
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                psdOpenFraction = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (phase != StagePhase.OPENING_PSD) return
                    psdOpenFraction = 1f
                    phase = StagePhase.PARKED_OPEN
                    invalidate()
                }
            })
            start()
        }
    }

    private fun cancelSequence() {
        seqAnimator?.cancel()
        seqAnimator?.removeAllUpdateListeners()
        seqAnimator?.removeAllListeners()
        seqAnimator = null
    }

    private fun startAmbient() {
        if (!visibleNow || ambientAnimator != null || !isAttachedToWindow) return
        ambientAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                ambientPhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun pauseAnimations() {
        visibleNow = false
        ambientAnimator?.cancel()
        ambientAnimator?.removeAllUpdateListeners()
        ambientAnimator?.removeAllListeners()
        ambientAnimator = null
    }

    fun resumeAnimations() {
        visibleNow = true
        startAmbient()
    }

    fun stop() {
        cancelSequence()
        burstAnimator?.cancel()
        burstAnimator?.removeAllUpdateListeners()
        burstAnimator?.removeAllListeners()
        burstAnimator = null
        pauseAnimations()
    }

    private fun safeHaptic(constant: Int) {
        runCatching { performHapticFeedback(constant) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAmbient()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) resumeAnimations() else pauseAnimations()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeGeometry(w.toFloat(), h.toFloat())
    }

    private fun mapNormWithTransform(n: NormRect, scale: Float, dx: Float, dy: Float, sw: Float, sh: Float, out: RectF) {
        out.set(
            dx + n.left * sw * scale,
            dy + n.top * sh * scale,
            dx + n.right * sw * scale,
            dy + n.bottom * sh * scale
        )
    }

    private fun recomputeGeometry(vw: Float, vh: Float) {
        if (vw <= 0f || vh <= 0f) return
        val sw = manifest.sourceWidth
        val sh = manifest.sourceHeight
        val scale = max(vw / sw, vh / sh)
        val dx = (vw - sw * scale) * 0.5f
        val dy = if (compactPreviewMode) {
            (vh * 0.5f - sh * scale * manifest.previewFocusY).coerceIn(vh - sh * scale, 0f)
        } else {
            (vh - sh * scale) * 0.5f
        }
        stageDst.set(dx, dy, dx + sw * scale, dy + sh * scale)

        mapNormWithTransform(manifest.openingRect, scale, dx, dy, sw, sh, openingDst)
        mapNormWithTransform(manifest.headerAccentRect, scale, dx, dy, sw, sh, headerAccentDst)
        mapNormWithTransform(manifest.routeSlotRect, scale, dx, dy, sw, sh, routeSlotDst)
        mapNormWithTransform(manifest.leftStripeRect, scale, dx, dy, sw, sh, leftStripeDst)
        mapNormWithTransform(manifest.rightStripeRect, scale, dx, dy, sw, sh, rightStripeDst)
        mapNormWithTransform(manifest.signboardRect, scale, dx, dy, sw, sh, signboardDst)
        mapNormWithTransform(manifest.signboardBarRect, scale, dx, dy, sw, sh, signboardBarDst)
        mapNormWithTransform(manifest.signboardPillRect, scale, dx, dy, sw, sh, signboardPillDst)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        if (stageDst.isEmpty) recomputeGeometry(vw, vh)

        val night = isNightMode()
        val breath = 0.5f - 0.5f * cos(ambientPhase * 2.0 * Math.PI).toFloat()

        if (isSubway()) {
            drawSubwayStage(canvas, night, breath)
        } else {
            drawArchitecturalVenueStage(canvas, night, breath)
        }
    }

    // ==================== 1. SUBWAY STAGE (ISOLATED 100%) ====================
    private fun drawSubwayStage(canvas: Canvas, night: Boolean, breath: Float) {
        val openBmp = BitmapPool.load(context, if (night) manifest.nightOpenDrawable else manifest.dayOpenDrawable)
        val tunnelBmp = BitmapPool.load(context, if (night) manifest.nightTunnelDrawable else manifest.dayTunnelDrawable)
        val psdBmp = BitmapPool.load(context, if (night) manifest.nightPsdDrawable else manifest.dayPsdDrawable)
        val fgBmp = BitmapPool.load(context, if (night) manifest.nightForegroundDrawable else manifest.dayForegroundDrawable)
        val spriteBase = BitmapPool.load(context, manifest.trainSpriteDrawable)
        val lineColor = lineSpec.color

        val showOpenCabin = (phase == StagePhase.PARKED_OPEN || phase == StagePhase.CLOSING_PSD || phase == StagePhase.OPENING_PSD)
        if (showOpenCabin && openBmp != null) {
            canvas.drawBitmap(openBmp, null, stageDst, bitmapPaint)
            drawSideStripes(canvas, lineColor, night)
            drawCabinRouteLed(canvas, lineColor, breath)
        } else if (tunnelBmp != null) {
            canvas.drawBitmap(tunnelBmp, null, stageDst, bitmapPaint)
            drawTracksideSignboard(canvas, lineColor, night)
        }

        if (phase == StagePhase.DEPARTING_TRAIN && spriteBase != null) {
            val tintedTrain = BitmapPool.getTintedSprite(
                spriteBase,
                lineColor,
                manifest.spriteBandTopRatio,
                manifest.spriteBandBottomRatio
            )
            drawTwoCarDeparture(canvas, tintedTrain, night)
        }

        if (psdBmp != null && psdOpenFraction < 0.999f) {
            drawSlidingPsdDoors(canvas, psdBmp, lineColor, night)
        }

        if (!showOpenCabin && fgBmp != null) {
            canvas.drawBitmap(fgBmp, null, stageDst, bitmapPaint)
        }

        drawHeaderLintelAccent(canvas, lineColor, night)
        if (!compactPreviewMode) {
            drawSubwayStatusCue(canvas, lineColor, breath)
        }
    }

    // ==================== 2. PHASE 3A ARCHITECTURAL STAGES (OPEN / RAIL / CAFE / PUBLIC) ====================
    private fun drawArchitecturalVenueStage(canvas: Canvas, night: Boolean, breath: Float) {
        val backdrop = BitmapPool.load(context, if (night) manifest.nightOpenDrawable else manifest.dayOpenDrawable)
        if (backdrop != null) {
            canvas.drawBitmap(backdrop, null, stageDst, bitmapPaint)
        }

        val statusColor = when (visualState) {
            ConnectionVisualState.OPEN_WARNING -> 0xFFF59E0B.toInt()
            ConnectionVisualState.SECURE_CONNECTED -> 0xFF10B981.toInt()
            ConnectionVisualState.SCANNING -> 0xFF3182F6.toInt()
            ConnectionVisualState.IDLE -> if (night) 0xFF60A5FA.toInt() else 0xFF3182F6.toInt()
        }

        when (manifest.skinId) {
            "open" -> drawOpenLoungeEffects(canvas, statusColor, breath, night)
            "rail" -> drawRailKtxEffects(canvas, statusColor, breath, night)
            "cafe" -> drawCafeBarEffects(canvas, statusColor, breath, night)
            "public" -> drawPublicAtriumEffects(canvas, statusColor, breath, night)
        }
    }

    private fun drawOpenLoungeEffects(canvas: Canvas, statusColor: Int, breath: Float, night: Boolean) {
        val h = openingDst
        if (h.width() <= 4f) return

        // Sleek elliptical LED under-glow hugging the brushed-silver circular hub base
        tempRect.set(
            h.left - h.width() * 0.03f,
            h.top + h.height() * 0.24f,
            h.right + h.width() * 0.03f,
            h.bottom + h.height() * 0.08f
        )

        // Soft diffused under-glow
        strokePaint.color = statusColor
        strokePaint.strokeWidth = max(4.5f * density, h.height() * 0.14f)
        strokePaint.alpha = (if (night) 85 else 65) + (45 * breath).toInt()
        canvas.drawOval(tempRect, strokePaint)

        // Crisp inner LED rim
        strokePaint.color = statusColor
        strokePaint.strokeWidth = max(2.2f * density, h.height() * 0.055f)
        strokePaint.alpha = (180 + 70 * breath).toInt()
        canvas.drawOval(tempRect, strokePaint)

        // Scanning rotating highlight arc or interactive tap pulse
        if (visualState == ConnectionVisualState.SCANNING || interactionBurst > 0f) {
            val activeP = if (interactionBurst > 0f) interactionBurst else ambientPhase
            val expand = activeP * h.width() * 0.55f
            tempRect.set(
                h.left - expand,
                h.top + h.height() * 0.15f - expand * 0.34f,
                h.right + expand,
                h.bottom + expand * 0.34f
            )
            strokePaint.color = statusColor
            strokePaint.strokeWidth = 2.4f * density
            strokePaint.alpha = ((1f - activeP) * 210f).toInt().coerceIn(0, 210)
            canvas.drawOval(tempRect, strokePaint)
        }

        // Subtle status dot on front center bezel of hub
        fillPaint.color = statusColor
        fillPaint.alpha = (195 + 60 * breath).toInt()
        canvas.drawCircle(h.centerX(), h.bottom - h.height() * 0.14f, max(2.6f * density, h.height() * 0.055f), fillPaint)
    }

    private fun drawRailKtxEffects(canvas: Canvas, statusColor: Int, breath: Float, night: Boolean) {
        // 1. Clipped high-speed horizontal motion light streaks inside the panoramic train window
        val w = openingDst
        if (w.width() > 8f) {
            canvas.save()
            clipPath.reset()
            val corner = min(w.width(), w.height()) * 0.085f
            clipPath.addRoundRect(w, corner, corner, Path.Direction.CW)
            canvas.clipPath(clipPath)

            val speedMult = when {
                interactionBurst > 0f -> 3.0f
                visualState == ConnectionVisualState.SCANNING -> 2.4f
                else -> 1.35f
            }
            strokePaint.strokeCap = Paint.Cap.ROUND
            for (i in 0..6) {
                val p = (ambientPhase * speedMult + i * 0.143f) % 1f
                val y = w.top + w.height() * (0.14f + i * 0.12f)
                val segLen = w.width() * (0.16f + (i % 3) * 0.08f)
                val xEnd = w.right + segLen * 0.3f - p * (w.width() + segLen * 1.4f)
                val xStart = xEnd + segLen
                strokePaint.color = if (night) {
                    if (i % 2 == 0) 0xFFFDE68A.toInt() else 0xFF93C5FD.toInt()
                } else {
                    0xFFFFFFFF.toInt()
                }
                strokePaint.strokeWidth = (1.3f + (i % 2) * 0.9f) * density
                strokePaint.alpha = ((sin(p * Math.PI).toFloat()) * (if (night) 135f else 95f)).toInt().coerceIn(0, 160)
                canvas.drawLine(xStart, y, xEnd, y, strokePaint)
            }
            strokePaint.strokeCap = Paint.Cap.BUTT
            canvas.restore()
        }

        // 2. Overhead dark-glass dot-matrix LED display (routeSlotRect)
        val led = routeSlotDst
        if (led.width() > 8f) {
            canvas.save()
            canvas.clipRect(led)

            // Deep LED glass backing
            fillPaint.color = 0xD80A0F16.toInt()
            canvas.drawRoundRect(led, 3f * density, 3f * density, fillPaint)

            val ledColor = when (visualState) {
                ConnectionVisualState.OPEN_WARNING -> 0xFFF59E0B.toInt()
                ConnectionVisualState.SECURE_CONNECTED -> 0xFF34D399.toInt()
                ConnectionVisualState.SCANNING -> 0xFF38BDF8.toInt()
                ConnectionVisualState.IDLE -> if (interactionBurst > 0f) 0xFF38BDF8.toInt() else 0xFFFBBF24.toInt()
            }

            // Left status LED pill dot
            val dotR = max(2.2f * density, led.height() * 0.16f)
            fillPaint.color = ledColor
            fillPaint.alpha = (180 + 75 * breath).toInt()
            canvas.drawCircle(led.left + led.height() * 0.55f, led.centerY(), dotR, fillPaint)

            // Crisp LED display text
            val msg = when {
                visualState == ConnectionVisualState.OPEN_WARNING -> "보안 주의 · 개방형 네트워크"
                visualState == ConnectionVisualState.SCANNING -> "고속열차 Wi-Fi 탐색 중..."
                visualState == ConnectionVisualState.SECURE_CONNECTED -> "고속철도 Wi-Fi · 안심 연결"
                interactionBurst > 0f -> "300 km/h · 신호 최적화 확인"
                else -> "고속철도 객실 · Wi-Fi 대기"
            }
            textPaint.color = ledColor
            textPaint.textSize = (led.height() * 0.46f).coerceIn(8.5f * density, 14f * density)
            val fm = textPaint.fontMetrics
            val baseline = led.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(msg, led.centerX() + led.height() * 0.18f, baseline, textPaint)

            canvas.restore()
        }
    }

    private fun drawCafeBarEffects(canvas: Canvas, statusColor: Int, breath: Float, night: Boolean) {
        // 1. Minimalist architectural typography cleanly centered inside the blank framed wall board
        val board = routeSlotDst
        if (board.width() > 16f) {
            val boardAccent = when (visualState) {
                ConnectionVisualState.OPEN_WARNING -> 0xFFD97706.toInt()
                ConnectionVisualState.SECURE_CONNECTED -> 0xFF059669.toInt()
                ConnectionVisualState.SCANNING -> 0xFF2563EB.toInt()
                ConnectionVisualState.IDLE -> 0xFF57534E.toInt()
            }
            val titleText = if (trademarkSafeMode) "CAFE WI-FI" else "ROASTERY WI-FI"
            val statusLine = when {
                visualState == ConnectionVisualState.OPEN_WARNING -> "보안 주의 · 개방형"
                visualState == ConnectionVisualState.SCANNING -> "매장 네트워크 확인 중..."
                visualState == ConnectionVisualState.SECURE_CONNECTED -> "암호화 연결 완료"
                interactionBurst > 0f -> "신호 감도 양호 · 준비됨"
                else -> "터치해 Wi-Fi 연결"
            }

            // Thin hairline accent bar at top of inner board
            val barW = board.width() * 0.24f
            fillPaint.color = boardAccent
            fillPaint.alpha = 200
            canvas.drawRoundRect(
                board.centerX() - barW * 0.5f,
                board.top + board.height() * 0.26f,
                board.centerX() + barW * 0.5f,
                board.top + board.height() * 0.285f,
                2f * density, 2f * density, fillPaint
            )

            textPaint.color = if (night) 0xFF292524.toInt() else 0xFF1C1917.toInt()
            textPaint.textSize = (board.height() * 0.155f).coerceIn(10f * density, 16f * density)
            canvas.drawText(titleText, board.centerX(), board.top + board.height() * 0.52f, textPaint)

            subTextPaint.color = boardAccent
            subTextPaint.textSize = (board.height() * 0.115f).coerceIn(8.5f * density, 13f * density)
            canvas.drawText(statusLine, board.centerX(), board.top + board.height() * 0.72f, subTextPaint)
        }

        // 2. Soft rising translucent steam wisps curling up from the white ceramic cup rim
        val cup = openingDst
        if (cup.width() > 8f) {
            val cx = cup.centerX() - cup.width() * 0.04f
            val rimY = cup.top + cup.height() * 0.08f
            val steamMaxH = cup.height() * (if (interactionBurst > 0f) 1.55f else 1.25f)

            strokePaint.color = if (night) 0xFFFFF7ED.toInt() else 0xFFFFFFFF.toInt()
            strokePaint.strokeCap = Paint.Cap.ROUND
            for (i in 0..2) {
                val p = (ambientPhase + i * 0.333f) % 1f
                val rise = p * steamMaxH
                val baseOffsetX = (i - 1) * cup.width() * 0.15f
                val sway = sin((p * 2.0 * Math.PI + i * 1.4)).toFloat() * cup.width() * 0.08f
                val yBot = rimY - rise * 0.35f
                val yTop = rimY - rise - cup.height() * 0.22f

                steamPath.reset()
                steamPath.moveTo(cx + baseOffsetX, yBot)
                steamPath.quadTo(
                    cx + baseOffsetX + sway,
                    (yBot + yTop) * 0.5f,
                    cx + baseOffsetX - sway * 0.6f,
                    yTop
                )
                strokePaint.strokeWidth = (2.6f + p * 2.2f) * density
                strokePaint.alpha = (sin(p * Math.PI).toFloat() * (if (night) 110f else 135f)).toInt().coerceIn(0, 150)
                canvas.drawPath(steamPath, strokePaint)
            }
            strokePaint.strokeCap = Paint.Cap.BUTT
        }
    }

    private fun drawPublicAtriumEffects(canvas: Canvas, statusColor: Int, breath: Float, night: Boolean) {
        val k = routeSlotDst
        if (k.width() <= 10f) return

        canvas.save()
        canvas.clipRect(k)

        // Subtle dark-glass UI glow inside the vertical kiosk display
        val cx = k.centerX()
        val cy = k.top + k.height() * 0.44f
        val maxR = k.width() * 0.36f

        // Expanding radar rings
        val speed = if (visualState == ConnectionVisualState.SCANNING || interactionBurst > 0f) 1.8f else 1.0f
        for (i in 0..2) {
            val p = (ambientPhase * speed + i * 0.333f) % 1f
            val r = maxR * (0.22f + p * 0.85f)
            strokePaint.color = statusColor
            strokePaint.strokeWidth = max(1.5f * density, k.width() * 0.015f)
            strokePaint.alpha = ((1f - p) * (if (night) 195f else 175f)).toInt().coerceIn(0, 210)
            canvas.drawCircle(cx, cy, r, strokePaint)
        }

        // Core signal node
        fillPaint.color = statusColor
        fillPaint.alpha = (205 + 50 * breath).toInt()
        canvas.drawCircle(cx, cy, max(4f * density, k.width() * 0.065f), fillPaint)

        // Kiosk typography
        val title = when (visualState) {
            ConnectionVisualState.OPEN_WARNING -> "개방형 주의"
            ConnectionVisualState.SECURE_CONNECTED -> "안심 연결됨"
            ConnectionVisualState.SCANNING -> "신호 탐색 중"
            ConnectionVisualState.IDLE -> if (interactionBurst > 0f) "공공망 확인 중" else "공공 Wi-Fi"
        }
        val sub = when (visualState) {
            ConnectionVisualState.OPEN_WARNING -> "암호화 미확인"
            ConnectionVisualState.SECURE_CONNECTED -> "보안 암호화 활성"
            else -> "PUBLIC ZONE"
        }

        textPaint.color = 0xFFF8FAFC.toInt()
        textPaint.textSize = (k.width() * 0.135f).coerceIn(8.5f * density, 14f * density)
        canvas.drawText(title, cx, k.top + k.height() * 0.72f, textPaint)

        subTextPaint.color = statusColor
        subTextPaint.textSize = (k.width() * 0.095f).coerceIn(7.5f * density, 11f * density)
        canvas.drawText(sub, cx, k.top + k.height() * 0.81f, subTextPaint)

        canvas.restore()
    }

    // ==================== SUBWAY HELPER DRAWING METHODS ====================
    private fun drawHeaderLintelAccent(canvas: Canvas, lineColor: Int, night: Boolean) {
        fillPaint.color = lineColor
        fillPaint.alpha = if (night) 235 else 215
        val r = headerAccentDst.height() * 0.5f
        canvas.drawRoundRect(headerAccentDst, r, r, fillPaint)
    }

    private fun drawSideStripes(canvas: Canvas, lineColor: Int, night: Boolean) {
        fillPaint.color = lineColor
        fillPaint.alpha = if (night) 130 else 155
        canvas.drawRect(leftStripeDst, fillPaint)
        canvas.drawRect(rightStripeDst, fillPaint)
    }

    private fun drawCabinRouteLed(canvas: Canvas, lineColor: Int, breath: Float) {
        val r = routeSlotDst
        if (r.width() <= 4f) return
        val cy = r.centerY()
        val padX = r.width() * 0.11f
        val x0 = r.left + padX
        val x1 = r.right - padX
        val barH = max(2.2f * density, r.height() * 0.10f)

        fillPaint.color = lineColor
        fillPaint.alpha = 225
        canvas.drawRoundRect(x0, cy - barH * 0.5f, x1, cy + barH * 0.5f, barH * 0.5f, barH * 0.5f, fillPaint)

        val count = 5
        val step = (x1 - x0) / (count - 1)
        val baseDotR = max(2.8f * density, r.height() * 0.115f)
        for (i in 0 until count) {
            val sx = x0 + i * step
            val isCurrent = (i == 2)
            if (isCurrent) {
                fillPaint.color = lineColor
                fillPaint.alpha = (55 + (55 * breath)).toInt()
                canvas.drawCircle(sx, cy, baseDotR * (1.75f + 0.25f * breath), fillPaint)
            }
            val dotR = if (isCurrent) baseDotR * 1.25f else baseDotR
            fillPaint.color = Color.WHITE
            fillPaint.alpha = 248
            canvas.drawCircle(sx, cy, dotR, fillPaint)
            strokePaint.color = lineColor
            strokePaint.alpha = 255
            strokePaint.strokeWidth = max(1.5f * density, dotR * 0.42f)
            canvas.drawCircle(sx, cy, dotR, strokePaint)
        }
    }

    private fun drawTracksideSignboard(canvas: Canvas, lineColor: Int, night: Boolean) {
        val bar = signboardBarDst
        val pill = signboardPillDst
        if (bar.width() <= 4f) return

        fillPaint.color = lineColor
        fillPaint.alpha = if (night) 235 else 245
        canvas.drawRect(bar, fillPaint)

        val dotR = bar.height() * 0.34f
        val dotInset = bar.width() * 0.068f
        fillPaint.color = 0xFFF4F7FA.toInt()
        fillPaint.alpha = 250
        canvas.drawCircle(bar.left + dotInset, bar.centerY(), dotR, fillPaint)
        canvas.drawCircle(bar.right - dotInset, bar.centerY(), dotR, fillPaint)

        val pillRadius = pill.height() * 0.5f
        fillPaint.color = 0xFFF7FAFC.toInt()
        fillPaint.alpha = 252
        canvas.drawRoundRect(pill, pillRadius, pillRadius, fillPaint)

        strokePaint.color = lineColor
        strokePaint.alpha = 255
        strokePaint.strokeWidth = max(2.2f * density, pill.height() * 0.11f)
        canvas.drawRoundRect(pill, pillRadius, pillRadius, strokePaint)

        val badgeText = if (trademarkSafeMode) lineSpec.shortBadge else lineSpec.title
        textPaint.color = 0xFF1E293B.toInt()
        textPaint.textSize = (pill.height() * 0.48f).coerceIn(10f * density, 20f * density)
        val fm = textPaint.fontMetrics
        val baseline = pill.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(badgeText, pill.centerX(), baseline, textPaint)
    }

    private fun drawTwoCarDeparture(canvas: Canvas, sprite: Bitmap, night: Boolean) {
        val openH = openingDst.height()
        val trainH = openH * 1.07f
        val trainW = trainH * (sprite.width.toFloat() / sprite.height.toFloat())
        val gangwayW = max(14f * density, trainH * 0.032f)

        val trainBottom = openingDst.bottom + openH * 0.015f
        val trainTop = trainBottom - trainH

        val startX = openingDst.centerX() - trainW * 0.46f
        val totalTravel = trainW * 2.15f + gangwayW + width * 0.35f
        val car1Left = startX - totalTravel * trainProgress
        val car2Left = car1Left + trainW + gangwayW

        trainDst1.set(car1Left, trainTop, car1Left + trainW, trainBottom)
        trainDst2.set(car2Left, trainTop, car2Left + trainW, trainBottom)

        val prevFilter = bitmapPaint.colorFilter
        if (night) {
            bitmapPaint.colorFilter = PorterDuffColorFilter(0x380D1B2A, PorterDuff.Mode.SRC_ATOP)
        }

        if (trainDst1.right > 0f && trainDst1.left < width) {
            canvas.drawBitmap(sprite, null, trainDst1, bitmapPaint)
        }

        val gx0 = trainDst1.right - 3f * density
        val gx1 = trainDst2.left + 3f * density
        if (gx1 > 0f && gx0 < width) {
            gangwayDst.set(gx0, trainTop + trainH * 0.14f, gx1, trainBottom - trainH * 0.03f)
            fillPaint.color = 0xFF181D24.toInt()
            fillPaint.alpha = 255
            canvas.drawRect(gangwayDst, fillPaint)
            strokePaint.color = 0xFF333B46.toInt()
            strokePaint.alpha = 220
            strokePaint.strokeWidth = max(1f, density * 1.1f)
            val ribs = 4
            val ribStep = gangwayDst.width() / (ribs + 1)
            for (i in 1..ribs) {
                val rx = gangwayDst.left + ribStep * i
                canvas.drawLine(rx, gangwayDst.top + 4f, rx, gangwayDst.bottom - 4f, strokePaint)
            }
        }

        if (trainDst2.right > 0f && trainDst2.left < width) {
            canvas.drawBitmap(sprite, null, trainDst2, bitmapPaint)
            val capW = max(8f * density, trainW * 0.018f)
            fillPaint.color = if (night) 0xFF1C232D.toInt() else 0xFF3A424D.toInt()
            fillPaint.alpha = 230
            canvas.drawRoundRect(
                trainDst2.right - capW,
                trainTop + trainH * 0.12f,
                trainDst2.right + capW * 0.3f,
                trainBottom,
                capW * 0.45f,
                capW * 0.45f,
                fillPaint
            )
        }

        bitmapPaint.colorFilter = prevFilter
    }

    private fun drawSlidingPsdDoors(canvas: Canvas, psdBmp: Bitmap, lineColor: Int, night: Boolean) {
        val o = openingDst
        val halfW = o.width() * 0.5f
        val slideOffset = halfW * psdOpenFraction
        val bmpHalfW = psdBmp.width / 2

        canvas.save()
        canvas.clipRect(o)

        psdSrcLeft.set(0, 0, bmpHalfW, psdBmp.height)
        psdDstLeft.set(o.left - slideOffset, o.top, o.left + halfW - slideOffset, o.bottom)
        canvas.drawBitmap(psdBmp, psdSrcLeft, psdDstLeft, bitmapPaint)

        psdSrcRight.set(bmpHalfW, 0, psdBmp.width, psdBmp.height)
        psdDstRight.set(o.left + halfW + slideOffset, o.top, o.right + slideOffset, o.bottom)
        canvas.drawBitmap(psdBmp, psdSrcRight, psdDstRight, bitmapPaint)

        val bandMidY = o.top + o.height() * ((manifest.psdSafetyBandLocalTop + manifest.psdSafetyBandLocalBottom) * 0.5f)
        val stripeHalfH = max(1.8f * density, o.height() * 0.0042f)
        val frameInset = o.width() * 0.044f
        val centerInset = o.width() * 0.060f

        fillPaint.color = lineColor
        fillPaint.alpha = if (night) 210 else 225
        canvas.drawRect(
            psdDstLeft.left + frameInset,
            bandMidY - stripeHalfH,
            psdDstLeft.right - centerInset,
            bandMidY + stripeHalfH,
            fillPaint
        )
        canvas.drawRect(
            psdDstRight.left + centerInset,
            bandMidY - stripeHalfH,
            psdDstRight.right - frameInset,
            bandMidY + stripeHalfH,
            fillPaint
        )

        canvas.restore()
    }

    private fun drawSubwayStatusCue(canvas: Canvas, lineColor: Int, breath: Float) {
        val cx = openingDst.centerX()
        val cy = openingDst.top + openingDst.height() * 0.58f
        val baseR = 44f * density

        if (visualState == ConnectionVisualState.OPEN_WARNING) {
            strokePaint.color = 0xFFF59E0B.toInt()
            strokePaint.alpha = (185 + (70 * breath)).toInt()
            strokePaint.strokeWidth = 3f * density
            canvas.drawCircle(cx, cy, baseR + 6f * density * breath, strokePaint)

            fillPaint.color = 0xFFF59E0B.toInt()
            fillPaint.alpha = 46
            canvas.drawCircle(cx, cy, baseR, fillPaint)
        } else if (visualState == ConnectionVisualState.SCANNING) {
            strokePaint.color = lineColor
            strokePaint.alpha = (145 + (95 * breath)).toInt()
            strokePaint.strokeWidth = 2.5f * density
            canvas.drawCircle(cx, cy, baseR * (0.85f + 0.35f * breath), strokePaint)
        } else if (visualState == ConnectionVisualState.SECURE_CONNECTED) {
            strokePaint.color = lineColor
            strokePaint.alpha = (115 + (60 * breath)).toInt()
            strokePaint.strokeWidth = 2f * density
            canvas.drawCircle(cx, cy, baseR * (0.94f + 0.06f * breath), strokePaint)
        }
    }
}
