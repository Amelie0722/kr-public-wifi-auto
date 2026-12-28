package com.krwifi.auto

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Settings S2 glassmorphism bottom sheet (pure Android View/Drawable, zero AndroidX).
 * Contains 3 core actions:
 * 1) 1-tap designation/removal of current connected Wi-Fi as '내 Wi-Fi(집)' (diorama_home)
 * 2) '공공 Wi-Fi 27곳 관리 · 상세 설정' button to open full detail settings
 * 3) '앱 상태 점검 복사' button to copy developer diagnostics
 */
class GlassSettingsSheet(
    context: Context,
    private val onThemeChanged: (Set<String>) -> Unit,
    private val onOpenDetails: () -> Unit = {},
    private val onCopyDiagnostics: () -> Unit = {},
    private val onCloseRequested: () -> Unit = {}
) : LinearLayout(context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val headerTitleView: TextView
    private val closeBtn: TextView
    private val subtitleView: TextView
    private val toggleHomeButton: TextView
    private val manageDetailsButton: TextView
    private val copyDiagButton: TextView
    private val mediumFont = resources.getFont(R.font.pretendard_medium)
    private val boldFont = resources.getFont(R.font.pretendard_bold)

    private var activeSsid: String? = null
    private var nightMode: Boolean = true
    private var managedCount: Int = 27

    init {
        orientation = VERTICAL
        isClickable = true
        isFocusable = true
        val pad = dp(20)
        setPadding(pad, dp(16), pad, dp(22))

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerTitleView = TextView(context).apply {
            text = "빠른 설정"
            textSize = 18f
            typeface = boldFont
        }
        closeBtn = TextView(context).apply {
            text = "닫기"
            textSize = 13f
            typeface = boldFont
            gravity = Gravity.CENTER
            minimumHeight = dp(36)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onCloseRequested()
            }
        }
        headerRow.addView(headerTitleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(closeBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        subtitleView = TextView(context).apply {
            text = "현재 연결된 Wi-Fi를 집 테마로 지정할 수 있어요"
            textSize = 13f
            typeface = mediumFont
            setPadding(0, dp(6), 0, dp(14))
        }

        toggleHomeButton = TextView(context).apply {
            textSize = 14f
            typeface = boldFont
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                toggleCurrentSsidHome()
            }
        }

        manageDetailsButton = TextView(context).apply {
            text = "공공 Wi-Fi 27곳 관리 · 상세 설정"
            textSize = 14f
            typeface = boldFont
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onOpenDetails()
            }
        }

        copyDiagButton = TextView(context).apply {
            text = "앱 상태 점검 복사"
            textSize = 14f
            typeface = boldFont
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onCopyDiagnostics()
            }
        }

        addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(subtitleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(toggleHomeButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })
        addView(manageDetailsButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })
        addView(copyDiagButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        applyVisuals()
        refreshButtonState()
    }

    fun setCurrentSsid(ssid: String?) {
        activeSsid = ssid?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() }
        refreshButtonState()
    }

    fun setManagedCount(count: Int) {
        if (count > 0 && managedCount != count) {
            managedCount = count
            manageDetailsButton.text = "공공 Wi-Fi ${managedCount}곳 관리 · 상세 설정"
        }
    }

    fun setNightMode(enabled: Boolean) {
        if (nightMode != enabled) {
            nightMode = enabled
            applyVisuals()
            refreshButtonState()
        }
    }

    fun getHomeSsids(): Set<String> {
        return prefs.getStringSet(KEY_HOME_SSIDS, emptySet())?.toSet() ?: emptySet()
    }

    private fun toggleCurrentSsidHome() {
        val ssid = activeSsid ?: return
        val updated = getHomeSsids().toMutableSet()
        if (!updated.remove(ssid)) {
            updated.add(ssid)
        }
        prefs.edit().putStringSet(KEY_HOME_SSIDS, updated).apply()
        refreshButtonState()
        onThemeChanged(updated)
    }

    private fun refreshButtonState() {
        val ssid = activeSsid
        if (ssid == null) {
            subtitleView.text = "Wi-Fi에 연결되면 내 Wi-Fi(집) 테마로 지정할 수 있어요"
            toggleHomeButton.text = "연결된 Wi-Fi 없음"
            toggleHomeButton.isEnabled = false
            toggleHomeButton.alpha = 0.50f
            return
        }
        val isHome = getHomeSsids().contains(ssid)
        subtitleView.text = if (isHome) {
            "$ssid · 내 Wi-Fi(집) 테마 적용 중"
        } else {
            "연결됨: $ssid"
        }
        toggleHomeButton.text = if (isHome) "내 Wi-Fi(집) 지정 해제" else "내 Wi-Fi(집)로 지정"
        toggleHomeButton.isEnabled = true
        toggleHomeButton.alpha = 1f
    }

    private fun applyVisuals() {
        val topR = dp(24).toFloat()
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(topR, topR, topR, topR, 0f, 0f, 0f, 0f)
            setColor(if (nightMode) 0xD9121A2A.toInt() else 0xE6F4F7FC.toInt())
            setStroke(
                dp(1).coerceAtLeast(1),
                if (nightMode) 0x3DFFFFFF else 0x80FFFFFF.toInt()
            )
        }

        headerTitleView.setTextColor(if (nightMode) Color.WHITE else Color.rgb(22, 30, 46))
        subtitleView.setTextColor(if (nightMode) 0xCCF0F5FF.toInt() else Color.rgb(80, 94, 116))

        closeBtn.setTextColor(if (nightMode) 0xFFD0DCEB.toInt() else Color.rgb(70, 82, 102))
        closeBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(if (nightMode) 0x26FFFFFF else 0x1A182640)
        }

        toggleHomeButton.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(if (nightMode) 0xFF3E91FF.toInt() else 0xFF1E7BFF.toInt())
        }
        toggleHomeButton.setTextColor(Color.WHITE)

        val secondaryBgColor = if (nightMode) 0x1FFFFFFF else 0x14182640
        val secondaryStrokeColor = if (nightMode) 0x2EFFFFFF else 0x24182640
        val secondaryTextColor = if (nightMode) Color.WHITE else Color.rgb(22, 30, 46)

        manageDetailsButton.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(secondaryBgColor)
            setStroke(dp(1).coerceAtLeast(1), secondaryStrokeColor)
        }
        manageDetailsButton.setTextColor(secondaryTextColor)

        copyDiagButton.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(secondaryBgColor)
            setStroke(dp(1).coerceAtLeast(1), secondaryStrokeColor)
        }
        copyDiagButton.setTextColor(secondaryTextColor)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        const val PREFS_NAME = "krwifi_v1_theme"
        const val KEY_HOME_SSIDS = "home_ssids"
    }
}
