package com.krwifi.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import java.util.Calendar

/**
 * Fullscreen background layer rendering 4 seasons x 4 time-of-day sky gradients,
 * 14 night stars (20:00~05:00), and a distant Seoul skyline silhouette with
 * Namsan Tower positioned at width * 0.78f.
 * Supports live preview overrides and 420ms smooth color crossfade.
 * Zero object allocations inside onDraw().
 */
class SkylineBPlusView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), Choreographer.FrameCallback {

    enum class Season { SPRING, SUMMER, AUTUMN, WINTER }
    enum class TimeBand { MORNING, DAY, EVENING, NIGHT }

    private val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mountainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val skylinePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val beaconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val beaconGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val mountainPath = Path()
    private val skylinePath = Path()

    // 14 pre-allocated night starlight coordinates (zero allocation in onDraw)
    private val starXs = floatArrayOf(
        0.08f, 0.16f, 0.24f, 0.33f, 0.42f, 0.51f, 0.60f,
        0.69f, 0.76f, 0.85f, 0.92f, 0.19f, 0.63f, 0.88f
    )
    private val starYs = floatArrayOf(
        0.07f, 0.15f, 0.06f, 0.12f, 0.05f, 0.10f, 0.08f,
        0.14f, 0.06f, 0.12f, 0.08f, 0.23f, 0.20f, 0.21f
    )

    var isNightMode: Boolean = false
        private set

    private var currentSeason: Season = Season.SPRING
    private var currentTimeBand: TimeBand = TimeBand.DAY
    private var previewSeasonIndex: Int? = null
    private var previewTimeSlotIndex: Int? = null

    private var lastW = 0
    private var lastH = 0

    // 420ms smooth color interpolation state
    private var fadeRunning = false
    private var fadeElapsedMs = 0f
    private var lastFrameNanos = 0L

    private var curTop = Color.rgb(11, 18, 38)
    private var curMid = Color.rgb(22, 36, 68)
    private var curBot = Color.rgb(34, 52, 86)
    private var fromTop = curTop
    private var fromMid = curMid
    private var fromBot = curBot
    private var targetTop = curTop
    private var targetMid = curMid
    private var targetBot = curBot

    private var curNightFactor = 0f
    private var fromNightFactor = 0f
    private var targetNightFactor = 0f
    private var hasInitialPalette = false

    private val gradientStops = floatArrayOf(0f, 0.56f, 1f)
    private val gradientColors = IntArray(3)

    init {
        refreshTimeState(Calendar.getInstance())
    }

    /**
     * Override season/time for live preview. Pass null to restore real device clock.
     * seasonIndex: 0=SPRING, 1=SUMMER, 2=AUTUMN, 3=WINTER
     * timeSlotIndex: 0=MORNING, 1=DAY, 2=EVENING, 3=NIGHT
     */
    fun setPreviewOverride(seasonIndex: Int?, timeSlotIndex: Int?) {
        previewSeasonIndex = seasonIndex?.coerceIn(0, 3)
        previewTimeSlotIndex = timeSlotIndex?.coerceIn(0, 3)
        refreshTimeState(Calendar.getInstance(), animate = true)
    }

    fun refreshTimeState(calendar: Calendar = Calendar.getInstance(), animate: Boolean = false) {
        val month = calendar.get(Calendar.MONTH) + 1 // 1..12
        val hour = calendar.get(Calendar.HOUR_OF_DAY) // 0..23

        val realSeason = when (month) {
            in 3..5 -> Season.SPRING
            in 6..8 -> Season.SUMMER
            in 9..11 -> Season.AUTUMN
            else -> Season.WINTER
        }
        val realBand = when (hour) {
            in 5..9 -> TimeBand.MORNING
            in 10..16 -> TimeBand.DAY
            in 17..19 -> TimeBand.EVENING
            else -> TimeBand.NIGHT
        }

        currentSeason = previewSeasonIndex?.let { Season.values()[it] } ?: realSeason
        currentTimeBand = previewTimeSlotIndex?.let { TimeBand.values()[it] } ?: realBand
        isNightMode = if (previewTimeSlotIndex != null) {
            currentTimeBand == TimeBand.NIGHT
        } else {
            isNightHour(hour)
        }

        val (tTop, tMid, tBot) = skyPalette(currentSeason, currentTimeBand)
        val tNight = if (isNightMode) 1f else 0f

        if (!hasInitialPalette || !animate || !isAttachedToWindow) {
            hasInitialPalette = true
            stopFade()
            curTop = tTop; curMid = tMid; curBot = tBot
            targetTop = tTop; targetMid = tMid; targetBot = tBot
            curNightFactor = tNight; targetNightFactor = tNight
            applyInterpolatedColors()
            invalidate()
        } else {
            fromTop = curTop; fromMid = curMid; fromBot = curBot
            targetTop = tTop; targetMid = tMid; targetBot = tBot
            fromNightFactor = curNightFactor; targetNightFactor = tNight
            fadeElapsedMs = 0f
            startFade()
        }
    }

    private fun startFade() {
        if (!fadeRunning && isAttachedToWindow) {
            fadeRunning = true
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun stopFade() {
        if (fadeRunning) {
            fadeRunning = false
            Choreographer.getInstance().removeFrameCallback(this)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!fadeRunning) return
        val dtMs = if (lastFrameNanos == 0L) 16f
        else ((frameTimeNanos - lastFrameNanos) / 1_000_000f).coerceIn(1f, 48f)
        lastFrameNanos = frameTimeNanos

        fadeElapsedMs += dtMs
        val t = (fadeElapsedMs / FADE_DURATION_MS).coerceIn(0f, 1f)
        val eased = t * t * (3f - 2f * t) // smoothstep

        curTop = lerpColor(fromTop, targetTop, eased)
        curMid = lerpColor(fromMid, targetMid, eased)
        curBot = lerpColor(fromBot, targetBot, eased)
        curNightFactor = fromNightFactor + (targetNightFactor - fromNightFactor) * eased

        applyInterpolatedColors()
        invalidate()

        if (t >= 1f) {
            stopFade()
        } else {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt().coerceIn(0, 255)
        val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt().coerceIn(0, 255)
        val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, bl)
    }

    private fun lerpArgb(a: Int, b: Int, t: Float): Int {
        val alpha = (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt().coerceIn(0, 255)
        val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt().coerceIn(0, 255)
        val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt().coerceIn(0, 255)
        val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt().coerceIn(0, 255)
        return Color.argb(alpha, r, g, bl)
    }

    private fun applyInterpolatedColors() {
        val nf = curNightFactor.coerceIn(0f, 1f)
        if (lastH > 0) {
            gradientColors[0] = curTop
            gradientColors[1] = curMid
            gradientColors[2] = curBot
            skyPaint.shader = LinearGradient(
                0f, 0f, 0f, lastH.toFloat(),
                gradientColors,
                gradientStops,
                Shader.TileMode.CLAMP
            )
        }
        mountainPaint.color = lerpArgb(Color.argb(56, 66, 86, 118), Color.argb(120, 18, 28, 52), nf)
        skylinePaint.color = lerpArgb(Color.argb(82, 48, 64, 92), Color.argb(190, 11, 18, 36), nf)
        beaconPaint.color = lerpArgb(Color.argb(155, 232, 92, 92), Color.argb(235, 255, 102, 102), nf)
        beaconGlowPaint.color = lerpArgb(Color.argb(48, 232, 92, 92), Color.argb(85, 255, 88, 88), nf)
        starPaint.color = Color.argb((165f * nf).toInt().coerceIn(0, 165), 224, 236, 255)
    }

    override fun onDetachedFromWindow() {
        stopFade()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        lastW = w
        lastH = h
        if (w > 0 && h > 0) {
            applyInterpolatedColors()
            rebuildPaths(w, h)
        }
    }

    private fun rebuildPaths(w: Int, h: Int) {
        val wf = w.toFloat()
        val hf = h.toFloat()
        val horizonY = hf * 0.56f

        mountainPath.reset()
        mountainPath.moveTo(0f, hf)
        mountainPath.lineTo(0f, horizonY + hf * 0.04f)
        mountainPath.quadTo(wf * 0.18f, horizonY - hf * 0.07f, wf * 0.36f, horizonY - hf * 0.02f)
        mountainPath.quadTo(wf * 0.58f, horizonY - hf * 0.08f, wf * 0.78f, horizonY - hf * 0.04f)
        mountainPath.quadTo(wf * 0.90f, horizonY - hf * 0.02f, wf, horizonY + hf * 0.03f)
        mountainPath.lineTo(wf, hf)
        mountainPath.close()

        // Distant Seoul skyline + Namsan Tower shifted to right golden ratio (width * 0.78f)
        skylinePath.reset()
        skylinePath.moveTo(0f, hf)
        skylinePath.lineTo(0f, horizonY + hf * 0.05f)
        skylinePath.lineTo(wf * 0.06f, horizonY + hf * 0.05f)
        skylinePath.lineTo(wf * 0.06f, horizonY - hf * 0.01f)
        skylinePath.lineTo(wf * 0.12f, horizonY - hf * 0.01f)
        skylinePath.lineTo(wf * 0.12f, horizonY + hf * 0.03f)
        skylinePath.lineTo(wf * 0.20f, horizonY + hf * 0.03f)
        skylinePath.lineTo(wf * 0.20f, horizonY - hf * 0.05f)
        skylinePath.lineTo(wf * 0.26f, horizonY - hf * 0.05f)
        skylinePath.lineTo(wf * 0.26f, horizonY + hf * 0.02f)
        skylinePath.lineTo(wf * 0.36f, horizonY + hf * 0.02f)
        skylinePath.lineTo(wf * 0.36f, horizonY - hf * 0.02f)
        skylinePath.lineTo(wf * 0.43f, horizonY - hf * 0.02f)
        skylinePath.lineTo(wf * 0.43f, horizonY + hf * 0.03f)
        skylinePath.lineTo(wf * 0.56f, horizonY + hf * 0.03f)
        skylinePath.lineTo(wf * 0.56f, horizonY - hf * 0.01f)
        skylinePath.lineTo(wf * 0.63f, horizonY - hf * 0.01f)
        skylinePath.lineTo(wf * 0.63f, horizonY + hf * 0.03f)

        val tx = wf * TOWER_CENTER_X_RATIO
        val towerBaseY = horizonY - hf * 0.04f
        skylinePath.lineTo(wf * 0.68f, horizonY + hf * 0.02f)
        skylinePath.lineTo(tx - wf * 0.014f, towerBaseY)
        skylinePath.lineTo(tx - wf * 0.008f, towerBaseY - hf * 0.06f)
        skylinePath.lineTo(tx - wf * 0.018f, towerBaseY - hf * 0.065f)
        skylinePath.lineTo(tx - wf * 0.016f, towerBaseY - hf * 0.088f)
        skylinePath.lineTo(tx - wf * 0.004f, towerBaseY - hf * 0.092f)
        skylinePath.lineTo(tx - wf * 0.002f, towerBaseY - hf * 0.145f)
        skylinePath.lineTo(tx + wf * 0.002f, towerBaseY - hf * 0.145f)
        skylinePath.lineTo(tx + wf * 0.004f, towerBaseY - hf * 0.092f)
        skylinePath.lineTo(tx + wf * 0.016f, towerBaseY - hf * 0.088f)
        skylinePath.lineTo(tx + wf * 0.018f, towerBaseY - hf * 0.065f)
        skylinePath.lineTo(tx + wf * 0.008f, towerBaseY - hf * 0.06f)
        skylinePath.lineTo(tx + wf * 0.014f, towerBaseY)
        skylinePath.lineTo(wf * 0.87f, horizonY + hf * 0.03f)

        skylinePath.lineTo(wf * 0.90f, horizonY + hf * 0.03f)
        skylinePath.lineTo(wf * 0.90f, horizonY - hf * 0.025f)
        skylinePath.lineTo(wf * 0.95f, horizonY - hf * 0.025f)
        skylinePath.lineTo(wf * 0.95f, horizonY + hf * 0.04f)
        skylinePath.lineTo(wf, horizonY + hf * 0.04f)
        skylinePath.lineTo(wf, hf)
        skylinePath.close()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, skyPaint)

        if (curNightFactor > 0.02f) {
            for (i in starXs.indices) {
                canvas.drawCircle(w * starXs[i], h * starYs[i], if (i % 3 == 0) 2.2f else 1.4f, starPaint)
            }
        }

        canvas.drawPath(mountainPath, mountainPaint)
        canvas.drawPath(skylinePath, skylinePaint)

        // Subtle red aviation beacon at Namsan Tower apex (right golden ratio)
        val tx = w * TOWER_CENTER_X_RATIO
        val beaconY = h * 0.56f - h * 0.04f - h * 0.145f
        canvas.drawCircle(tx, beaconY, 9.0f, beaconGlowPaint)
        canvas.drawCircle(tx, beaconY, 3.6f, beaconPaint)
    }

    private fun skyPalette(season: Season, band: TimeBand): Triple<Int, Int, Int> {
        if (band == TimeBand.NIGHT) {
            return when (season) {
                Season.WINTER -> Triple(Color.rgb(9, 15, 32), Color.rgb(19, 31, 58), Color.rgb(28, 45, 76))
                else -> Triple(Color.rgb(11, 18, 38), Color.rgb(22, 36, 68), Color.rgb(34, 52, 86))
            }
        }
        return when (season) {
            Season.SPRING -> when (band) {
                TimeBand.MORNING -> Triple(Color.rgb(184, 214, 246), Color.rgb(245, 224, 228), Color.rgb(252, 246, 242))
                TimeBand.DAY -> Triple(Color.rgb(154, 206, 248), Color.rgb(218, 236, 250), Color.rgb(244, 247, 250))
                else -> Triple(Color.rgb(112, 138, 198), Color.rgb(238, 182, 168), Color.rgb(248, 226, 214))
            }
            Season.SUMMER -> when (band) {
                TimeBand.MORNING -> Triple(Color.rgb(142, 202, 248), Color.rgb(216, 238, 252), Color.rgb(240, 248, 252))
                TimeBand.DAY -> Triple(Color.rgb(108, 182, 244), Color.rgb(198, 230, 250), Color.rgb(236, 246, 252))
                else -> Triple(Color.rgb(74, 118, 186), Color.rgb(234, 162, 128), Color.rgb(246, 214, 192))
            }
            Season.AUTUMN -> when (band) {
                TimeBand.MORNING -> Triple(Color.rgb(168, 198, 232), Color.rgb(242, 214, 192), Color.rgb(250, 240, 230))
                TimeBand.DAY -> Triple(Color.rgb(142, 188, 232), Color.rgb(220, 228, 238), Color.rgb(246, 242, 236))
                else -> Triple(Color.rgb(98, 108, 166), Color.rgb(228, 152, 118), Color.rgb(246, 208, 182))
            }
            Season.WINTER -> when (band) {
                TimeBand.MORNING -> Triple(Color.rgb(166, 192, 226), Color.rgb(222, 228, 240), Color.rgb(242, 244, 248))
                TimeBand.DAY -> Triple(Color.rgb(148, 186, 224), Color.rgb(214, 226, 240), Color.rgb(238, 242, 248))
                else -> Triple(Color.rgb(86, 108, 156), Color.rgb(186, 168, 196), Color.rgb(226, 218, 228))
            }
        }
    }

    companion object {
        private const val TOWER_CENTER_X_RATIO = 0.78f
        private const val FADE_DURATION_MS = 420f
        fun isNightHour(hour: Int): Boolean = hour >= 20 || hour < 5
    }
}
