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

/**
 * High-precision architectural diorama stage renderer (Phase 2A+).
 * - Image-native 0..1 coordinate mapping via single CENTER_CROP transform
 * - Compact preview framing support for Settings live card
 * - ARGB_8888 decoding (zero night gradient banding)
 * - Photorealistic 3D sliding PSD doors + 2-car brushed stainless steel departure with gangway
 * - 5-zone dynamic subway line color sync including opposite-wall backlit station signboard
 * - Zero-permission View.performHapticFeedback safety (0% SecurityException risk)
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
        private val cache = LruCache<String, Bitmap>(14)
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

    private var seqAnimator: ValueAnimator? = null
    private var ambientAnimator: ValueAnimator? = null
    private var visibleNow: Boolean = true

    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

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

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    private fun isNightMode(): Boolean = atmosphere.dark || atmosphere.stars

    fun setManifest(next: StageManifest) {
        if (manifest.skinId != next.skinId) {
            manifest = next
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

    fun triggerDepartureCycle() {
        when (phase) {
            StagePhase.PARKED_OPEN -> startCloseAndDepart(departTrain = true)
            StagePhase.EMPTY_TUNNEL -> startOpenDoors()
            else -> Unit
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
            duration = 2400L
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
            (vh * 0.5f - sh * scale * 0.525f).coerceIn(vh - sh * scale, 0f)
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
        val openBmp = BitmapPool.load(context, if (night) manifest.nightOpenDrawable else manifest.dayOpenDrawable)
        val tunnelBmp = BitmapPool.load(context, if (night) manifest.nightTunnelDrawable else manifest.dayTunnelDrawable)
        val psdBmp = BitmapPool.load(context, if (night) manifest.nightPsdDrawable else manifest.dayPsdDrawable)
        val fgBmp = BitmapPool.load(context, if (night) manifest.nightForegroundDrawable else manifest.dayForegroundDrawable)
        val spriteBase = BitmapPool.load(context, manifest.trainSpriteDrawable)

        val lineColor = lineSpec.color
        val breath = 0.5f - 0.5f * cos(ambientPhase * 2.0 * Math.PI).toFloat()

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
            drawCenterStatusCue(canvas, lineColor, breath, night)
        }
    }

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

    private fun drawCenterStatusCue(canvas: Canvas, lineColor: Int, breath: Float, night: Boolean) {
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
