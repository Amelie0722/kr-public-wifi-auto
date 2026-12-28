package com.krwifi.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Interactive 3D diorama view using Canvas.drawBitmapMesh (4x4 grid) with:
 * - Underdamped 2-axis spring physics (stiffness = 220f, damping = 5.4f)
 * - Direct touch squish, real-time drag shear, elastic rebound, and <= 200ms rapid tap boost (1.25x)
 * - 2-phase category swap transition (0~130ms shrink/fade/compress -> bitmap swap -> 130~500ms pop/bounce)
 * - Multi-stage OFF <-> SCANNING <-> ON sequence (powerLevel 340ms fade, dim filter, halo, scan & ON wave rings)
 * - Fixed wooden pedestal anchor (pivotY = 0.83f) & RadialGradient contact shadow (scy = 0.815f)
 * - Zero object allocations inside onDraw()
 */
class DioramaWorldView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), Choreographer.FrameCallback {

    enum class Category(val resId: Int, val label: String) {
        CITY(R.drawable.diorama_city, "공공·도서관"),
        BUS(R.drawable.diorama_bus, "버스·휴게소"),
        CAFE(R.drawable.diorama_cafe, "카페·편의점"),
        RAIL(R.drawable.diorama_rail, "KTX·철도"),
        AIRPORT(R.drawable.diorama_airport, "공항"),
        HOME(R.drawable.diorama_home, "내 Wi-Fi")
    }

    enum class ConnectionState { OFF, CONNECTING, ON }

    private val meshCols = 4
    private val meshRows = 4
    private val vertCount = (meshCols + 1) * (meshRows + 1)
    private val verts = FloatArray(vertCount * 2)
    private val rowWeights = floatArrayOf(1.00f, 0.86f, 0.46f, 0.12f, 0.00f)

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scanRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF38BDF8.toInt()
    }
    private val onWavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF3E91FF.toInt()
    }
    private val ringRect = RectF()
    private val shadowColors = intArrayOf(0x8A000000.toInt(), 0x00000000)
    private val shadowStops = floatArrayOf(0f, 1f)

    // Pre-allocated ColorMatrices for OFF dim + night tint composition
    private val dimMatrix = ColorMatrix()
    private val nightMatrix = ColorMatrix(
        floatArrayOf(
            0.76f, 0f, 0f, 0f, -8f,
            0f, 0.84f, 0f, 0f, -4f,
            0f, 0f, 1.06f, 0f, 14f,
            0f, 0f, 0f, 1f, 0f
        )
    )
    private val combinedMatrix = ColorMatrix()
    private var lastFilterKey = -1

    private var currentCategory: Category = Category.CITY
    private var pendingCategory: Category? = null
    private var currentBitmap: Bitmap? = null
    private var connectionState: ConnectionState = ConnectionState.OFF
    private var nightMode: Boolean = false

    // 2-phase category swap transition state (0~130ms out, 130~500ms in)
    private var swapping = false
    private var swapElapsedMs = 0f
    private var swapBitmapSwapped = false
    private var swapScale = 1.0f
    private var swapAlpha = 255

    // Multi-stage power state transition (0f = OFF, 1f = ON) over 340ms
    private var powerLevel = 0f
    private var targetPowerLevel = 0f
    private var scanRingPhase = 0f
    private var onWaveActive = false
    private var onWaveElapsedMs = 0f

    // 2-axis underdamped spring physics (damping ratio ~0.18 -> 3~4 bouncy oscillations)
    private val stiffness = 220f
    private val damping = 5.4f
    private var posY = 0f
    private var velY = 0f
    private var posX = 0f
    private var velX = 0f

    // Continuous idle breathing / scanning pulse state
    private var breathPhase = 0f
    private var breathY = 0f

    private var lastFrameNanos = 0L
    private var physicsRunning = false
    private var lastTapMs = 0L
    private var downX = 0f
    private var isDragging = false

    private var drawLeft = 0f
    private var drawTop = 0f
    private var drawSize = 0f

    init {
        val density = resources.displayMetrics.density
        scanRingPaint.strokeWidth = (2.2f * density).coerceAtLeast(2f)
        onWavePaint.strokeWidth = (3.0f * density).coerceAtLeast(2.5f)
        loadBitmap(currentCategory)
        applyColorFilterIfNeeded(force = true)
    }

    fun setCategory(category: Category) {
        val target = if (swapping) pendingCategory else currentCategory
        if (target == category) return
        pendingCategory = category
        swapping = true
        swapElapsedMs = 0f
        swapBitmapSwapped = false
        // Phase 1 kick: compress downward smoothly
        posY = (posY - 0.22f).coerceIn(-0.45f, 0.45f)
        startPhysicsLoop()
    }

    fun setConnectionState(state: ConnectionState) {
        if (connectionState == state) return
        val prev = connectionState
        connectionState = state
        when (state) {
            ConnectionState.OFF -> {
                targetPowerLevel = 0f
                onWaveActive = false
                triggerBounce(-0.35f, 0f)
            }
            ConnectionState.CONNECTING -> {
                targetPowerLevel = 0.85f
                scanRingPhase = 0f
                triggerBounce(0.75f, 0.15f)
            }
            ConnectionState.ON -> {
                targetPowerLevel = 1f
                if (prev == ConnectionState.OFF || prev == ConnectionState.CONNECTING) {
                    onWaveActive = true
                    onWaveElapsedMs = 0f
                    triggerBounce(1.60f, 0f)
                } else {
                    triggerBounce(1.15f, 0f)
                }
            }
        }
        startPhysicsLoop()
    }

    fun setNightMode(enabled: Boolean) {
        if (nightMode != enabled) {
            nightMode = enabled
            applyColorFilterIfNeeded(force = true)
            rebuildGradients()
            invalidate()
        }
    }

    fun triggerBounce(strength: Float = 1.0f, shearDir: Float = 0f) {
        velY = (velY + 5.8f * strength).coerceIn(-9.5f, 9.5f)
        velX = (velX + shearDir * 2.5f).coerceIn(-9.5f, 9.5f)
        startPhysicsLoop()
    }

    fun triggerImpulse(impulse: Float) {
        val now = SystemClock.uptimeMillis()
        val boosted = if (now - lastTapMs <= 200L) impulse * 1.25f else impulse
        lastTapMs = now
        triggerBounce(strength = boosted * 4.0f, shearDir = 0f)
    }

    fun resumePhysicsLoop() {
        startPhysicsLoop()
    }

    private fun startPhysicsLoop() {
        if (!physicsRunning && isAttachedToWindow) {
            physicsRunning = true
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun stopPhysicsLoop() {
        if (physicsRunning) {
            physicsRunning = false
            Choreographer.getInstance().removeFrameCallback(this)
        }
    }

    private fun applyColorFilterIfNeeded(force: Boolean = false) {
        val pQuant = (powerLevel * 100f).toInt().coerceIn(0, 100)
        val key = pQuant + if (nightMode) 1000 else 0
        if (!force && key == lastFilterKey) return
        lastFilterKey = key

        // OFF (0f): saturation 0.25f, brightness 0.52f -> ON (1f): saturation 1.0f, brightness 1.0f
        val sat = 0.25f + 0.75f * powerLevel
        val bri = 0.52f + 0.48f * powerLevel

        dimMatrix.setSaturation(sat)
        val arr = dimMatrix.array
        arr[0] *= bri; arr[1] *= bri; arr[2] *= bri
        arr[5] *= bri; arr[6] *= bri; arr[7] *= bri
        arr[10] *= bri; arr[11] *= bri; arr[12] *= bri

        combinedMatrix.reset()
        combinedMatrix.postConcat(dimMatrix)
        if (nightMode) {
            combinedMatrix.postConcat(nightMatrix)
        }
        bitmapPaint.colorFilter = ColorMatrixColorFilter(combinedMatrix)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!physicsRunning) return
        val dt = if (lastFrameNanos == 0L) 0.016f
        else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
        lastFrameNanos = frameTimeNanos
        val dtMs = dt * 1000f

        // 1) Interpolate powerLevel over 340ms
        val powerDiff = targetPowerLevel - powerLevel
        if (abs(powerDiff) > 0.001f) {
            val step = dtMs / 340f
            powerLevel = if (abs(powerDiff) <= step) targetPowerLevel
            else powerLevel + (if (powerDiff > 0f) step else -step)
            applyColorFilterIfNeeded()
        } else {
            powerLevel = targetPowerLevel
        }

        // 2) 2-phase category swap transition (0~130ms out, 130ms bitmap swap, 130~500ms in)
        if (swapping) {
            swapElapsedMs += dtMs
            if (swapElapsedMs < 130f) {
                val t = (swapElapsedMs / 130f).coerceIn(0f, 1f)
                swapScale = 1.0f - 0.16f * t
                swapAlpha = ((1f - t) * 255f).toInt().coerceIn(0, 255)
            } else {
                if (!swapBitmapSwapped) {
                    swapBitmapSwapped = true
                    pendingCategory?.let {
                        currentCategory = it
                        loadBitmap(it)
                    }
                    pendingCategory = null
                    triggerBounce(1.55f, shearDir = 0.35f)
                }
                val t = ((swapElapsedMs - 130f) / 370f).coerceIn(0f, 1f)
                val eased = 1f - (1f - t) * (1f - t)
                swapScale = 0.84f + 0.16f * eased
                swapAlpha = (eased * 255f).toInt().coerceIn(0, 255)
                if (t >= 1f) {
                    swapping = false
                    swapScale = 1.0f
                    swapAlpha = 255
                }
            }
        }

        // 3) Scan pulse ring (1.1s cycle) & ON energy wave ring (480ms one-shot)
        if (connectionState == ConnectionState.CONNECTING) {
            scanRingPhase += dt / 1.1f
            if (scanRingPhase >= 1f) scanRingPhase -= 1f
        }
        if (onWaveActive) {
            onWaveElapsedMs += dtMs
            if (onWaveElapsedMs >= 480f) {
                onWaveActive = false
                onWaveElapsedMs = 0f
            }
        }

        // 4) Continuous breathing: stops when OFF (powerLevel ~ 0), 1.0s pulse when SCANNING, 3.4s when ON
        if (connectionState == ConnectionState.CONNECTING) {
            breathPhase += dt * ((2.0 * PI) / 1.0).toFloat()
            if (breathPhase > (2.0 * PI).toFloat()) breathPhase -= (2.0 * PI).toFloat()
            breathY = sin(breathPhase) * 0.055f
        } else if (powerLevel > 0.02f) {
            breathPhase += dt * ((2.0 * PI) / 3.4).toFloat()
            if (breathPhase > (2.0 * PI).toFloat()) breathPhase -= (2.0 * PI).toFloat()
            breathY = sin(breathPhase) * 0.018f * powerLevel
        } else {
            breathY = 0f
        }

        // 5) 2-axis underdamped spring physics
        if (!isDragging) {
            val accelY = -stiffness * posY - damping * velY
            velY = (velY + accelY * dt).coerceIn(-9.5f, 9.5f)
            posY += velY * dt

            val accelX = -stiffness * posX - damping * velX
            velX = (velX + accelX * dt).coerceIn(-9.5f, 9.5f)
            posX += velX * dt

            if (abs(posY) < 0.001f && abs(velY) < 0.005f) {
                posY = 0f
                velY = 0f
            }
            if (abs(posX) < 0.001f && abs(velX) < 0.005f) {
                posX = 0f
                velX = 0f
            }
        }

        updateMeshVertices()
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (drawSize <= 0f) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val now = SystemClock.uptimeMillis()
                val mult = if (now - lastTapMs <= 200L) 1.25f else 1.0f
                lastTapMs = now

                downX = event.x
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(true)

                val centerX = drawLeft + drawSize * 0.5f
                val touchOffsetX = ((event.x - centerX) / (drawSize * 0.5f)).coerceIn(-1f, 1f)
                velY = (velY - 4.8f * mult).coerceIn(-9.5f, 9.5f)
                velX = (velX + touchOffsetX * 3.8f * mult).coerceIn(-9.5f, 9.5f)

                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                startPhysicsLoop()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                posX = (dx / drawSize * 1.4f).coerceIn(-0.45f, 0.45f)
                posY = -0.08f
                velX = 0f
                updateMeshVertices()
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val now = SystemClock.uptimeMillis()
                val mult = if (now - lastTapMs <= 200L) 1.25f else 1.0f
                lastTapMs = now

                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                velY = (velY + 6.8f * mult).coerceIn(-9.5f, 9.5f)
                startPhysicsLoop()
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    performClick()
                }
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
        startPhysicsLoop()
    }

    override fun onDetachedFromWindow() {
        stopPhysicsLoop()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        drawSize = minOf(w * 0.90f, h * 0.94f).coerceAtLeast(16f)
        drawLeft = (w - drawSize) * 0.5f
        drawTop = (h - drawSize) * 0.46f
        rebuildGradients()
        updateMeshVertices()
    }

    private fun rebuildGradients() {
        if (drawSize <= 0f) return
        val cx = width * 0.5f
        val cy = drawTop + drawSize * 0.48f
        if (nightMode) {
            haloPaint.shader = RadialGradient(
                cx, cy, drawSize * 0.54f,
                intArrayOf(Color.argb(96, 96, 168, 255), Color.argb(0, 96, 168, 255)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            haloPaint.shader = RadialGradient(
                cx, cy, drawSize * 0.50f,
                intArrayOf(Color.argb(64, 62, 145, 255), Color.argb(0, 62, 145, 255)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        // Pre-allocated unit RadialGradient centered at (0, 0) with radius 1f; stretched via Canvas transform in onDraw()
        shadowPaint.shader = RadialGradient(
            0f, 0f, 1f,
            shadowColors,
            shadowStops,
            Shader.TileMode.CLAMP
        )
    }

    private fun updateMeshVertices() {
        if (drawSize <= 0f) return
        val baseStateScale = 0.90f + 0.10f * powerLevel
        val totalBaseScale = baseStateScale * swapScale
        val scaleY = ((1f + (posY + breathY) * 0.24f) * totalBaseScale).coerceIn(0.68f, 1.32f)
        val scaleX = ((1f / sqrt((1f + (posY + breathY) * 0.24f).coerceIn(0.74f, 1.28f).toDouble()).toFloat()) * totalBaseScale)
            .coerceIn(0.76f, 1.24f)
        val shearPx = posX * drawSize * 0.15f

        val pivotY = drawTop + drawSize * 0.83f
        val pivotX = drawLeft + drawSize * 0.5f

        var idx = 0
        for (r in 0..meshRows) {
            val vFrac = r.toFloat() / meshRows
            val baseY = drawTop + drawSize * vFrac
            val rowWeight = rowWeights[r]
            val effectiveScaleY = 1f + (scaleY - 1f) * rowWeight
            val effectiveScaleX = 1f + (scaleX - 1f) * rowWeight
            val rowShear = rowWeight * shearPx

            for (c in 0..meshCols) {
                val uFrac = c.toFloat() / meshCols
                val baseX = drawLeft + drawSize * uFrac
                verts[idx++] = pivotX + (baseX - pivotX) * effectiveScaleX + rowShear
                verts[idx++] = pivotY + (baseY - pivotY) * effectiveScaleY
            }
        }
    }

    private fun loadBitmap(category: Category) {
        currentBitmap = BitmapFactory.decodeResource(resources, category.resId)
        updateMeshVertices()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = currentBitmap ?: return
        if (drawSize <= 0f) return

        val scx = drawLeft + drawSize * 0.5f
        val scy = drawTop + drawSize * 0.815f

        // Halo glow scaled by powerLevel (0% when OFF -> 100% when ON)
        val haloAlpha = (powerLevel * 255f).toInt().coerceIn(0, 255)
        if (haloAlpha > 2 && haloPaint.shader != null) {
            haloPaint.alpha = haloAlpha
            canvas.drawCircle(width * 0.5f, drawTop + drawSize * 0.48f, drawSize * 0.54f, haloPaint)
        }

        // Tightly aligned soft floor contact shadow (RadialGradient #8A000000 -> #00000000)
        val jellyY = (1f + (posY + breathY) * 0.24f).coerceIn(0.74f, 1.28f)
        val widthFactor = (1f / sqrt(jellyY.toDouble()).toFloat()).coerceIn(0.84f, 1.22f)
        val stateWidthFactor = 0.90f + 0.10f * powerLevel
        val halfW = drawSize * 0.36f * widthFactor * stateWidthFactor * swapScale
        val halfH = drawSize * 0.058f * stateWidthFactor
        val save = canvas.save()
        canvas.translate(scx, scy)
        canvas.scale(halfW, halfH)
        canvas.drawCircle(0f, 0f, 1f, shadowPaint)
        canvas.restoreToCount(save)

        // SCANNING repeating cyan pulse oval ring from pedestal center
        if (connectionState == ConnectionState.CONNECTING) {
            val t = scanRingPhase
            val eased = 1f - (1f - t) * (1f - t)
            val rx = drawSize * (0.20f + 0.36f * eased)
            val ry = drawSize * (0.045f + 0.085f * eased)
            ringRect.set(scx - rx, scy - ry, scx + rx, scy + ry)
            scanRingPaint.alpha = ((1f - t) * 210f).toInt().coerceIn(0, 210)
            canvas.drawOval(ringRect, scanRingPaint)
        }

        // ON 1-shot energy wave oval ring (480ms)
        if (onWaveActive) {
            val t = (onWaveElapsedMs / 480f).coerceIn(0f, 1f)
            val eased = 1f - (1f - t) * (1f - t)
            val rx = drawSize * (0.22f + 0.42f * eased)
            val ry = drawSize * (0.05f + 0.10f * eased)
            ringRect.set(scx - rx, scy - ry, scx + rx, scy + ry)
            onWavePaint.alpha = ((1f - t) * 235f).toInt().coerceIn(0, 235)
            canvas.drawOval(ringRect, onWavePaint)
        }

        // 4x4 mesh jelly diorama with swap alpha
        bitmapPaint.alpha = swapAlpha
        canvas.drawBitmapMesh(bmp, meshCols, meshRows, verts, 0, null, 0, bitmapPaint)
    }

    companion object {
        fun resolveCategory(ssid: String?, customHomeSsids: Set<String>): Category {
            val clean = ssid?.trim()?.removeSurrounding("\"") ?: return Category.CITY
            if (clean.isEmpty()) return Category.CITY
            if (customHomeSsids.contains(clean)) return Category.HOME

            val lower = clean.lowercase()
            return when {
                lower.contains("ktx") || lower.contains("srt") || lower.contains("korail") ||
                    lower.contains("철도") || lower.contains("열차") -> Category.RAIL
                lower.contains("airport") || lower.contains("icn") || lower.contains("gmp") ||
                    lower.contains("인천공항") || lower.contains("김포공항") || lower.contains("공항") -> Category.AIRPORT
                lower.contains("bus") || lower.contains("버스") || lower.contains("휴게소") ||
                    lower.contains("고속") -> Category.BUS
                lower.contains("starbucks") || lower.contains("kt_starbucks") || lower.contains("ediya") ||
                    lower.contains("emart24") || lower.contains("스타벅스") || lower.contains("이디야") ||
                    lower.contains("이마트24") || lower.contains("카페") || lower.contains("cafe") -> Category.CAFE
                else -> Category.CITY
            }
        }
    }
}
