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
import android.util.AttributeSet
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Interactive 3D diorama view using Canvas.drawBitmapMesh (4x4 grid) with:
 * - Fixed lower pedestal (Row 3~4, pivotY ~ 88%)
 * - Weighted jelly elasticity on upper rows (Row 0~2)
 * - Volume preservation (scaleX * scaleY ~ 1.0)
 * - Inverse-linked floor contact elliptical shadow
 * - Single state machine (OFF / CONNECTING / ON) + single Choreographer physics loop
 * - Rapid tap interrupt support (<= 200ms impulse accumulation)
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

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowRect = RectF()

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

    // Single physics loop state (spring-damper for jelly impulse)
    private var pos = 0f
    private var vel = 0f
    private var lastFrameNanos = 0L
    private var physicsRunning = false
    private var lastTapMs = 0L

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
            triggerImpulse(0.22f)
        }
    }

    fun setConnectionState(state: ConnectionState) {
        if (connectionState != state) {
            connectionState = state
            when (state) {
                ConnectionState.OFF -> triggerImpulse(-0.10f)
                ConnectionState.CONNECTING -> triggerImpulse(0.18f)
                ConnectionState.ON -> triggerImpulse(0.28f)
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

    fun triggerImpulse(impulse: Float) {
        // Accumulate impulse so rapid taps (<= 200ms) interrupt smoothly
        val now = android.os.SystemClock.uptimeMillis()
        val boosted = if (now - lastTapMs <= 200L) impulse * 1.15f else impulse
        lastTapMs = now
        vel = (vel + boosted * 9.5f).coerceIn(-4.2f, 4.2f)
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

        val stiffness = 135f
        val damping = 12.5f
        val accel = -stiffness * pos - damping * vel
        vel += accel * dt
        pos += vel * dt

        updateMeshVertices(pos)
        invalidate()

        if (abs(pos) < 0.002f && abs(vel) < 0.015f) {
            pos = 0f
            vel = 0f
            updateMeshVertices(0f)
            stopPhysicsLoop()
            invalidate()
        } else {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            triggerImpulse(0.24f)
            return true
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        stopPhysicsLoop()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        drawSize = (minOf(w, h) * 0.88f).coerceAtLeast(16f)
        drawLeft = (w - drawSize) * 0.5f
        drawTop = (h - drawSize) * 0.44f
        rebuildGradients()
        updateMeshVertices(pos)
    }

    private fun rebuildGradients() {
        if (drawSize <= 0f) return
        val cx = width * 0.5f
        val cy = drawTop + drawSize * 0.48f
        if (nightMode) {
            haloPaint.shader = RadialGradient(
                cx, cy, drawSize * 0.56f,
                intArrayOf(Color.argb(92, 96, 168, 255), Color.argb(0, 96, 168, 255)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            shadowPaint.color = Color.argb(120, 4, 10, 24)
        } else {
            haloPaint.shader = null
            shadowPaint.color = Color.argb(46, 26, 40, 66)
        }
    }

    private fun updateMeshVertices(squash: Float) {
        if (drawSize <= 0f) return
        val clamped = squash.coerceIn(-0.18f, 0.18f)
        // Volume preservation: scaleX * scaleY ~ 1.0
        val scaleY = 1f - clamped
        val scaleX = 1f / scaleY
        val pivotY = drawTop + drawSize * 0.88f
        val pivotX = drawLeft + drawSize * 0.5f

        var idx = 0
        for (r in 0..meshRows) {
            val vFrac = r.toFloat() / meshRows
            val baseY = drawTop + drawSize * vFrac
            // Fixed lower pedestal (Row 3~4), weighted jelly elasticity on upper rows (Row 0~2)
            val rowWeight = when (r) {
                0 -> 1.00f
                1 -> 0.72f
                2 -> 0.36f
                else -> 0.0f
            }
            val effectiveScaleY = 1f + (scaleY - 1f) * rowWeight
            val effectiveScaleX = 1f + (scaleX - 1f) * rowWeight

            for (c in 0..meshCols) {
                val uFrac = c.toFloat() / meshCols
                val baseX = drawLeft + drawSize * uFrac
                verts[idx++] = pivotX + (baseX - pivotX) * effectiveScaleX
                verts[idx++] = pivotY + (baseY - pivotY) * effectiveScaleY
            }
        }
    }

    private fun loadBitmap(category: Category) {
        currentBitmap = BitmapFactory.decodeResource(resources, category.resId)
        updateMeshVertices(pos)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = currentBitmap ?: return
        if (drawSize <= 0f) return

        // Night cool-blue halo
        if (nightMode && haloPaint.shader != null) {
            canvas.drawCircle(width * 0.5f, drawTop + drawSize * 0.48f, drawSize * 0.56f, haloPaint)
        }

        // Inverse-linked elliptical floor contact shadow
        val shadowScale = (1f + pos * 0.65f).coerceIn(0.75f, 1.25f)
        val halfW = drawSize * 0.34f * shadowScale
        val halfH = drawSize * 0.055f * (1f / shadowScale)
        val scx = drawLeft + drawSize * 0.5f
        val scy = drawTop + drawSize * 0.89f
        shadowRect.set(scx - halfW, scy - halfH, scx + halfW, scy + halfH)
        canvas.drawOval(shadowRect, shadowPaint)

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
