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
 * - Underdamped 2-axis spring physics (stiffness = 220f, damping = 5.4f, damping ratio ~0.18)
 * - Direct touch squish, real-time drag shear, elastic rebound, and <= 200ms rapid tap boost (1.25x)
 * - Continuous micro-breathing (3.4s period) and scanning elastic pulse (1.1s period)
 * - Fixed wooden pedestal anchor (pivotY = drawTop + drawSize * 0.83f)
 * - Tightly aligned RadialGradient floor contact shadow (#8A000000 -> #00000000)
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
    private val shadowRect = RectF()
    private val shadowColors = intArrayOf(0x8A000000.toInt(), 0x00000000)
    private val shadowStops = floatArrayOf(0f, 1f)

    private val nightColorFilter: ColorMatrixColorFilter by lazy {
        val cm = ColorMatrix(
            floatArrayOf(
                0.76f, 0f, 0f, 0f, -8f,
                0f, 0.84f, 0f, 0f, -4f,
                0f, 0f, 1.06f, 0f, 14f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        ColorMatrixColorFilter(cm)
    }

    private var currentCategory: Category = Category.CITY
    private var currentBitmap: Bitmap? = null
    private var connectionState: ConnectionState = ConnectionState.OFF
    private var nightMode: Boolean = false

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
        loadBitmap(currentCategory)
    }

    fun setCategory(category: Category) {
        if (currentCategory != category) {
            currentCategory = category
            loadBitmap(category)
            triggerBounce(1.05f, 0f)
        }
    }

    fun setConnectionState(state: ConnectionState) {
        if (connectionState != state) {
            connectionState = state
            when (state) {
                ConnectionState.OFF -> triggerBounce(-0.35f, 0f)
                ConnectionState.CONNECTING -> triggerBounce(0.75f, 0.15f)
                ConnectionState.ON -> triggerBounce(1.15f, 0f)
            }
        }
    }

    fun setNightMode(enabled: Boolean) {
        if (nightMode != enabled) {
            nightMode = enabled
            bitmapPaint.colorFilter = if (enabled) nightColorFilter else null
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

    override fun doFrame(frameTimeNanos: Long) {
        if (!physicsRunning) return
        val dt = if (lastFrameNanos == 0L) 0.016f
        else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
        lastFrameNanos = frameTimeNanos

        // Continuous breathing (3.4s) or scanning elastic pulse (1.1s)
        val isScanning = connectionState == ConnectionState.CONNECTING
        val period = if (isScanning) 1.1f else 3.4f
        val amp = if (isScanning) 0.055f else 0.018f
        breathPhase += dt * ((2.0 * PI) / period).toFloat()
        if (breathPhase > (2.0 * PI).toFloat()) {
            breathPhase -= (2.0 * PI).toFloat()
        }
        breathY = sin(breathPhase) * amp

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
                intArrayOf(Color.argb(88, 96, 168, 255), Color.argb(0, 96, 168, 255)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            haloPaint.shader = null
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
        val scaleY = (1f + (posY + breathY) * 0.24f).coerceIn(0.74f, 1.28f)
        val scaleX = (1f / sqrt(scaleY.toDouble()).toFloat()).coerceIn(0.84f, 1.22f)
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

        // Night cool-blue ambient halo
        if (nightMode && haloPaint.shader != null) {
            canvas.drawCircle(width * 0.5f, drawTop + drawSize * 0.48f, drawSize * 0.54f, haloPaint)
        }

        // Tightly aligned soft floor contact shadow (RadialGradient #8A000000 -> #00000000)
        // Width inversely linked to current scaleY
        val scaleY = (1f + (posY + breathY) * 0.24f).coerceIn(0.74f, 1.28f)
        val widthFactor = (1f / sqrt(scaleY.toDouble()).toFloat()).coerceIn(0.84f, 1.22f)
        val halfW = drawSize * 0.36f * widthFactor
        val halfH = drawSize * 0.058f
        val scx = drawLeft + drawSize * 0.5f
        val scy = drawTop + drawSize * 0.815f

        val save = canvas.save()
        canvas.translate(scx, scy)
        canvas.scale(halfW, halfH)
        canvas.drawCircle(0f, 0f, 1f, shadowPaint)
        canvas.restoreToCount(save)

        // 4x4 mesh jelly diorama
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
