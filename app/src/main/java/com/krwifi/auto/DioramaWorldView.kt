package com.krwifi.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.util.LruCache
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Interactive 2-layer 3D diorama view using Canvas.drawBitmapMesh (4x4 grid) on Base
 * and physically synchronized Actor layers for AIRPORT, BUS, and RAIL:
 * - Underdamped 2-axis spring physics (stiffness = 220f, damping = 5.4f)
 * - Direct touch squish, real-time drag shear, elastic rebound, and <= 200ms rapid tap boost (1.25x)
 * - 2-phase category swap transition (0~130ms shrink/fade -> bitmap swap -> 130~500ms pop/bounce)
 * - Synchronized Base <-> Actor transform (posY, posX, breathY, swapScale, swapAlpha) when parked/swapping
 * - 2-layer gyro parallax: Base 0.45x (max +/-5dp), cruising Actor 1.0x (max +/-11dp)
 * - Time-of-day color temperature tinting (0=morning, 1=day, 2=evening, 3=night)
 * - 550ms easeOutCubic state motion transitions for all 6 dioramas with corrected axes
 * - Zero object allocations inside onDraw()
 */
class DioramaWorldView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), Choreographer.FrameCallback {

    enum class Category(val baseResId: Int, val actorResId: Int?, val label: String) {
        CITY(R.drawable.diorama_city, null, "공공·도서관"),
        BUS(R.drawable.base_bus, R.drawable.actor_bus, "버스·휴게소"),
        CAFE(R.drawable.diorama_cafe, null, "카페·편의점"),
        RAIL(R.drawable.base_rail, R.drawable.actor_rail, "KTX·철도"),
        AIRPORT(R.drawable.base_airport, R.drawable.actor_airport, "공항"),
        HOME(R.drawable.diorama_home, null, "내 Wi-Fi")
    }

    enum class ConnectionState { OFF, CONNECTING, ON }

    private val density = resources.displayMetrics.density
    private val maxBaseParallaxPx = 5f * density
    private val maxActorParallaxPx = 11f * density

    private val meshCols = 4
    private val meshRows = 4
    private val vertCount = (meshCols + 1) * (meshRows + 1)
    private val verts = FloatArray(vertCount * 2)
    private val rowWeights = floatArrayOf(1.00f, 0.86f, 0.46f, 0.12f, 0.00f)

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val actorPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fxPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val scanRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF38BDF8.toInt()
    }
    private val onWavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF3E91FF.toInt()
    }

    private val ringRect = RectF()
    private val actorDestRect = RectF()
    private val propDestRect = RectF()
    private val shadowColors = intArrayOf(0x8A000000.toInt(), 0x00000000)
    private val busContactShadowColors = intArrayOf(0x75000000.toInt(), 0x00000000)
    private val shadowStops = floatArrayOf(0f, 1f)
    private val busShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val propPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    // Pre-allocated ColorMatrices (reused, 0 allocations in onDraw)
    private val dimMatrix = ColorMatrix()
    private val tempMatrix = ColorMatrix()
    private val combinedMatrix = ColorMatrix()
    private var lastFilterKey = -1

    // Memory guard: keep at most 6 decoded bitmaps (lazy-loaded 768/512/384px assets)
    private val bitmapCache = LruCache<Int, Bitmap>(6)

    private var currentCategory: Category = Category.CITY
    private var pendingCategory: Category? = null
    private var currentBaseBitmap: Bitmap? = null
    private var currentActorBitmap: Bitmap? = null
    private var connectionState: ConnectionState = ConnectionState.OFF
    private var portalWaiting: Boolean = false
    private var nightMode: Boolean = false
    private var timeSlot: Int = 1 // 0=morning, 1=day, 2=evening, 3=night
    private var speedFactor: Float = 1.0f

    // Parallax inputs (raw px from sensor, clamped per layer)
    private var rawParallaxX = 0f
    private var rawParallaxY = 0f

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

    // Dedicated ON cruise scene transition: 0f = parked diorama, 1f = ON cruise stage (600ms easeOutCubic)
    private var cruiseProgress = 0f
    private var cruiseFrom = 0f
    private var cruiseTo = 0f
    private var cruiseElapsedMs = CRUISE_TRANSITION_MS

    // 550ms easeOutCubic actor motion transition (0=OFF, 1=SCAN/PORTAL, 2=ON)
    private var motionBlend = 0f
    private var motionFromOffX = 0f
    private var motionFromOffY = 0f
    private var motionFromRot = 0f
    private var motionFromScale = 1f
    private var motionToOffX = 0f
    private var motionToOffY = 0f
    private var motionToRot = 0f
    private var motionToScale = 1f
    private var motionElapsedMs = MOTION_TRANSITION_MS
    private var motionTimeSec = 0f
    private var lastMotionTargetKey = -1

    // 2-axis underdamped spring physics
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

    // Cached current mesh scale for Actor synchronization
    private var currentMeshScaleX = 1f
    private var currentMeshScaleY = 1f
    private var currentShearPx = 0f

    // Pre-allocated seeds for clouds/wind/building slots (zero allocation in onDraw)
    private val cloudSeeds = floatArrayOf(0.05f, 0.38f, 0.72f, 0.22f, 0.64f)
    private val cloudOffsetsY = floatArrayOf(-0.20f, -0.10f, -0.26f, 0.14f, 0.08f)
    private val cloudScales = floatArrayOf(0.28f, 0.24f, 0.31f, 0.22f, 0.25f)
    private val cloudAlphas = intArrayOf(195, 182, 218, 138, 118) // back 3: 180~220, front 2: 110~150
    private val railWindOffsets = floatArrayOf(-0.10f, -0.02f, 0.06f)

    init {
        scanRingPaint.strokeWidth = (2.2f * density).coerceAtLeast(2f)
        onWavePaint.strokeWidth = (3.0f * density).coerceAtLeast(2.5f)
        fxStrokePaint.strokeWidth = (2.2f * density).coerceAtLeast(2f)
        loadBitmaps(currentCategory)
        syncMotionTarget(immediate = true)
        applyColorFilterIfNeeded(force = true)
    }

    fun setCategory(category: Category) {
        val target = if (swapping) pendingCategory else currentCategory
        if (target == category) return
        pendingCategory = category
        swapping = true
        swapElapsedMs = 0f
        swapBitmapSwapped = false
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
        syncMotionTarget(immediate = false)
        startPhysicsLoop()
    }

    fun setPortalWaiting(waiting: Boolean) {
        if (portalWaiting == waiting) return
        portalWaiting = waiting
        syncMotionTarget(immediate = false)
        invalidate()
    }

    fun setSpeedFactor(factor: Float) {
        speedFactor = factor.coerceIn(0.75f, 1.25f)
    }

    fun setParallaxOffset(pxX: Float, pxY: Float) {
        rawParallaxX = pxX
        rawParallaxY = pxY
        if (!physicsRunning) invalidate()
    }

    /**
     * 0=morning (cool sky tint), 1=day (neutral), 2=evening (amber tint), 3=night (cool blue + enhanced glow)
     */
    fun setTimeSlot(slot: Int) {
        val clamped = slot.coerceIn(0, 3)
        if (timeSlot != clamped) {
            timeSlot = clamped
            nightMode = clamped == 3
            applyColorFilterIfNeeded(force = true)
            rebuildGradients()
            invalidate()
        }
    }

    fun setNightMode(enabled: Boolean) {
        if (nightMode != enabled) {
            nightMode = enabled
            if (enabled) timeSlot = 3 else if (timeSlot == 3) timeSlot = 1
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

    private fun effectiveStateBucket(): Int {
        return when {
            portalWaiting && connectionState != ConnectionState.OFF -> 1
            connectionState == ConnectionState.CONNECTING -> 1
            connectionState == ConnectionState.ON -> 2
            else -> 0
        }
    }

    private fun syncMotionTarget(immediate: Boolean) {
        val cat = currentCategory
        val bucket = effectiveStateBucket()
        val targetKey = cat.ordinal * 10 + bucket
        if (!immediate && targetKey == lastMotionTargetKey) return

        // Current interpolated pose becomes starting point
        val curT = (motionElapsedMs / MOTION_TRANSITION_MS).coerceIn(0f, 1f)
        val curEased = easeOutCubic(curT)
        val curOffX = lerp(motionFromOffX, motionToOffX, curEased)
        val curOffY = lerp(motionFromOffY, motionToOffY, curEased)
        val curRot = lerp(motionFromRot, motionToRot, curEased)
        val curScale = lerp(motionFromScale, motionToScale, curEased)

        var toOffX = 0f
        var toOffY = 0f
        var toRot = 0f
        var toScale = 1f

        when (cat) {
            Category.AIRPORT -> when (bucket) {
                0 -> { toOffX = 0.165f; toOffY = 0.088f; toRot = 0f; toScale = 1.0f }
                1 -> { toOffX = 0.09f; toOffY = 0.075f; toRot = 0f; toScale = 1.02f }
                else -> { toOffX = 0.04f; toOffY = -0.13f; toRot = 11f; toScale = 1.04f }
            }
            Category.BUS -> when (bucket) {
                0 -> { toOffX = 0.155f; toOffY = 0.055f; toRot = 0f; toScale = 1.0f }
                1 -> { toOffX = 0.155f; toOffY = 0.055f; toRot = 0f; toScale = 1.0f }
                else -> { toOffX = 0.155f; toOffY = 0.055f; toRot = 0f; toScale = 1.0f }
            }
            Category.RAIL -> when (bucket) {
                0 -> { toOffX = -0.185f; toOffY = 0.118f; toRot = 0f; toScale = 1.0f }
                1 -> { toOffX = -0.185f; toOffY = 0.118f; toRot = 0f; toScale = 1.0f }
                else -> { toOffX = -0.185f; toOffY = 0.118f; toRot = 0f; toScale = 1.0f }
            }
            else -> {
                toOffX = 0f; toOffY = 0f; toRot = 0f; toScale = 1.0f
            }
        }

        val isCruiseCat = cat == Category.AIRPORT || cat == Category.RAIL || cat == Category.BUS
        val newCruiseTo = if (isCruiseCat && bucket == 2) 1f else 0f
        if (immediate) {
            cruiseFrom = newCruiseTo
            cruiseTo = newCruiseTo
            cruiseProgress = newCruiseTo
            cruiseElapsedMs = CRUISE_TRANSITION_MS
        } else if (newCruiseTo != cruiseTo) {
            cruiseFrom = cruiseProgress
            cruiseTo = newCruiseTo
            cruiseElapsedMs = 0f
        }

        if (immediate) {
            motionFromOffX = toOffX; motionToOffX = toOffX
            motionFromOffY = toOffY; motionToOffY = toOffY
            motionFromRot = toRot; motionToRot = toRot
            motionFromScale = toScale; motionToScale = toScale
            motionElapsedMs = MOTION_TRANSITION_MS
        } else {
            motionFromOffX = curOffX; motionToOffX = toOffX
            motionFromOffY = curOffY; motionToOffY = toOffY
            motionFromRot = curRot; motionToRot = toRot
            motionFromScale = curScale; motionToScale = toScale
            motionElapsedMs = 0f
        }
        lastMotionTargetKey = targetKey
    }

    private fun applyColorFilterIfNeeded(force: Boolean = false) {
        val pQuant = (powerLevel * 100f).toInt().coerceIn(0, 100)
        val key = pQuant + timeSlot * 1000
        if (!force && key == lastFilterKey) return
        lastFilterKey = key

        val sat = 0.25f + 0.75f * powerLevel
        val bri = 0.52f + 0.48f * powerLevel

        dimMatrix.setSaturation(sat)
        val arr = dimMatrix.array
        arr[0] *= bri; arr[1] *= bri; arr[2] *= bri
        arr[5] *= bri; arr[6] *= bri; arr[7] *= bri
        arr[10] *= bri; arr[11] *= bri; arr[12] *= bri

        val (rMul, gMul, bMul, bOff) = when (timeSlot) {
            0 -> floatArrayOf(0.96f, 1.00f, 1.05f, 0f)   // Morning cool crisp
            2 -> floatArrayOf(1.07f, 0.98f, 0.89f, 0f)   // Evening warm amber
            3 -> floatArrayOf(0.86f, 0.93f, 1.08f, 6f)   // Night cool blue
            else -> floatArrayOf(1.00f, 1.00f, 1.00f, 0f) // Day neutral
        }
        tempMatrix.reset()
        val tArr = tempMatrix.array
        tArr[0] = rMul; tArr[6] = gMul; tArr[12] = bMul; tArr[14] = bOff

        combinedMatrix.reset()
        combinedMatrix.postConcat(dimMatrix)
        combinedMatrix.postConcat(tempMatrix)
        val filter = ColorMatrixColorFilter(combinedMatrix)
        bitmapPaint.colorFilter = filter
        actorPaint.colorFilter = filter
        propPaint.colorFilter = filter
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!physicsRunning) return
        val dt = if (lastFrameNanos == 0L) 0.016f
        else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
        lastFrameNanos = frameTimeNanos
        val dtMs = dt * 1000f
        motionTimeSec += dt * speedFactor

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

        // 2) 550ms easeOutCubic actor pose transition + 600ms easeOutCubic cruise scene transition
        if (motionElapsedMs < MOTION_TRANSITION_MS) {
            motionElapsedMs = (motionElapsedMs + dtMs).coerceAtMost(MOTION_TRANSITION_MS)
        }
        motionBlend = easeOutCubic((motionElapsedMs / MOTION_TRANSITION_MS).coerceIn(0f, 1f))

        if (cruiseElapsedMs < CRUISE_TRANSITION_MS) {
            cruiseElapsedMs = (cruiseElapsedMs + dtMs).coerceAtMost(CRUISE_TRANSITION_MS)
        }
        cruiseProgress = lerp(cruiseFrom, cruiseTo, easeOutCubic((cruiseElapsedMs / CRUISE_TRANSITION_MS).coerceIn(0f, 1f)))

        // 3) 2-phase category swap transition (0~130ms out, 130ms bitmap swap, 130~500ms in)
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
                        loadBitmaps(it)
                        syncMotionTarget(immediate = true)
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

        // 4) Scan pulse ring (1.1s cycle) & ON energy wave ring (480ms one-shot)
        if (connectionState == ConnectionState.CONNECTING || portalWaiting) {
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

        // 5) Continuous breathing (OFF=0, SCAN/PORTAL=1.0s, ON=3.4s)
        if (connectionState == ConnectionState.CONNECTING || portalWaiting) {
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

        // 6) 2-axis underdamped spring physics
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
        drawSize = minOf(w * 0.96f, h * 0.95f).coerceAtLeast(16f)
        drawLeft = (w - drawSize) * 0.5f
        drawTop = (h - drawSize) * 0.50f
        rebuildGradients()
        updateMeshVertices()
    }

    private fun rebuildGradients() {
        if (drawSize <= 0f) return
        val cx = width * 0.5f
        val cy = drawTop + drawSize * 0.50f
        if (nightMode) {
            haloPaint.shader = RadialGradient(
                cx, cy, drawSize * 0.56f,
                intArrayOf(Color.argb(104, 96, 168, 255), Color.argb(0, 96, 168, 255)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            haloPaint.shader = RadialGradient(
                cx, cy, drawSize * 0.52f,
                intArrayOf(Color.argb(72, 62, 145, 255), Color.argb(0, 62, 145, 255)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        shadowPaint.shader = RadialGradient(
            0f, 0f, 1f,
            shadowColors,
            shadowStops,
            Shader.TileMode.CLAMP
        )
    }

    private fun updateMeshVertices() {
        if (drawSize <= 0f) return
        val baseStateScale = 0.92f + 0.08f * powerLevel
        val totalBaseScale = baseStateScale * swapScale
        val jellyFactor = (1f + (posY + breathY) * 0.24f).coerceIn(0.74f, 1.28f)
        val scaleY = (jellyFactor * totalBaseScale).coerceIn(0.68f, 1.32f)
        val scaleX = ((1f / sqrt(jellyFactor.toDouble()).toFloat()) * totalBaseScale)
            .coerceIn(0.76f, 1.24f)
        val shearPx = posX * drawSize * 0.15f

        currentMeshScaleX = scaleX
        currentMeshScaleY = scaleY
        currentShearPx = shearPx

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

    private fun decodeCachedBitmap(resId: Int): Bitmap? {
        bitmapCache.get(resId)?.let {
            if (!it.isRecycled) return it
        }
        val decoded = BitmapFactory.decodeResource(resources, resId) ?: return null
        bitmapCache.put(resId, decoded)
        return decoded
    }

    private fun loadBitmaps(category: Category) {
        currentBaseBitmap = decodeCachedBitmap(category.baseResId)
        currentActorBitmap = category.actorResId?.let { decodeCachedBitmap(it) }
        updateMeshVertices()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val baseBmp = currentBaseBitmap ?: return
        if (drawSize <= 0f) return

        val baseParX = (rawParallaxX * 0.45f).coerceIn(-maxBaseParallaxPx, maxBaseParallaxPx)
        val baseParY = (rawParallaxY * 0.45f).coerceIn(-maxBaseParallaxPx, maxBaseParallaxPx)
        val actorParX = rawParallaxX.coerceIn(-maxActorParallaxPx, maxActorParallaxPx)
        val actorParY = rawParallaxY.coerceIn(-maxActorParallaxPx, maxActorParallaxPx)

        val scx = drawLeft + drawSize * 0.5f + baseParX
        val scy = drawTop + drawSize * 0.815f + baseParY

        val isCruiseCategory = currentCategory == Category.AIRPORT ||
            currentCategory == Category.RAIL ||
            currentCategory == Category.BUS
        val cp = if (isCruiseCategory) cruiseProgress else 0f

        // 1) Halo glow behind diorama
        val haloAlpha = (powerLevel * 255f).toInt().coerceIn(0, 255)
        if (haloAlpha > 2 && haloPaint.shader != null) {
            haloPaint.alpha = haloAlpha
            canvas.drawCircle(width * 0.5f + baseParX * 0.5f, drawTop + drawSize * 0.50f + baseParY * 0.5f, drawSize * 0.54f, haloPaint)
        }

        // 2) Floor contact shadow (fade out during dedicated cruise scenes)
        val shadowAlphaFactor = (1f - cp).coerceIn(0f, 1f)
        if (shadowAlphaFactor > 0.02f) {
            val jellyY = (1f + (posY + breathY) * 0.24f).coerceIn(0.74f, 1.28f)
            val widthFactor = (1f / sqrt(jellyY.toDouble()).toFloat()).coerceIn(0.84f, 1.22f)
            val stateWidthFactor = 0.91f + 0.09f * powerLevel
            val halfW = drawSize * 0.36f * widthFactor * stateWidthFactor * swapScale
            val halfH = drawSize * 0.056f * stateWidthFactor
            shadowPaint.alpha = (shadowAlphaFactor * 255f).toInt().coerceIn(0, 255)
            val saveShadow = canvas.save()
            canvas.translate(scx, scy)
            canvas.scale(halfW, halfH)
            canvas.drawCircle(0f, 0f, 1f, shadowPaint)
            canvas.restoreToCount(saveShadow)
        }

        // 3) SCANNING / PORTAL pulse oval ring
        if (connectionState == ConnectionState.CONNECTING || portalWaiting) {
            val t = scanRingPhase
            val eased = 1f - (1f - t) * (1f - t)
            val rx = drawSize * (0.20f + 0.36f * eased)
            val ry = drawSize * (0.045f + 0.085f * eased)
            ringRect.set(scx - rx, scy - ry, scx + rx, scy + ry)
            scanRingPaint.color = if (portalWaiting) 0xFFFACC15.toInt() else 0xFF38BDF8.toInt()
            scanRingPaint.alpha = ((1f - t) * 210f).toInt().coerceIn(0, 210)
            canvas.drawOval(ringRect, scanRingPaint)
        }

        // 4) ON 1-shot energy wave oval ring (480ms)
        if (onWaveActive) {
            val t = (onWaveElapsedMs / 480f).coerceIn(0f, 1f)
            val eased = 1f - (1f - t) * (1f - t)
            val rx = drawSize * (0.22f + 0.42f * eased)
            val ry = drawSize * (0.05f + 0.10f * eased)
            ringRect.set(scx - rx, scy - ry, scx + rx, scy + ry)
            onWavePaint.alpha = ((1f - t) * 235f).toInt().coerceIn(0, 235)
            canvas.drawOval(ringRect, onWavePaint)
        }

        // 5) Base 4x4 mesh diorama (slides out smoothly when entering dedicated ON cruise scene)
        val baseExitAlpha = (swapAlpha * (1f - cp)).toInt().coerceIn(0, 255)
        if (baseExitAlpha > 2) {
            val exitDx: Float
            val exitDy: Float
            when (currentCategory) {
                Category.AIRPORT -> { exitDx = cp * drawSize * 0.48f; exitDy = cp * drawSize * 0.32f }   // bottom-right exit
                Category.RAIL -> { exitDx = -cp * drawSize * 0.48f; exitDy = -cp * drawSize * 0.28f }    // top-left exit
                Category.BUS -> { exitDx = cp * drawSize * 0.48f; exitDy = -cp * drawSize * 0.28f }      // top-right exit
                else -> { exitDx = 0f; exitDy = 0f }
            }
            val saveBase = canvas.save()
            canvas.translate(baseParX + exitDx, baseParY + exitDy)
            bitmapPaint.alpha = baseExitAlpha
            canvas.drawBitmapMesh(baseBmp, meshCols, meshRows, verts, 0, null, 0, bitmapPaint)
            canvas.restoreToCount(saveBase)
        }

        // 6) Category-specific overlays and synchronized Actor / dedicated ON cruise stage
        val bucket = effectiveStateBucket()
        val nightBoost = if (nightMode) 1.38f else 1.0f
        val saveActors = canvas.save()
        canvas.translate(baseParX, baseParY)
        when (currentCategory) {
            Category.AIRPORT -> drawAirportScene(canvas, bucket, cp, nightBoost, baseParX, baseParY, actorParX, actorParY)
            Category.BUS -> drawBusScene(canvas, bucket, cp)
            Category.RAIL -> drawRailScene(canvas, bucket, cp)
            Category.CITY -> if (bucket == 2) drawCityFx(canvas)
            Category.CAFE, Category.HOME -> Unit // Pure 768px 3D diorama (no yellow ovals, no steam lines)
        }
        canvas.restoreToCount(saveActors)
    }

    private fun edgeFade(p: Float, margin: Float): Float {
        return when {
            p < margin -> (p / margin).coerceIn(0f, 1f)
            p > 1f - margin -> ((1f - p) / margin).coerceIn(0f, 1f)
            else -> 1f
        }
    }

    private fun drawAirportScene(
        canvas: Canvas,
        bucket: Int,
        cp: Float,
        nightBoost: Float,
        baseParX: Float,
        baseParY: Float,
        actorParX: Float,
        actorParY: Float
    ) {
        val actor = currentActorBitmap ?: return
        val s = drawSize
        val cx = drawLeft + s * 0.5f
        val cy = drawTop + s * 0.5f

        val cloudBmp = if (cp > 0.02f) decodeCachedBitmap(R.drawable.prop_cloud) else null
        // Flowing 3D clouds: lower-left -> upper-right (+ux, -uy)
        val cloudUx = 0.866f
        val cloudUy = -0.500f
        if (cloudBmp != null) {
            // Back 3 clouds (alpha 180~220)
            for (i in 0 until 3) {
                val p = (motionTimeSec * (0.14f + i * 0.02f) + cloudSeeds[i]) % 1f
                val fade = edgeFade(p, 0.20f)
                val dist = (p - 0.5f) * s * 1.18f
                val px = cx + dist * cloudUx
                val py = cy + dist * cloudUy + cloudOffsetsY[i] * s
                val cw = s * cloudScales[i]
                val ch = cw * (cloudBmp.height.toFloat() / cloudBmp.width.toFloat())
                propPaint.alpha = (cloudAlphas[i] * fade * cp * (swapAlpha / 255f)).toInt().coerceIn(0, 225)
                propDestRect.set(px - cw * 0.5f, py - ch * 0.5f, px + cw * 0.5f, py + ch * 0.5f)
                canvas.drawBitmap(cloudBmp, null, propDestRect, propPaint)
            }
        }

        // Parked pose (OFF/SCAN/PORTAL) -> centered cruising pose (ON)
        val parkedX = cx + lerp(motionFromOffX, motionToOffX, motionBlend) * s + currentShearPx * 0.45f
        val parkedY = cy + lerp(motionFromOffY, motionToOffY, motionBlend) * s
        val vibPx = if (bucket == 1) sin(motionTimeSec * 48f) * (0.9f * density) else 0f

        val cruiseHover = sin(motionTimeSec * (2.0 * PI / 2.6).toFloat()) * (9f * density)
        val extraParX = (actorParX - baseParX) * cp
        val extraParY = (actorParY - baseParY) * cp
        val cruiseX = cx + extraParX
        val cruiseY = cy - s * 0.02f + cruiseHover + extraParY

        val ax = lerp(parkedX + vibPx, cruiseX, cp)
        val ay = lerp(parkedY, cruiseY, cp)
        val rot = lerp(0f, 6f, cp) // +6 deg clockwise around lower-left nose
        val actorW = s * lerp(0.38f, 0.66f, cp) * (if (cp > 0.5f) swapScale else currentMeshScaleX)
        val actorH = actorW * (actor.height.toFloat() / actor.width.toFloat()) *
            (if (cp > 0.5f) 1f else (currentMeshScaleY / currentMeshScaleX.coerceAtLeast(0.5f)))

        val save = canvas.save()
        canvas.translate(ax, ay)
        canvas.rotate(rot)
        actorDestRect.set(-actorW * 0.5f, -actorH * 0.5f, actorW * 0.5f, actorH * 0.5f)
        actorPaint.alpha = swapAlpha
        canvas.drawBitmap(actor, null, actorDestRect, actorPaint)

        // Wingtip / beacon blink (0.7s cycle) while scanning or portal waiting
        if (bucket == 1) {
            val blink = if (((motionTimeSec / 0.7f) % 1f) < 0.5f) 1f else 0.15f
            val col = if (portalWaiting) Color.rgb(250, 204, 21) else Color.rgb(56, 189, 248)
            fxPaint.color = Color.argb((blink * 195f * nightBoost).toInt().coerceIn(0, 245), Color.red(col), Color.green(col), Color.blue(col))
            canvas.drawCircle(-actorW * 0.34f, actorH * 0.12f, 4.5f * density, fxPaint)
            canvas.drawCircle(actorW * 0.28f, -actorH * 0.08f, 3.8f * density, fxPaint)
        }
        canvas.restoreToCount(save)

        // Front 2 clouds (alpha 110~150)
        if (cloudBmp != null) {
            for (i in 3 until 5) {
                val p = (motionTimeSec * (0.20f + (i - 3) * 0.03f) + cloudSeeds[i]) % 1f
                val fade = edgeFade(p, 0.20f)
                val dist = (p - 0.5f) * s * 1.24f
                val px = cx + dist * cloudUx
                val py = cy + dist * cloudUy + cloudOffsetsY[i] * s
                val cw = s * cloudScales[i]
                val ch = cw * (cloudBmp.height.toFloat() / cloudBmp.width.toFloat())
                propPaint.alpha = (cloudAlphas[i] * fade * cp * (swapAlpha / 255f)).toInt().coerceIn(0, 165)
                propDestRect.set(px - cw * 0.5f, py - ch * 0.5f, px + cw * 0.5f, py + ch * 0.5f)
                canvas.drawBitmap(cloudBmp, null, propDestRect, propPaint)
            }
        }
    }

    private fun drawRailScene(canvas: Canvas, bucket: Int, cp: Float) {
        val actor = currentActorBitmap ?: return
        val s = drawSize
        val cx = drawLeft + s * 0.5f
        val cy = drawTop + s * 0.5f

        // 1) Scrolling isometric steel rail track (measured unit vector: 0.9100, 0.4146)
        if (cp > 0.02f) {
            val trackBmp = decodeCachedBitmap(R.drawable.track_rail)
            if (trackBmp != null) {
                val scrollSpan = s * 0.86f
                val tileW = s * 1.02f
                val tileH = tileW * (trackBmp.height.toFloat() / trackBmp.width.toFloat())
                val baseP = (motionTimeSec * 0.52f) % 1f
                for (slot in 0 until 2) {
                    val p = (baseP + slot * 0.5f) % 1f
                    val fade = edgeFade(p, 0.14f)
                    // Move lower-right -> upper-left (-ux, -uy)
                    val offset = (0.5f - p) * scrollSpan
                    val tx = cx + offset * RAIL_UX
                    val ty = cy + offset * RAIL_UY
                    propPaint.alpha = (255f * fade * cp * (swapAlpha / 255f)).toInt().coerceIn(0, 255)
                    propDestRect.set(tx - tileW * 0.5f, ty - tileH * 0.5f, tx + tileW * 0.5f, ty + tileH * 0.5f)
                    canvas.drawBitmap(trackBmp, null, propDestRect, propPaint)
                }
            }
        }

        // 2) KTX actor parked on lower platform track -> centered on scrolling track with 12Hz micro-vibration
        val parkedX = cx + lerp(motionFromOffX, motionToOffX, motionBlend) * s + currentShearPx * 0.45f
        val parkedY = cy + lerp(motionFromOffY, motionToOffY, motionBlend) * s
        val scanVib = if (bucket == 1) sin(motionTimeSec * 42f) * (0.8f * density) else 0f
        val cruiseVib = sin(motionTimeSec * (2.0 * PI * 12.0).toFloat()) * (0.8f * density)

        val ax = lerp(parkedX + scanVib, cx, cp)
        val ay = lerp(parkedY, cy + cruiseVib, cp)
        val actorW = s * lerp(0.48f, 0.58f, cp) * (if (cp > 0.5f) swapScale else currentMeshScaleX)
        val actorH = actorW * (actor.height.toFloat() / actor.width.toFloat()) *
            (if (cp > 0.5f) 1f else (currentMeshScaleY / currentMeshScaleX.coerceAtLeast(0.5f)))

        val save = canvas.save()
        canvas.translate(ax, ay)
        actorDestRect.set(-actorW * 0.5f, -actorH * 0.5f, actorW * 0.5f, actorH * 0.5f)
        actorPaint.alpha = swapAlpha
        canvas.drawBitmap(actor, null, actorDestRect, actorPaint)
        canvas.restoreToCount(save)

        // 3) 3 subtle wind lines (alpha 50) parallel to measured rail axis
        if (cp > 0.15f) {
            fxStrokePaint.strokeWidth = (1.6f * density).coerceAtLeast(1.4f)
            val lineLen = s * 0.11f
            for (i in railWindOffsets.indices) {
                val p = (motionTimeSec * 1.15f + i * 0.33f) % 1f
                val fade = edgeFade(p, 0.20f)
                val dist = (0.5f - p) * s * 0.72f
                val lx = cx + dist * RAIL_UX
                val ly = cy + dist * RAIL_UY + railWindOffsets[i] * s
                fxStrokePaint.color = Color.argb((50f * fade * cp).toInt().coerceIn(0, 55), 224, 242, 254)
                canvas.drawLine(lx, ly, lx + lineLen * RAIL_UX, ly + lineLen * RAIL_UY, fxStrokePaint)
            }
        }
    }

    private fun drawBusScene(canvas: Canvas, bucket: Int, cp: Float) {
        val actor = currentActorBitmap ?: return
        val s = drawSize
        val cx = drawLeft + s * 0.5f
        val cy = drawTop + s * 0.5f

        // Z-Order [1]: Scrolling isometric road_bus.webp (measured unit vector: 0.8478, -0.5303)
        if (cp > 0.02f) {
            val roadBmp = decodeCachedBitmap(R.drawable.road_bus)
            if (roadBmp != null) {
                val scrollSpan = s * 0.88f
                val tileW = s * 1.02f
                val tileH = tileW * (roadBmp.height.toFloat() / roadBmp.width.toFloat())
                val baseP = (motionTimeSec * 0.44f) % 1f
                for (slot in 0 until 2) {
                    val p = (baseP + slot * 0.5f) % 1f
                    val fade = edgeFade(p, 0.14f)
                    // Move lower-left -> upper-right (+ux, -uy -> here road unit is already (+0.8478, -0.5303))
                    val offset = (p - 0.5f) * scrollSpan
                    val rx = cx + offset * BUS_UX
                    val ry = cy + offset * BUS_UY
                    propPaint.alpha = (255f * fade * cp * (swapAlpha / 255f)).toInt().coerceIn(0, 255)
                    propDestRect.set(rx - tileW * 0.5f, ry - tileH * 0.5f, rx + tileW * 0.5f, ry + tileH * 0.5f)
                    canvas.drawBitmap(roadBmp, null, propDestRect, propPaint)
                }
            }

            // Z-Order [2]: 3 building slots scrolling behind the sidewalk line (+ux, -uy), 22% smooth fade
            val bldgA = decodeCachedBitmap(R.drawable.prop_bus_building_a)
            val bldgB = decodeCachedBitmap(R.drawable.prop_bus_building_b)
            if (bldgA != null && bldgB != null) {
                val baseP = (motionTimeSec * 0.28f) % 1f
                val span = s * 1.02f
                for (slot in 0 until 3) {
                    val p = (baseP + slot / 3f) % 1f
                    val fade = edgeFade(p, 0.22f)
                    val offset = (p - 0.5f) * span
                    // Offset slightly behind (upper-left of) the road centerline onto the sidewalk edge
                    val bx = cx - s * 0.08f + offset * BUS_UX
                    val by = cy - s * 0.20f + offset * BUS_UY
                    val bmp = if (slot % 2 == 0) bldgA else bldgB
                    val bw = s * (if (slot % 2 == 0) 0.34f else 0.32f)
                    val bh = bw * (bmp.height.toFloat() / bmp.width.toFloat())
                    propPaint.alpha = (255f * fade * cp * (swapAlpha / 255f)).toInt().coerceIn(0, 255)
                    propDestRect.set(bx - bw * 0.5f, by - bh * 0.5f, bx + bw * 0.5f, by + bh * 0.5f)
                    canvas.drawBitmap(bmp, null, propDestRect, propPaint)
                }
            }
        }

        // Parked pose -> centered cruising bus pose with 5Hz +/-1.8dp suspension bounce
        val parkedX = cx + lerp(motionFromOffX, motionToOffX, motionBlend) * s + currentShearPx * 0.45f
        val parkedY = cy + lerp(motionFromOffY, motionToOffY, motionBlend) * s
        val idleVibPx = if (bucket == 1) sin(motionTimeSec * (2.0 * PI * 14.0).toFloat()) * (1.2f * density) else 0f
        val bouncePx = sin(motionTimeSec * (2.0 * PI * 5.0).toFloat()) * (1.8f * density)
        val pitchDeg = if (cp > 0.1f) sin(motionTimeSec * (2.0 * PI * 5.0).toFloat() + 0.5f) * 1.1f * cp else 0f

        val ax = lerp(parkedX, cx, cp)
        val ay = lerp(parkedY + idleVibPx, cy + s * 0.02f + bouncePx, cp)
        val actorW = s * lerp(0.37f, 0.48f, cp) * (if (cp > 0.5f) swapScale else currentMeshScaleX)
        val actorH = actorW * (actor.height.toFloat() / actor.width.toFloat()) *
            (if (cp > 0.5f) 1f else (currentMeshScaleY / currentMeshScaleX.coerceAtLeast(0.5f)))

        // Z-Order [3]: Grounded bus contact shadow (RadialGradient #75000000 -> #00000000)
        if (cp > 0.02f && busShadowPaint.shader != null) {
            busShadowPaint.alpha = (255f * cp * (swapAlpha / 255f)).toInt().coerceIn(0, 255)
            val saveBS = canvas.save()
            canvas.translate(ax, ay + actorH * 0.25f)
            canvas.rotate(-32f)
            canvas.scale(actorW * 0.54f, actorH * 0.14f)
            canvas.drawCircle(0f, 0f, 1f, busShadowPaint)
            canvas.restoreToCount(saveBS)
        }

        // Z-Order [4]: actor_bus.webp (clean 3D actor)
        val save = canvas.save()
        canvas.translate(ax, ay)
        canvas.rotate(pitchDeg)
        actorDestRect.set(-actorW * 0.5f, -actorH * 0.5f, actorW * 0.5f, actorH * 0.5f)
        actorPaint.alpha = swapAlpha
        canvas.drawBitmap(actor, null, actorDestRect, actorPaint)
        canvas.restoreToCount(save)
    }

    private fun drawCityFx(canvas: Canvas) {
        val s = drawSize
        val cx = drawLeft + s * 0.5f
        val cy = drawTop + s * 0.5f
        // Subtle 2 concentric cyan Wi-Fi signal arcs above building (alpha max 65, zero yellow ovals)
        fxStrokePaint.strokeWidth = (2.2f * density).coerceAtLeast(1.8f)
        val wx = cx
        val wy = cy - s * 0.20f
        for (i in 0 until 2) {
            val p = ((motionTimeSec / 1.8f) + i * 0.48f) % 1f
            val r = s * (0.05f + 0.105f * p)
            val wa = ((1f - p) * 65f * powerLevel).toInt().coerceIn(0, 65)
            fxStrokePaint.color = Color.argb(wa, 56, 189, 248)
            ringRect.set(wx - r, wy - r, wx + r, wy + r)
            canvas.drawArc(ringRect, -135f, 90f, false, fxStrokePaint)
        }
    }

    private fun easeOutCubic(t: Float): Float {
        val inv = 1f - t
        return 1f - inv * inv * inv
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    companion object {
        private const val MOTION_TRANSITION_MS = 550f
        private const val CRUISE_TRANSITION_MS = 600f

        // Measured isometric unit vectors from track_rail.webp and road_bus.webp
        private const val RAIL_UX = 0.9100f
        private const val RAIL_UY = 0.4146f
        private const val BUS_UX = 0.8478f
        private const val BUS_UY = -0.5303f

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
