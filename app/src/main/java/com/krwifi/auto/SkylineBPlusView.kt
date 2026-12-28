package com.krwifi.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import java.util.Calendar
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/**
 * Minimalist fullscreen atmospheric sky background with:
 * - 3-stop atmospheric gradient (4 seasons x 4 time bands, 420ms smooth crossfade)
 * - 3-blob multi-radial aurora layer (time-adaptive brightness)
 * - Subtle edge vignette + central diorama floor contact glow
 * - Static 64x64 grayscale film noise BitmapShader overlay (alpha 5/255 ~= 2%)
 * - Pre-allocated refined seasonal/time particles (18 falling/floating, 22 night stars)
 * - Exposed readability & parallax APIs: isLightBackground, currentTimeSlot, setParallaxOffset()
 * - Zero object allocations inside onDraw(), single Choreographer loop stopped on pause/stop/detach
 */
class SkylineBPlusView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), Choreographer.FrameCallback {

    enum class Season { SPRING, SUMMER, AUTUMN, WINTER }
    enum class TimeBand { MORNING, DAY, EVENING, NIGHT }

    private val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val auroraTopLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val auroraMidRightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val auroraBottomPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ambientGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stageContactGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val noisePaint = Paint().apply {
        alpha = 5 // ~2% static film grain overlay
        isFilterBitmap = false
    }
    private val sunRayPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Pre-allocated particle arrays (max 18 seasonal particles, 22 night stars) — 0 allocations in onDraw()
    private val seasonCount = 18
    private val pX = FloatArray(seasonCount)
    private val pY = FloatArray(seasonCount)
    private val pSpeedY = FloatArray(seasonCount)
    private val pDriftAmp = FloatArray(seasonCount)
    private val pPhase = FloatArray(seasonCount)
    private val pSize = FloatArray(seasonCount)
    private val pAngle = FloatArray(seasonCount)
    private val pSpin = FloatArray(seasonCount)
    private val pAlpha = FloatArray(seasonCount)

    private val starCount = 22
    private val starXs = floatArrayOf(
        0.07f, 0.14f, 0.22f, 0.30f, 0.39f, 0.47f, 0.56f, 0.64f, 0.72f, 0.80f, 0.88f,
        0.11f, 0.19f, 0.27f, 0.35f, 0.44f, 0.53f, 0.61f, 0.69f, 0.77f, 0.85f, 0.93f
    )
    private val starYs = floatArrayOf(
        0.05f, 0.11f, 0.04f, 0.14f, 0.07f, 0.12f, 0.05f, 0.15f, 0.06f, 0.11f, 0.08f,
        0.22f, 0.18f, 0.26f, 0.21f, 0.28f, 0.19f, 0.25f, 0.20f, 0.29f, 0.23f, 0.17f
    )
    private val starPhase = FloatArray(starCount)
    private val starRadius = FloatArray(starCount)

    var isNightMode: Boolean = false
        private set

    var isLightBackground: Boolean = false
        private set

    var currentTimeSlot: Int = 1
        private set

    private var currentSeason: Season = Season.SPRING
    private var currentTimeBand: TimeBand = TimeBand.DAY
    private var previewSeasonIndex: Int? = null
    private var previewTimeSlotIndex: Int? = null

    private var lastW = 0
    private var lastH = 0
    private val density = resources.displayMetrics.density
    private val maxParallaxPx = 11f * density

    // Parallax offset applied ONLY to particle layer (clamped to +/-11dp)
    private var parallaxX = 0f
    private var parallaxY = 0f

    // Choreographer loop (shared for 420ms gradient fade + ambient particle animation)
    private var loopRunning = false
    private var fadeActive = false
    private var fadeElapsedMs = 0f
    private var lastFrameNanos = 0L
    private var animTimeSec = 0f

    private var curTop = Color.rgb(7, 12, 24)
    private var curMid = Color.rgb(16, 26, 48)
    private var curBot = Color.rgb(24, 39, 66)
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

    private val gradientStops = floatArrayOf(0f, 0.54f, 1f)
    private val gradientColors = IntArray(3)
    private val auroraColors = IntArray(2)
    private val glowColors = IntArray(2)
    private val glowStops = floatArrayOf(0f, 1f)
    private val contactGlowColors = IntArray(2)
    private val vignetteColors = IntArray(3)
    private val vignetteStops = floatArrayOf(0f, 0.55f, 1f)
    private val sunColors = IntArray(2)
    private val sunStops = floatArrayOf(0f, 1f)

    // Static 64x64 film noise texture created once in init (zero allocation in onDraw)
    private var noiseBitmap: Bitmap? = null

    init {
        initNoiseShader()
        initParticles()
        refreshTimeState(Calendar.getInstance())
    }

    private fun initNoiseShader() {
        val size = 64
        val pixels = IntArray(size * size)
        val rng = Random(20261228L)
        for (i in pixels.indices) {
            val v = rng.nextInt(256)
            pixels[i] = Color.argb(255, v, v, v)
        }
        val bmp = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        noiseBitmap = bmp
        noisePaint.shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        noisePaint.alpha = 5 // ~2% static film grain overlay
    }

    private fun initParticles() {
        for (i in 0 until seasonCount) {
            val seed = (i * 37 + 13) % 100
            pX[i] = ((i * 53 + 17) % 100) / 100f
            pY[i] = ((i * 29 + 7) % 100) / 100f
            pSpeedY[i] = 0.028f + (seed / 100f) * 0.036f
            pDriftAmp[i] = (8f + (i % 5) * 4.5f) * density
            pPhase[i] = (i * 0.87f) % (2f * PI.toFloat())
            // Refined radius: 1.4dp ~ 2.8dp to avoid coarse specks on dark sky/text
            pSize[i] = (1.4f + (i % 5) * 0.35f) * density
            pAngle[i] = (i * 41f) % 360f
            pSpin[i] = (if (i % 2 == 0) 1f else -1f) * (18f + (i % 5) * 8f)
            // Refined alpha: 22% ~ 40%
            pAlpha[i] = 0.22f + (i % 4) * 0.06f
        }
        for (i in 0 until starCount) {
            starPhase[i] = (i * 1.13f) % (2f * PI.toFloat())
            starRadius[i] = (if (i % 4 == 0) 1.75f else if (i % 2 == 0) 1.35f else 1.0f) * density
        }
    }

    /**
     * Parallax input from device rotation/gravity sensor.
     * Applied exclusively to the atmospheric particle layer, clamped to +/-11dp.
     */
    fun setParallaxOffset(pxX: Float, pxY: Float) {
        val nx = pxX.coerceIn(-maxParallaxPx, maxParallaxPx)
        val ny = pxY.coerceIn(-maxParallaxPx, maxParallaxPx)
        if (nx != parallaxX || ny != parallaxY) {
            parallaxX = nx
            parallaxY = ny
            if (!loopRunning) invalidate()
        }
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
        val month = calendar.get(Calendar.MONTH) + 1
        val hour = calendar.get(Calendar.HOUR_OF_DAY)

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
        currentTimeSlot = currentTimeBand.ordinal
        isNightMode = if (previewTimeSlotIndex != null) {
            currentTimeBand == TimeBand.NIGHT
        } else {
            isNightHour(hour)
        }

        val (tTop, tMid, tBot) = skyPalette(currentSeason, currentTimeBand)
        val tNight = if (isNightMode) 1f else 0f

        // Compute readability flag from top/mid sky luminance
        val topLum = (0.299f * Color.red(tTop) + 0.587f * Color.green(tTop) + 0.114f * Color.blue(tTop)) / 255f
        val midLum = (0.299f * Color.red(tMid) + 0.587f * Color.green(tMid) + 0.114f * Color.blue(tMid)) / 255f
        isLightBackground = !isNightMode && ((topLum * 0.65f + midLum * 0.35f) >= 0.58f)

        if (!hasInitialPalette || !animate || !isAttachedToWindow) {
            hasInitialPalette = true
            fadeActive = false
            curTop = tTop; curMid = tMid; curBot = tBot
            targetTop = tTop; targetMid = tMid; targetBot = tBot
            curNightFactor = tNight; targetNightFactor = tNight
            applyInterpolatedColors()
            rebuildAmbientShaders()
            invalidate()
        } else {
            fromTop = curTop; fromMid = curMid; fromBot = curBot
            targetTop = tTop; targetMid = tMid; targetBot = tBot
            fromNightFactor = curNightFactor; targetNightFactor = tNight
            fadeElapsedMs = 0f
            fadeActive = true
            startLoop()
        }
    }

    fun resumeAmbientLoop() {
        startLoop()
    }

    fun stopAmbientLoop() {
        stopLoop()
    }

    private fun startLoop() {
        if (!loopRunning && isAttachedToWindow) {
            loopRunning = true
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun stopLoop() {
        if (loopRunning) {
            loopRunning = false
            Choreographer.getInstance().removeFrameCallback(this)
        }
    }

    fun stopFade() {
        fadeActive = false
        stopLoop()
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!loopRunning) return
        val dt = if (lastFrameNanos == 0L) 0.016f
        else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.048f)
        lastFrameNanos = frameTimeNanos
        val dtMs = dt * 1000f
        animTimeSec += dt

        if (fadeActive) {
            fadeElapsedMs += dtMs
            val t = (fadeElapsedMs / FADE_DURATION_MS).coerceIn(0f, 1f)
            val eased = t * t * (3f - 2f * t)
            curTop = lerpColor(fromTop, targetTop, eased)
            curMid = lerpColor(fromMid, targetMid, eased)
            curBot = lerpColor(fromBot, targetBot, eased)
            curNightFactor = fromNightFactor + (targetNightFactor - fromNightFactor) * eased
            applyInterpolatedColors()
            if (t >= 1f) {
                fadeActive = false
                rebuildAmbientShaders()
            }
        }

        // Advance seasonal particles in-place (zero allocation)
        val isWinter = currentSeason == Season.WINTER
        val isSummerLight = currentSeason == Season.SUMMER && !isNightMode &&
            (currentTimeBand == TimeBand.MORNING || currentTimeBand == TimeBand.DAY)

        for (i in 0 until seasonCount) {
            val speed = when {
                isWinter -> pSpeedY[i] * 0.85f
                isSummerLight -> -pSpeedY[i] * 0.35f // subtle drifting light motes
                else -> pSpeedY[i]
            }
            pY[i] += speed * dt
            if (pY[i] > 1.06f) {
                pY[i] = -0.06f
                pX[i] = ((i * 53 + (animTimeSec * 19f).toInt()) % 100) / 100f
            } else if (pY[i] < -0.08f) {
                pY[i] = 1.04f
            }
            pAngle[i] = (pAngle[i] + pSpin[i] * dt) % 360f
        }

        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt().coerceIn(0, 255)
        val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt().coerceIn(0, 255)
        val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, bl)
    }

    private fun applyInterpolatedColors() {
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
    }

    private fun rebuildAmbientShaders() {
        if (lastW <= 0 || lastH <= 0) return
        val wf = lastW.toFloat()
        val hf = lastH.toFloat()

        // 1) 3-blob multi-radial aurora layer (time-adaptive brightness)
        if (isNightMode) {
            auroraColors[0] = Color.argb(31, 0x16, 0x4E, 0x63) // #164E63 @ 12%
            auroraColors[1] = Color.argb(0, 0x16, 0x4E, 0x63)
        } else if (currentTimeBand == TimeBand.EVENING) {
            auroraColors[0] = Color.argb(26, 0x7D, 0xD3, 0xFC)
            auroraColors[1] = Color.argb(0, 0x7D, 0xD3, 0xFC)
        } else {
            auroraColors[0] = Color.argb(34, 0xBA, 0xE6, 0xFD) // soft sky glow
            auroraColors[1] = Color.argb(0, 0xBA, 0xE6, 0xFD)
        }
        auroraTopLeftPaint.shader = RadialGradient(
            wf * 0.12f, hf * 0.20f, wf * 0.55f,
            auroraColors, glowStops, Shader.TileMode.CLAMP
        )

        if (isNightMode) {
            auroraColors[0] = Color.argb(23, 0x25, 0x63, 0xEB) // #2563EB @ 9%
            auroraColors[1] = Color.argb(0, 0x25, 0x63, 0xEB)
        } else if (currentTimeBand == TimeBand.EVENING) {
            auroraColors[0] = Color.argb(34, 0xFB, 0x92, 0x3C) // warm apricot/purple evening glow
            auroraColors[1] = Color.argb(0, 0xA8, 0x55, 0xF7)
        } else {
            auroraColors[0] = Color.argb(24, 0xE0, 0xF2, 0xFE)
            auroraColors[1] = Color.argb(0, 0xE0, 0xF2, 0xFE)
        }
        auroraMidRightPaint.shader = RadialGradient(
            wf * 0.90f, hf * 0.42f, wf * 0.48f,
            auroraColors, glowStops, Shader.TileMode.CLAMP
        )

        if (isNightMode) {
            auroraColors[0] = Color.argb(15, 0x7C, 0x3A, 0xED) // #7C3AED @ 6%
            auroraColors[1] = Color.argb(0, 0x7C, 0x3A, 0xED)
        } else if (currentTimeBand == TimeBand.EVENING) {
            auroraColors[0] = Color.argb(24, 0xA7, 0x8B, 0xFA)
            auroraColors[1] = Color.argb(0, 0xA7, 0x8B, 0xFA)
        } else {
            auroraColors[0] = Color.argb(20, 0xE0, 0xE7, 0xFF)
            auroraColors[1] = Color.argb(0, 0xE0, 0xE7, 0xFF)
        }
        auroraBottomPaint.shader = RadialGradient(
            wf * 0.50f, hf * 0.95f, wf * 0.45f,
            auroraColors, glowStops, Shader.TileMode.CLAMP
        )

        // Subtle radial ambient glow behind the central diorama stage
        if (isNightMode) {
            glowColors[0] = Color.argb(46, 72, 134, 232)
            glowColors[1] = Color.argb(0, 72, 134, 232)
        } else if (currentTimeBand == TimeBand.EVENING) {
            glowColors[0] = Color.argb(54, 255, 178, 122)
            glowColors[1] = Color.argb(0, 255, 178, 122)
        } else {
            glowColors[0] = Color.argb(66, 255, 255, 255)
            glowColors[1] = Color.argb(0, 255, 255, 255)
        }
        ambientGlowPaint.shader = RadialGradient(
            wf * 0.5f, hf * 0.44f, minOf(wf, hf) * 0.68f,
            glowColors, glowStops, Shader.TileMode.CLAMP
        )

        // Central diorama lower stage contact glow (#38BDF8 @ 12%, width 0.62w -> radius 0.31w)
        val contactAlpha = if (isNightMode) 31 else 18
        contactGlowColors[0] = Color.argb(contactAlpha, 0x38, 0xBD, 0xF8)
        contactGlowColors[1] = Color.argb(0, 0x38, 0xBD, 0xF8)
        stageContactGlowPaint.shader = RadialGradient(
            wf * 0.5f, hf * 0.60f, wf * 0.31f,
            contactGlowColors, glowStops, Shader.TileMode.CLAMP
        )

        // Subtle edge vignette (night 28%, day 8%)
        val vigAlpha = if (isNightMode) 71 else 20
        vignetteColors[0] = Color.argb(0, 0, 0, 0)
        vignetteColors[1] = Color.argb(vigAlpha / 3, 2, 6, 16)
        vignetteColors[2] = Color.argb(vigAlpha, 2, 6, 16)
        vignettePaint.shader = RadialGradient(
            wf * 0.5f, hf * 0.46f, maxOf(wf, hf) * 0.72f,
            vignetteColors, vignetteStops, Shader.TileMode.CLAMP
        )

        // Summer morning/day subtle diagonal sunlight glow from top-left
        sunColors[0] = Color.argb(64, 255, 248, 224)
        sunColors[1] = Color.argb(0, 255, 248, 224)
        sunRayPaint.shader = RadialGradient(
            wf * 0.14f, hf * 0.02f, maxOf(wf, hf) * 0.78f,
            sunColors, sunStops, Shader.TileMode.CLAMP
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startLoop()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        lastW = w
        lastH = h
        if (w > 0 && h > 0) {
            applyInterpolatedColors()
            rebuildAmbientShaders()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1) 3-stop atmospheric sky gradient
        canvas.drawRect(0f, 0f, w, h, skyPaint)

        // 2) 3-blob multi-radial aurora stage (zero allocations)
        canvas.drawRect(0f, 0f, w, h, auroraTopLeftPaint)
        canvas.drawRect(0f, 0f, w, h, auroraMidRightPaint)
        canvas.drawRect(0f, 0f, w, h, auroraBottomPaint)

        // 3) Subtle radial glow behind diorama + lower stage contact glow
        canvas.drawCircle(w * 0.5f, h * 0.44f, minOf(w, h) * 0.68f, ambientGlowPaint)
        canvas.drawCircle(w * 0.5f, h * 0.60f, w * 0.31f, stageContactGlowPaint)

        // 4) Summer morning/day soft diagonal sunlight glow
        val isSummerLight = currentSeason == Season.SUMMER && !isNightMode &&
            (currentTimeBand == TimeBand.MORNING || currentTimeBand == TimeBand.DAY)
        if (isSummerLight) {
            val save = canvas.save()
            canvas.translate(parallaxX * 0.35f, parallaxY * 0.35f)
            canvas.drawCircle(w * 0.14f, h * 0.02f, maxOf(w, h) * 0.78f, sunRayPaint)
            canvas.restoreToCount(save)
        }

        // 5) Night stars (22 subtle twinkling points with parallax)
        if (curNightFactor > 0.02f) {
            for (i in 0 until starCount) {
                val twinkle = 0.62f + 0.38f * sin(animTimeSec * 1.45f + starPhase[i])
                val a = (145f * curNightFactor * twinkle).toInt().coerceIn(0, 155)
                starPaint.color = Color.argb(a, 226, 238, 255)
                val sx = w * starXs[i] + parallaxX
                val sy = h * starYs[i] + parallaxY
                canvas.drawCircle(sx, sy, starRadius[i], starPaint)
            }
        }

        // 6) Seasonal atmospheric particles (18 items, refined 1.4-2.8dp radius, 22-40% alpha)
        when (currentSeason) {
            Season.WINTER -> drawWinterSnow(canvas, w, h)
            Season.SPRING -> if (!isNightMode) drawSpringPetals(canvas, w, h)
            Season.AUTUMN -> if (!isNightMode) drawAutumnLeaves(canvas, w, h)
            Season.SUMMER -> if (isSummerLight) drawSummerLightMotes(canvas, w, h)
        }

        // 7) Subtle edge vignette
        canvas.drawRect(0f, 0f, w, h, vignettePaint)

        // 8) Static 2% film noise texture overlay (alpha 5/255)
        canvas.drawRect(0f, 0f, w, h, noisePaint)
    }

    private fun drawSpringPetals(canvas: Canvas, w: Float, h: Float) {
        for (i in 0 until seasonCount) {
            val x = pX[i] * w + sin(animTimeSec * 0.9f + pPhase[i]) * pDriftAmp[i] + parallaxX
            val y = pY[i] * h + parallaxY
            val a = (pAlpha[i] * 255f).toInt().coerceIn(56, 102)
            particlePaint.color = if (i % 2 == 0) {
                Color.argb(a, 255, 198, 214)
            } else {
                Color.argb(a, 255, 224, 232)
            }
            val save = canvas.save()
            canvas.translate(x, y)
            canvas.rotate(pAngle[i])
            val r = pSize[i]
            canvas.drawOval(-r * 1.1f, -r * 0.62f, r * 1.1f, r * 0.62f, particlePaint)
            canvas.restoreToCount(save)
        }
    }

    private fun drawSummerLightMotes(canvas: Canvas, w: Float, h: Float) {
        for (i in 0 until seasonCount) {
            val x = pX[i] * w + sin(animTimeSec * 0.65f + pPhase[i]) * (pDriftAmp[i] * 0.7f) + parallaxX
            val y = pY[i] * h + parallaxY
            val pulse = 0.65f + 0.35f * sin(animTimeSec * 1.2f + pPhase[i])
            val a = (pAlpha[i] * 255f * pulse).toInt().coerceIn(45, 96)
            particlePaint.color = Color.argb(a, 255, 250, 226)
            canvas.drawCircle(x, y, pSize[i], particlePaint)
        }
    }

    private fun drawAutumnLeaves(canvas: Canvas, w: Float, h: Float) {
        for (i in 0 until seasonCount) {
            val x = pX[i] * w + sin(animTimeSec * 1.05f + pPhase[i]) * pDriftAmp[i] + parallaxX
            val y = pY[i] * h + parallaxY
            val a = (pAlpha[i] * 255f).toInt().coerceIn(56, 102)
            particlePaint.color = when (i % 3) {
                0 -> Color.argb(a, 228, 134, 62)
                1 -> Color.argb(a, 214, 98, 52)
                else -> Color.argb(a, 236, 174, 78)
            }
            val save = canvas.save()
            canvas.translate(x, y)
            canvas.rotate(pAngle[i])
            val r = pSize[i]
            canvas.drawOval(-r * 1.15f, -r * 0.55f, r * 1.15f, r * 0.55f, particlePaint)
            canvas.restoreToCount(save)
        }
    }

    private fun drawWinterSnow(canvas: Canvas, w: Float, h: Float) {
        for (i in 0 until seasonCount) {
            val x = pX[i] * w + sin(animTimeSec * 0.72f + pPhase[i]) * (pDriftAmp[i] * 0.85f) + parallaxX
            val y = pY[i] * h + parallaxY
            // 22% ~ 40% alpha (soft snow, zero coarse gray dots over night text)
            val a = (pAlpha[i] * 255f).toInt().coerceIn(56, 102)
            particlePaint.color = Color.argb(a, 244, 249, 255)
            canvas.drawCircle(x, y, pSize[i], particlePaint)
        }
    }

    private fun skyPalette(season: Season, band: TimeBand): Triple<Int, Int, Int> {
        if (band == TimeBand.NIGHT) {
            return Triple(Color.rgb(7, 12, 24), Color.rgb(16, 26, 48), Color.rgb(24, 39, 66))
        }
        return when (season) {
            Season.SPRING -> when (band) {
                TimeBand.MORNING -> Triple(Color.rgb(186, 216, 248), Color.rgb(246, 224, 230), Color.rgb(252, 246, 244))
                TimeBand.DAY -> Triple(Color.rgb(154, 206, 248), Color.rgb(218, 236, 250), Color.rgb(246, 249, 252))
                else -> Triple(Color.rgb(104, 130, 190), Color.rgb(236, 178, 166), Color.rgb(248, 224, 212))
            }
            Season.SUMMER -> when (band) {
                TimeBand.MORNING -> Triple(Color.rgb(140, 202, 248), Color.rgb(216, 238, 252), Color.rgb(242, 249, 252))
                TimeBand.DAY -> Triple(Color.rgb(104, 180, 244), Color.rgb(194, 228, 250), Color.rgb(236, 246, 252))
                else -> Triple(Color.rgb(72, 114, 182), Color.rgb(234, 160, 126), Color.rgb(246, 212, 190))
            }
            Season.AUTUMN -> when (band) {
                TimeBand.MORNING -> Triple(Color.rgb(166, 196, 232), Color.rgb(242, 214, 192), Color.rgb(250, 240, 230))
                TimeBand.DAY -> Triple(Color.rgb(142, 188, 232), Color.rgb(220, 228, 238), Color.rgb(246, 242, 236))
                else -> Triple(Color.rgb(94, 104, 162), Color.rgb(228, 148, 114), Color.rgb(246, 206, 180))
            }
            Season.WINTER -> when (band) {
                TimeBand.MORNING -> Triple(Color.rgb(168, 194, 228), Color.rgb(224, 230, 242), Color.rgb(244, 246, 250))
                TimeBand.DAY -> Triple(Color.rgb(148, 186, 224), Color.rgb(214, 226, 240), Color.rgb(240, 244, 250))
                else -> Triple(Color.rgb(82, 104, 152), Color.rgb(184, 166, 196), Color.rgb(224, 216, 228))
            }
        }
    }

    companion object {
        private const val FADE_DURATION_MS = 420f
        fun isNightHour(hour: Int): Boolean = hour >= 20 || hour < 5
    }
}
