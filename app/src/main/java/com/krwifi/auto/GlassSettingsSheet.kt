package com.krwifi.auto

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * Unified single-sheet S2 glassmorphism settings (pure Android View/Drawable, zero AndroidX).
 * Anti bleed-through surface: #EE141B29 card fill, top 1dp #38FFFFFF border, 24dp top corners.
 * Contains all 6 sections inside a ScrollView (capped at 78% screen height):
 * 1) Header ("설정" + "닫기")
 * 2) 내 Wi-Fi 테마 card (current SSID + 1-tap toggle)
 * 3) "6종 디오라마 · 시간 · 상태 미리보기" button
 * 4) 자동 연결 ("비밀번호 없는 Wi-Fi 포함" switch + "제외 설정 초기화")
 * 5) 목록 및 권한 ("최신 Wi-Fi 목록 다시 받기" + "권한 확인 및 허용" + "공공 Wi-Fi 27곳 목록 열기")
 * 6) 연결 안내 & 진단 (Galaxy 3-line guide + "앱 상태 점검 복사")
 */
class GlassSettingsSheet(
    context: Context,
    private val onThemeChanged: (Set<String>) -> Unit,
    private val onOpenPreview: () -> Unit = {},
    private val onIncludeOpenChanged: (Boolean) -> Unit = {},
    private val onResetExclusions: () -> Unit = {},
    private val onRefreshProfiles: () -> Unit = {},
    private val onCheckPermissions: () -> Unit = {},
    private val onOpenWifiList: () -> Unit = {},
    private val onCopyDiagnostics: () -> Unit = {},
    private val onCloseRequested: () -> Unit = {}
) : LinearLayout(context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val mediumFont = resources.getFont(R.font.pretendard_medium)
    private val boldFont = resources.getFont(R.font.pretendard_bold)

    private val headerTitleView: TextView
    private val closeBtn: TextView
    private val scrollView: ScrollView
    private val bodyCol: LinearLayout

    private val themeSsidSubView: TextView
    private val toggleHomeButton: TextView
    private val openPreviewButton: TextView

    private val openWifiSwitch: Switch
    private var suppressSwitchEvent = false

    private val refreshListSubView: TextView
    private val openWifiListTitleView: TextView

    private var activeSsid: String? = null
    private var nightMode: Boolean = true
    private var managedCount: Int = 27
    private var dbMetaText: String = "최신 목록을 다시 받아 확인해요"

    init {
        orientation = VERTICAL
        isClickable = true
        isFocusable = true

        // 1) Header
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(20), dp(14), dp(16), dp(10))
        }
        headerTitleView = TextView(context).apply {
            text = "설정"
            textSize = 20f
            typeface = boldFont
            setTextColor(Color.WHITE)
        }
        closeBtn = TextView(context).apply {
            text = "닫기"
            textSize = 13f
            typeface = boldFont
            setTextColor(0xFFDCE6F5.toInt())
            gravity = Gravity.CENTER
            minimumHeight = dp(40)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = pillBg(0x28FFFFFF)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onCloseRequested()
            }
        }
        headerRow.addView(headerTitleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(closeBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        scrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        bodyCol = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(26))
        }

        // 2) 내 Wi-Fi 테마 카드
        bodyCol.addView(sectionLabel("내 Wi-Fi 테마"))
        val themeCard = cardContainer()
        themeSsidSubView = TextView(context).apply {
            text = "Wi-Fi에 연결되면 내 Wi-Fi(집) 테마로 지정할 수 있어요"
            textSize = 13f
            typeface = mediumFont
            setTextColor(0xFFC8D5E8.toInt())
        }
        toggleHomeButton = TextView(context).apply {
            textSize = 14f
            typeface = boldFont
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = roundedBg(0xFF3E91FF.toInt(), 16f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                toggleCurrentSsidHome()
            }
        }
        themeCard.addView(themeSsidSubView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })
        themeCard.addView(toggleHomeButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bodyCol.addView(themeCard, cardMargin())

        // 3) 화면 미리보기 진입 버튼
        openPreviewButton = TextView(context).apply {
            text = "6종 디오라마 · 시간 · 상태 미리보기"
            textSize = 14f
            typeface = boldFont
            setTextColor(0xFF7EC8FF.toInt())
            gravity = Gravity.CENTER
            minimumHeight = dp(50)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = roundedBg(0x243E91FF, 18f, 0x553E91FF)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onOpenPreview()
            }
        }
        bodyCol.addView(openPreviewButton, cardMargin())

        // 4) 자동 연결 섹션
        bodyCol.addView(sectionLabel("자동 연결"))
        val autoCard = cardContainer(padV = 0, padH = 0)
        val openRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val openTextCol = LinearLayout(context).apply { orientation = VERTICAL }
        openTextCol.addView(TextView(context).apply {
            text = "비밀번호 없는 Wi-Fi 포함"
            textSize = 15f
            typeface = boldFont
            setTextColor(Color.WHITE)
        })
        openTextCol.addView(TextView(context).apply {
            text = "끄면 암호화된 보안 Wi-Fi만 바로 연결해요"
            textSize = 12.5f
            typeface = mediumFont
            setTextColor(0xFF9FB0C8.toInt())
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        openRow.addView(openTextCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10) })

        openWifiSwitch = Switch(context).apply {
            styleSwitch(this)
            isChecked = true
            setOnCheckedChangeListener { btn, checked ->
                if (suppressSwitchEvent) return@setOnCheckedChangeListener
                btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onIncludeOpenChanged(checked)
            }
        }
        openRow.addView(openWifiSwitch)
        autoCard.addView(openRow)
        autoCard.addView(divider())
        autoCard.addView(listRow("제외 설정 초기화", "자동 연결에서 제외한 Wi-Fi를 다시 켭니다") {
            onResetExclusions()
        })
        bodyCol.addView(autoCard, cardMargin())

        // 5) 목록 및 권한 섹션
        bodyCol.addView(sectionLabel("목록 및 권한"))
        val listCard = cardContainer(padV = 0, padH = 0)
        refreshListSubView = TextView(context).apply {
            text = dbMetaText
            textSize = 12.5f
            typeface = mediumFont
            setTextColor(0xFF9FB0C8.toInt())
        }
        listCard.addView(listRowWithSubView("최신 Wi-Fi 목록 다시 받기", refreshListSubView) {
            onRefreshProfiles()
        })
        listCard.addView(divider())
        listCard.addView(listRow("권한 확인 및 허용", "근처 Wi-Fi 기기 · 위치(이름 표시) 권한 점검") {
            onCheckPermissions()
        })
        listCard.addView(divider())
        openWifiListTitleView = TextView(context).apply {
            text = "공공 Wi-Fi 27곳 목록 열기"
            textSize = 15f
            typeface = boldFont
            setTextColor(Color.WHITE)
        }
        listCard.addView(listRowWithTitleView(openWifiListTitleView, "개별 Wi-Fi 켜기/끄기 및 필터 보기") {
            onOpenWifiList()
        })
        bodyCol.addView(listCard, cardMargin())

        // 6) 연결 안내 & 진단 섹션
        bodyCol.addView(sectionLabel("연결 안내 & 진단"))
        val guideCard = cardContainer()
        guideCard.addView(TextView(context).apply {
            text = "공공 Wi-Fi 로그인 화면이 안 뜰 때 (Galaxy 설정)"
            textSize = 14f
            typeface = boldFont
            setTextColor(Color.WHITE)
        })
        guideCard.addView(TextView(context).apply {
            text = "1. 지능형 Wi-Fi > '모바일 데이터로 전환' 끄기\n2. 지능형 Wi-Fi > '더 나은 Wi-Fi로 전환' 끄기\n3. 기타 연결 설정 > '개인 DNS' 자동 유지"
            textSize = 12.5f
            typeface = mediumFont
            setTextColor(0xFFB5C4D8.toInt())
            setLineSpacing(0f, 1.35f)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
            bottomMargin = dp(14)
        })
        guideCard.addView(TextView(context).apply {
            text = "앱 상태 점검 복사"
            textSize = 14f
            typeface = boldFont
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = roundedBg(0x28FFFFFF, 16f, 0x38FFFFFF)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onCopyDiagnostics()
            }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bodyCol.addView(guideCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        scrollView.addView(bodyCol)
        addView(scrollView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        applySurfaceStyle()
        refreshButtonState()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxH = (resources.displayMetrics.heightPixels * 0.78f).toInt().coerceAtLeast(dp(360))
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val hSize = MeasureSpec.getSize(heightMeasureSpec)
        val cappedH = if (hMode == MeasureSpec.UNSPECIFIED) maxH else minOf(hSize, maxH)
        val cappedSpec = MeasureSpec.makeMeasureSpec(cappedH, MeasureSpec.AT_MOST)
        super.onMeasure(widthMeasureSpec, cappedSpec)
    }

    fun setCurrentSsid(ssid: String?) {
        activeSsid = ssid?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() }
        refreshButtonState()
    }

    fun setIncludeOpenWifi(includeOpen: Boolean) {
        suppressSwitchEvent = true
        openWifiSwitch.isChecked = includeOpen
        suppressSwitchEvent = false
    }

    fun setManagedCount(count: Int, versionLabel: String? = null) {
        if (count > 0) {
            managedCount = count
            openWifiListTitleView.text = "공공 Wi-Fi ${managedCount}곳 목록 열기"
        }
        if (!versionLabel.isNullOrBlank()) {
            dbMetaText = versionLabel
            refreshListSubView.text = versionLabel
        }
    }

    fun setNightMode(enabled: Boolean) {
        if (nightMode != enabled) {
            nightMode = enabled
            applySurfaceStyle()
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
            themeSsidSubView.text = "Wi-Fi에 연결되면 내 Wi-Fi(집) 테마로 지정할 수 있어요"
            toggleHomeButton.text = "연결된 Wi-Fi 없음"
            toggleHomeButton.isEnabled = false
            toggleHomeButton.alpha = 0.50f
            return
        }
        val isHome = getHomeSsids().contains(ssid)
        themeSsidSubView.text = if (isHome) {
            "$ssid · 내 Wi-Fi(집) 테마 적용 중"
        } else {
            "연결됨: $ssid"
        }
        toggleHomeButton.text = if (isHome) "내 Wi-Fi(집) 지정 해제" else "내 Wi-Fi(집)로 지정"
        toggleHomeButton.isEnabled = true
        toggleHomeButton.alpha = 1f
    }

    private fun applySurfaceStyle() {
        val topR = dp(24).toFloat()
        // High-opacity dark glass (#EE141B29) + top 1dp #38FFFFFF border prevents any text bleed-through
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(topR, topR, topR, topR, 0f, 0f, 0f, 0f)
            setColor(0xEE141B29.toInt())
            setStroke(dp(1).coerceAtLeast(1), 0x38FFFFFF)
        }
    }

    private fun sectionLabel(title: String): TextView = TextView(context).apply {
        text = title
        textSize = 12.5f
        typeface = boldFont
        setTextColor(0xFF8DA2BE.toInt())
        setPadding(dp(6), dp(2), dp(6), dp(8))
    }

    private fun cardContainer(padV: Int = 16, padH: Int = 16): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
        background = roundedBg(0xFF1C2536.toInt(), 20f, 0x22FFFFFF)
    }

    private fun cardMargin(): LayoutParams = LayoutParams(
        LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(14) }

    private fun divider(): View = View(context).apply {
        setBackgroundColor(0x1FFFFFFF)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1)).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
        }
    }

    private fun listRow(title: String, subtitle: String, onClick: () -> Unit): LinearLayout {
        val subView = TextView(context).apply {
            text = subtitle
            textSize = 12.5f
            typeface = mediumFont
            setTextColor(0xFF9FB0C8.toInt())
        }
        return listRowWithSubView(title, subView, onClick)
    }

    private fun listRowWithSubView(title: String, subView: TextView, onClick: () -> Unit): LinearLayout {
        val titleView = TextView(context).apply {
            text = title
            textSize = 15f
            typeface = boldFont
            setTextColor(Color.WHITE)
        }
        return buildRow(titleView, subView, onClick)
    }

    private fun listRowWithTitleView(titleView: TextView, subtitle: String, onClick: () -> Unit): LinearLayout {
        val subView = TextView(context).apply {
            text = subtitle
            textSize = 12.5f
            typeface = mediumFont
            setTextColor(0xFF9FB0C8.toInt())
        }
        return buildRow(titleView, subView, onClick)
    }

    private fun buildRow(titleView: TextView, subView: TextView, onClick: () -> Unit): LinearLayout =
        LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            isClickable = true
            isFocusable = true
            addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(subView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            })
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onClick()
            }
        }

    private fun styleSwitch(sw: Switch) {
        val trackW = dp(48)
        val trackH = dp(28)
        val thumbInner = dp(22)
        val thumbInset = dp(3)

        val trackOn = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = trackH / 2f
            setColor(0xFF3E91FF.toInt())
            setSize(trackW, trackH)
        }
        val trackOff = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = trackH / 2f
            setColor(0xFF324056.toInt())
            setSize(trackW, trackH)
        }
        val thumbOn = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setSize(thumbInner, thumbInner)
        }
        val thumbOff = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFFB5C4D8.toInt())
            setSize(thumbInner, thumbInner)
        }

        sw.trackDrawable = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), trackOn)
            addState(intArrayOf(), trackOff)
        }
        sw.thumbDrawable = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), InsetDrawable(thumbOn, thumbInset))
            addState(intArrayOf(), InsetDrawable(thumbOff, thumbInset))
        }
        sw.thumbTintList = null
        sw.trackTintList = null
        sw.showText = false
        sw.minimumHeight = dp(48)
        sw.minWidth = dp(52)
        sw.isSaveEnabled = false
    }

    private fun roundedBg(fill: Int, radiusDp: Float, stroke: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * resources.displayMetrics.density
            setColor(fill)
            if (stroke != Color.TRANSPARENT) {
                setStroke(dp(1).coerceAtLeast(1), stroke)
            }
        }

    private fun pillBg(fill: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 999f * resources.displayMetrics.density
        setColor(fill)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        const val PREFS_NAME = "krwifi_v1_theme"
        const val KEY_HOME_SSIDS = "home_ssids"
    }
}
