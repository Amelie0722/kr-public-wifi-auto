package com.krwifi.auto

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Settings S2 glassmorphism bottom sheet (pure Android View/Drawable).
 * Allows 1-tap designation/removal of the currently connected SSID as 'My Wi-Fi (diorama_home)'.
 */
class GlassSettingsSheet(
    context: Context,
    private val onThemeChanged: (Set<String>) -> Unit
) : LinearLayout(context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val titleView: TextView
    private val subtitleView: TextView
    private val toggleHomeButton: Button
    private val mediumFont = resources.getFont(R.font.pretendard_medium)
    private val boldFont = resources.getFont(R.font.pretendard_bold)

    private var activeSsid: String? = null
    private var nightMode: Boolean = false

    init {
        orientation = VERTICAL
        val pad = dp(18)
        setPadding(pad, dp(14), pad, dp(18))

        titleView = TextView(context).apply {
            text = "내 Wi-Fi 테마"
            textSize = 15f
            typeface = boldFont
        }
        subtitleView = TextView(context).apply {
            text = "현재 연결된 Wi-Fi를 집 테마로 지정할 수 있어요"
            textSize = 12.5f
            typeface = mediumFont
            setPadding(0, dp(4), 0, dp(12))
        }
        toggleHomeButton = Button(context).apply {
            isAllCaps = false
            textSize = 13.5f
            typeface = boldFont
            minHeight = dp(44)
            setOnClickListener { toggleCurrentSsidHome() }
        }

        addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(subtitleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(toggleHomeButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })

        applyVisuals()
        refreshButtonState()
    }

    fun setCurrentSsid(ssid: String?) {
        activeSsid = ssid?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() }
        refreshButtonState()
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
            subtitleView.text = "Wi-Fi에 연결되면 내 Wi-Fi(diorama_home)로 지정할 수 있어요"
            toggleHomeButton.text = "연결된 Wi-Fi 없음"
            toggleHomeButton.isEnabled = false
            toggleHomeButton.alpha = 0.55f
            return
        }
        val isHome = getHomeSsids().contains(ssid)
        subtitleView.text = if (isHome) {
            "$ssid · 내 Wi-Fi 테마 적용 중"
        } else {
            "연결됨: $ssid"
        }
        toggleHomeButton.text = if (isHome) "내 Wi-Fi 테마 해제" else "내 Wi-Fi(집)로 지정"
        toggleHomeButton.isEnabled = true
        toggleHomeButton.alpha = 1f
    }

    private fun applyVisuals() {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(
                dp(24).toFloat(), dp(24).toFloat(),
                dp(24).toFloat(), dp(24).toFloat(),
                0f, 0f, 0f, 0f
            )
            setColor(if (nightMode) Color.argb(198, 18, 28, 48) else Color.argb(214, 250, 252, 255))
            setStroke(dp(1), if (nightMode) Color.argb(80, 148, 178, 232) else Color.argb(110, 255, 255, 255))
        }
        background = bg

        titleView.setTextColor(if (nightMode) Color.WHITE else Color.rgb(22, 30, 46))
        subtitleView.setTextColor(if (nightMode) Color.argb(200, 206, 220, 244) else Color.rgb(86, 98, 118))

        val btnBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(if (nightMode) Color.rgb(52, 134, 244) else Color.rgb(28, 118, 242))
        }
        toggleHomeButton.background = btnBg
        toggleHomeButton.setTextColor(Color.WHITE)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        const val PREFS_NAME = "krwifi_v1_theme"
        const val KEY_HOME_SSIDS = "home_ssids"
    }
}
