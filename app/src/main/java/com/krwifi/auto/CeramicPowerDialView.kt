package com.krwifi.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View

/**
 * Ceramic-textured circular power dial (Home C design).
 * Displays OFF / CONNECTING / ON states and toggles on single tap.
 * Zero object allocations inside onDraw().
 */
class CeramicPowerDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class DialState { OFF, CONNECTING, ON }

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val arcRect = RectF()
    private val iconRect = RectF()

    private val boldFont: Typeface = resources.getFont(R.font.pretendard_bold)

    var state: DialState = DialState.OFF
        set(value) {
            if (field != value) {
                field = value
                updateColors()
                invalidate()
            }
        }

    var isNightMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                rebuildShader()
                updateColors()
                invalidate()
            }
        }

    private var cx = 0f
    private var cy = 0f
    private var radius = 0f
    private var stateLabel: String = "OFF"

    init {
        isClickable = true
        isFocusable = true
        labelPaint.typeface = boldFont
        updateColors()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cx = w * 0.5f
        cy = h * 0.5f
        radius = (minOf(w, h) * 0.42f).coerceAtLeast(16f)
        rimPaint.strokeWidth = radius * 0.085f
        iconPaint.strokeWidth = radius * 0.075f
        labelPaint.textSize = radius * 0.24f

        val inset = radius * 0.94f
        arcRect.set(cx - inset, cy - inset, cx + inset, cy + inset)
        val iconR = radius * 0.26f
        val iconCy = cy - radius * 0.14f
        iconRect.set(cx - iconR, iconCy - iconR, cx + iconR, iconCy + iconR)

        rebuildShader()
        updateColors()
    }

    private fun rebuildShader() {
        if (radius <= 0f) return
        val topColor = if (isNightMode) Color.rgb(42, 54, 78) else Color.rgb(252, 253, 255)
        val botColor = if (isNightMode) Color.rgb(22, 30, 48) else Color.rgb(222, 228, 238)
        bodyPaint.shader = RadialGradient(
            cx - radius * 0.24f,
            cy - radius * 0.28f,
            radius * 1.45f,
            intArrayOf(topColor, botColor),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        shadowPaint.color = if (isNightMode) Color.argb(110, 4, 8, 18) else Color.argb(46, 26, 38, 62)
    }

    private fun updateColors() {
        when (state) {
            DialState.OFF -> {
                val c = if (isNightMode) Color.rgb(142, 158, 186) else Color.rgb(108, 118, 134)
                rimPaint.color = if (isNightMode) Color.argb(95, 130, 148, 182) else Color.argb(80, 120, 132, 150)
                iconPaint.color = c
                labelPaint.color = c
                stateLabel = "OFF"
            }
            DialState.CONNECTING -> {
                val c = Color.rgb(245, 166, 35)
                rimPaint.color = c
                iconPaint.color = c
                labelPaint.color = c
                stateLabel = "연결 중"
            }
            DialState.ON -> {
                val c = Color.rgb(34, 156, 255)
                rimPaint.color = c
                iconPaint.color = c
                labelPaint.color = c
                stateLabel = "ON"
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (radius <= 0f) return

        // Soft ceramic drop shadow
        canvas.drawCircle(cx, cy + radius * 0.09f, radius * 0.99f, shadowPaint)
        // Ceramic dial body
        canvas.drawCircle(cx, cy, radius, bodyPaint)
        // Outer state ring
        canvas.drawArc(arcRect, -90f, 360f, false, rimPaint)

        // Power glyph (open circle + vertical stem)
        val iconCy = cy - radius * 0.14f
        val iconR = radius * 0.26f
        canvas.drawArc(iconRect, -55f, 290f, false, iconPaint)
        canvas.drawLine(cx, iconCy - iconR * 1.15f, cx, iconCy - iconR * 0.18f, iconPaint)

        // State text
        canvas.drawText(stateLabel, cx, cy + radius * 0.48f, labelPaint)
    }
}
