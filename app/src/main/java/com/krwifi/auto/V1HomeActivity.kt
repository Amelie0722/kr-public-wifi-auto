package com.krwifi.auto

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.wifi.SupplicantState
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.*
import java.util.Calendar

class V1HomeActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("selection", 0) }
    private val uiPrefs by lazy { getSharedPreferences("ui", 0) }
    private val selected = mutableSetOf<String>()
    private var profiles = listOf<Profile>()
    private var openExpanded = false
    private var passwordExpanded = false
    private var skin = VenueSkinPresets.all.firstOrNull { it.id == "subway" } ?: VenueSkinPresets.all.last()
    private var previewState: ConnectionVisualState? = null
    private var isSyncing = false

    private lateinit var venueLabel: TextView
    private lateinit var connectionLabel: TextView
    private var warningBadge: TextView? = null
    private var currentLiveSsid: String? = null
    private lateinit var root: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var dock: GlassDockView
    private lateinit var scroll: ScrollView
    private var pulse: PulseActionButtonView? = null
    private var dioramaView: DioramaStageView? = null
    private var settingsMiniDiorama: DioramaStageView? = null
    private var homeHeaderWrap: LinearLayout? = null
    private var homeDockWrap: FrameLayout? = null
    private lateinit var snapshotOutput: TextView
    private lateinit var snapshotButton: TextView
    private var snapshotCancellation: android.os.CancellationSignal? = null
    private var snapshotInProgress = false
    private var currentInsets: WindowInsets? = null
    private var currentTab = "홈"
    private val log = StringBuilder()
    private val shizuku by lazy { ShizukuBridge { appendLog(it) } }

    // Toss / One UI 7 Dark & Light Palette
    private val colBgDark = 0xFF0E1117.toInt()
    private val colBgLight = 0xFFF4F6F9.toInt()
    private val colCardDark = 0xFF171C24.toInt()
    private val colCardStrokeDark = 0xFF252C38.toInt()
    private val colCardLight = 0xFFFFFFFF.toInt()
    private val colCardStrokeLight = 0xFFE5EAF0.toInt()
    private val colChipIdleDark = 0xFF222935.toInt()
    private val colChipStrokeDark = 0xFF2F3847.toInt()
    private val colAccentBlue = 0xFF3182F6.toInt()
    private val colAmber = 0xFFF59E0B.toInt()
    private val colEmerald = 0xFF10B981.toInt()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float) = v * resources.displayMetrics.density

    private fun dark() = if (currentTab == "설정") true else uiPrefs.getString("theme_mode", "auto")?.let {
        when (it) {
            "light" -> false
            "dark" -> true
            else -> (resources.configuration.uiMode and 0x30) == 0x20
        }
    } ?: false

    private fun applySystemBarContrast(isLightBackground: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(
                if (isLightBackground) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            )
            window.insetsController?.setSystemBarsAppearance(
                if (isLightBackground) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0,
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }
    }

    private fun roundedBg(fill: Int, radiusDp: Float, strokeColor: Int = 0, strokeDp: Float = 0f): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dpf(radiusDp)
            setColor(fill)
            if (strokeColor != 0 && strokeDp > 0f) {
                setStroke(dpf(strokeDp).toInt().coerceAtLeast(1), strokeColor)
            }
        }

    private fun ripplePill(fill: Int, radiusDp: Float, strokeColor: Int = 0, strokeDp: Float = 0f, rippleColor: Int = 0x33FFFFFF): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            roundedBg(fill, radiusDp, strokeColor, strokeDp),
            roundedBg(Color.WHITE, radiusDp)
        )

    private fun clipRounded(view: View, radiusDp: Float) {
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, dpf(radiusDp))
            }
        }
    }

    private fun txt(
        s: String,
        size: Float = 14f,
        color: Int = if (dark()) 0xFFF3F4F6.toInt() else 0xFF111827.toInt(),
        bold: Boolean = false
    ) = TextView(this@V1HomeActivity).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun pillButton(
        label: String,
        primary: Boolean = false,
        fillOverride: Int? = null,
        textColorOverride: Int? = null,
        fn: () -> Unit
    ): TextView {
        val fill = fillOverride ?: if (primary) colAccentBlue else if (dark()) 0xFF252D3A.toInt() else 0xFFE9EFF6.toInt()
        val stroke = if (primary) 0 else if (dark()) 0xFF333E4F.toInt() else 0xFFD5DFEA.toInt()
        val tc = textColorOverride ?: if (primary) Color.WHITE else if (dark()) 0xFFE2E8F0.toInt() else 0xFF1E293B.toInt()
        return TextView(this@V1HomeActivity).apply {
            text = label
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(tc)
            minHeight = dp(46)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = ripplePill(fill, 14f, stroke, if (stroke != 0) 1f else 0f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                runCatching { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                fn()
            }
        }
    }

    private fun surfaceCard(isDarkSurface: Boolean = dark()): LinearLayout =
        LinearLayout(this@V1HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = roundedBg(
                fill = if (isDarkSurface) colCardDark else colCardLight,
                radiusDp = 20f,
                strokeColor = if (isDarkSurface) colCardStrokeDark else colCardStrokeLight,
                strokeDp = 1f
            )
        }

    private fun dividerView(isDarkSurface: Boolean = true): View = View(this@V1HomeActivity).apply {
        setBackgroundColor(if (isDarkSurface) 0xFF232A36.toInt() else 0xFFE5EAF0.toInt())
        layoutParams = LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)).apply {
            topMargin = dp(4)
            bottomMargin = dp(4)
        }
    }

    private fun badgePill(label: String, bgColor: Int, textColor: Int): TextView =
        TextView(this@V1HomeActivity).apply {
            text = label
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textColor)
            setPadding(dp(9), dp(3), dp(9), dp(3))
            background = roundedBg(bgColor, 10f)
        }

    private fun appendLog(value: String) {
        val safe = LogRedactor.clean(value)
        runOnUiThread {
            log.append(safe).append('\n')
            if (::snapshotOutput.isInitialized) snapshotOutput.text = LogRedactor.clean(log.toString())
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        SkinMatchResolver.trademarkSafeMode = uiPrefs.getBoolean("상표 안전 모드", true)
        SkinMatchResolver.selectedSubwayLineId = uiPrefs.getString("subway_line_id", "line2") ?: "line2"
        val savedSkinId = uiPrefs.getString("selected_skin_id", "subway") ?: "subway"
        skin = VenueSkinPresets.all.firstOrNull { it.id == savedSkinId }
            ?: VenueSkinPresets.all.firstOrNull { it.id == "subway" }
            ?: VenueSkinPresets.all.last()
        selected.addAll(prefs.getStringSet("selected", emptySet()) ?: emptySet())
        profiles = runCatching {
            val a = ProfileRepository(this).load(false).json.getJSONArray("profiles")
            (0 until a.length()).map { Profile.from(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        showTab("홈")
        maybeShowFirstRunGuide()
    }

    private fun maybeShowFirstRunGuide() {
        val p = getSharedPreferences("onboarding", 0)
        val missing = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        val noShizuku = !runCatching { shizuku.alive() }.getOrDefault(false)
        if ((missing || noShizuku) && !p.getBoolean("shown", false)) {
            p.edit().putBoolean("shown", true).apply()
            AlertDialog.Builder(this@V1HomeActivity)
                .setTitle("시작 전 확인")
                .setMessage("주변 Wi-Fi 정보 확인에는 위치 권한이 필요할 수 있습니다. 고급 연결 진단은 Shizuku 준비 후 사용할 수 있습니다. 권한과 Shizuku는 설정에서 언제든 확인할 수 있습니다.")
                .setPositiveButton("확인", null)
                .show()
        }
    }

    private fun showTab(tab: String) {
        currentTab = tab
        dioramaView?.stop()
        dioramaView = null
        settingsMiniDiorama?.stop()
        settingsMiniDiorama = null
        pulse?.stop()
        pulse = null
        homeHeaderWrap = null
        homeDockWrap = null
        warningBadge = null

        val isDarkScreen = dark()
        root = LinearLayout(this@V1HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (isDarkScreen) colBgDark else colBgLight)
            if (tab != "홈") setPadding(dp(20), 0, dp(20), 0) else setPadding(0, 0, 0, 0)
        }

        root.setOnApplyWindowInsetsListener { v, ins ->
            currentInsets = ins
            val bars = ins.getInsets(WindowInsets.Type.systemBars())
            if (currentTab == "홈") {
                v.setPadding(0, 0, 0, 0)
                homeHeaderWrap?.setPadding(dp(16), bars.top + dp(10), dp(16), dp(6))
                homeDockWrap?.setPadding(dp(18), 0, dp(18), bars.bottom + dp(12))
            } else {
                v.setPadding(dp(20), bars.top + dp(8), dp(20), 0)
                (dock.parent as? View)?.let { container ->
                    (container.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                        lp.bottomMargin = bars.bottom + dp(10)
                        container.layoutParams = lp
                    }
                }
                if (::scroll.isInitialized) scroll.setPadding(0, 0, 0, dp(24))
            }
            ins
        }

        dock = GlassDockView(this@V1HomeActivity).apply { applyTheme(isDarkScreen) }

        if (tab != "홈") {
            val headerBlock = LinearLayout(this@V1HomeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(2), dp(8), dp(2), dp(14))
            }
            headerBlock.addView(
                txt(
                    when (tab) {
                        "목록" -> "장소별 Wi-Fi"
                        else -> "설정"
                    },
                    24f,
                    if (isDarkScreen) 0xFFF8FAFC.toInt() else 0xFF0F172A.toInt(),
                    bold = true
                )
            )
            headerBlock.addView(
                txt(
                    when (tab) {
                        "목록" -> "자동연결 · 비밀번호 · 개방형 네트워크 관리"
                        else -> "3D 디오라마 스킨 · 시간대 · 진단 도구"
                    },
                    12.5f,
                    0xFF8B95A1.toInt()
                ).apply { setPadding(0, dp(4), 0, 0) }
            )
            root.addView(headerBlock)

            body = LinearLayout(this@V1HomeActivity).apply { orientation = LinearLayout.VERTICAL }
            scroll = ScrollView(this@V1HomeActivity).apply {
                clipToPadding = false
                isFillViewport = false
                isVerticalScrollBarEnabled = false
                addView(body)
            }
            root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            populateDock(tab, isDarkScreen)
            val dockWrap = LinearLayout(this@V1HomeActivity).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
                addView(dock, LinearLayout.LayoutParams(-1, dp(60)))
            }
            root.addView(dockWrap)
        }

        setContentView(root)
        when (tab) {
            "홈" -> home()
            "목록" -> {
                applySystemBarContrast(isLightBackground = !isDarkScreen)
                listing()
            }
            else -> {
                applySystemBarContrast(isLightBackground = false)
                settings()
            }
        }
        root.requestApplyInsets()
    }

    private fun populateDock(activeTab: String, isDarkDock: Boolean) {
        dock.removeAllViews()
        dock.applyTheme(isDarkDock)
        dock.setPadding(dp(8), dp(6), dp(8), dp(6))
        listOf("홈", "목록", "설정").forEach { label ->
            val active = (activeTab == label)
            val tabBtn = TextView(this@V1HomeActivity).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 14f
                setTypeface(typeface, if (active) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(
                    when {
                        active -> if (isDarkDock) 0xFF60A5FA.toInt() else colAccentBlue
                        isDarkDock -> 0xFFCBD5E1.toInt()
                        else -> 0xFF475569.toInt()
                    }
                )
                background = if (active) {
                    roundedBg(if (isDarkDock) 0x2E3182F6 else 0x1F3182F6, 22f)
                } else {
                    null
                }
                setOnClickListener {
                    runCatching { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    if (currentTab != label) showTab(label)
                }
            }
            dock.addView(tabBtn, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                leftMargin = dp(2)
                rightMargin = dp(2)
            })
        }
    }

    private fun resolveAtmosphere(): Atmosphere {
        val mode = uiPrefs.getString("time_mode", "auto")
        val cal = Calendar.getInstance()
        when (mode) {
            "day" -> cal.set(Calendar.HOUR_OF_DAY, 12)
            "sunset" -> cal.set(Calendar.HOUR_OF_DAY, 18)
            "night" -> cal.set(Calendar.HOUR_OF_DAY, 22)
        }
        val a = HomeAtmosphereResolver.resolve(this, cal)
        val force = uiPrefs.getString("theme_mode", "auto")
        val isDark = when (force) {
            "light" -> false
            "dark" -> true
            else -> a.dark
        }
        if (a.stars) return if (isDark) Atmosphere(0xff0d1321.toInt(), 0xff1c2b3e.toInt(), 0xff213653.toInt(), true, true, true)
        else Atmosphere(0xffe5ecf7.toInt(), 0xfff3f6fb.toInt(), 0xffd2e0f4.toInt(), true, true, false)
        if (mode == "sunset") return Atmosphere(
            if (isDark) 0xff695365.toInt() else 0xffffbe91.toInt(),
            if (isDark) 0xff414562.toInt() else 0xffcdbedc.toInt(),
            0xfff59e73.toInt(), false, isDark, isDark
        )
        return if (isDark) Atmosphere(0xff5e7379.toInt(), 0xff7b8d91.toInt(), Color.TRANSPARENT, false, false, true)
        else Atmosphere(0xfff7f9fc.toInt(), 0xffe1eff8.toInt(), 0xffbae1f4.toInt(), false, false, false)
    }

    @Suppress("DEPRECATION")
    private fun liveWifiInfo(): WifiInfo? =
        runCatching { (getSystemService(WIFI_SERVICE) as WifiManager).connectionInfo }.getOrNull()

    private fun liveSsid(info: WifiInfo?): String? =
        SkinMatchResolver.normalizeSsid(info?.ssid)?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }

    private fun isLiveConnected(info: WifiInfo?): Boolean =
        info != null && info.supplicantState == SupplicantState.COMPLETED &&
            info.networkId != -1 && liveSsid(info) != null

    private fun resolveDisplayedSkin(info: WifiInfo?): VenueSkinPreset {
        val ssid = liveSsid(info)
        currentLiveSsid = ssid
        return if (uiPrefs.getBoolean("manual_skin_preview", false)) {
            val savedId = uiPrefs.getString("selected_skin_id", skin.id) ?: skin.id
            VenueSkinPresets.all.firstOrNull { it.id == savedId } ?: skin
        } else {
            SkinMatchResolver.resolveSkin(ssid, null)
        }
    }

    private fun statusSubtitleFor(state: ConnectionVisualState, ssid: String?, skinId: String): String = when (state) {
        ConnectionVisualState.IDLE -> when (skinId) {
            "subway" -> if (uiPrefs.getBoolean("manual_skin_preview", false)) "중앙 출입문 탭 · PSD 닫힘 및 2량 출발 체험" else "중앙 출입문을 탭해 공공 Wi-Fi 연결"
            "open" -> "중앙 무선 허브를 탭해 공공 Wi-Fi 연결"
            "rail" -> "창문 · 전광판을 탭해 고속철도 Wi-Fi 연결"
            "cafe" -> "커피 바를 탭해 매장 Wi-Fi 연결"
            "public" -> "중앙 키오스크를 탭해 공공 Wi-Fi 연결"
            else -> "중앙 버튼을 탭해 공공 Wi-Fi 연결"
        }
        ConnectionVisualState.SCANNING -> "주변 네트워크 탐색 중"
        ConnectionVisualState.SECURE_CONNECTED -> if (!ssid.isNullOrBlank()) "암호화 연결 확인 · $ssid" else "암호화 연결 확인"
        ConnectionVisualState.OPEN_WARNING -> "보안 주의 · 개방형 또는 암호화 확인 불가"
    }

    private fun refreshHomeFromWifi(scanning: Boolean = false) {
        if (!::venueLabel.isInitialized) return
        val info = liveWifiInfo()
        val selectedSkin = resolveDisplayedSkin(info)
        val sec = runCatching { info?.currentSecurityType }.getOrNull()
        val connected = isLiveConnected(info)
        val actual = when {
            !connected -> if (scanning) ConnectionVisualState.SCANNING else ConnectionVisualState.IDLE
            sec == null || sec == 0 -> ConnectionVisualState.OPEN_WARNING
            else -> SkinMatchResolver.resolveVisualState(scanning, connected, sec)
        }
        val displayed = previewState ?: actual
        skin = selectedSkin

        pulse?.setState(displayed)
        dioramaView?.apply {
            setSubwayLine(SkinMatchResolver.resolveSubwayLine(currentLiveSsid))
            setTrademarkSafeMode(SkinMatchResolver.trademarkSafeMode)
            setConnectionState(displayed, animateTransition = true)
        }

        val lineTitle = if (selectedSkin.id == "subway") {
            val l = SkinMatchResolver.resolveSubwayLine(currentLiveSsid)
            if (SkinMatchResolver.trademarkSafeMode) "${SkinMatchResolver.safeLabel(selectedSkin)} · ${l.shortBadge}"
            else "${selectedSkin.title} · ${l.title}"
        } else {
            if (SkinMatchResolver.trademarkSafeMode) SkinMatchResolver.safeLabel(selectedSkin) else selectedSkin.title
        }
        venueLabel.text = lineTitle
        if (::connectionLabel.isInitialized) {
            connectionLabel.text = statusSubtitleFor(displayed, currentLiveSsid, selectedSkin.id)
            val isNight = resolveAtmosphere().let { it.dark || it.stars }
            connectionLabel.setTextColor(
                when {
                    displayed == ConnectionVisualState.OPEN_WARNING -> colAmber
                    isNight -> 0xFFCBD5E1.toInt()
                    else -> 0xFF475569.toInt()
                }
            )
        }
        warningBadge?.visibility = if (displayed == ConnectionVisualState.OPEN_WARNING) View.VISIBLE else View.GONE
    }

    private fun triggerPrimaryWifiAction(sourceView: View) {
        runCatching { sourceView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        val live = liveWifiInfo()
        val sec = runCatching { live?.currentSecurityType }.getOrNull()
        if (isLiveConnected(live) && (sec == null || sec == 0)) {
            pulse?.setState(ConnectionVisualState.OPEN_WARNING)
            dioramaView?.setConnectionState(ConnectionVisualState.OPEN_WARNING, animateTransition = true)
            Toast.makeText(this@V1HomeActivity, "개방형 또는 보안 확인 불가 네트워크입니다.", Toast.LENGTH_LONG).show()
            return
        }
        if (uiPrefs.getBoolean("manual_skin_preview", false) && dioramaView != null) {
            dioramaView?.triggerDepartureCycle()
            return
        }
        previewState = null
        isSyncing = true
        refreshHomeFromWifi(scanning = true)
        val chosen = selected.toSet()
        Thread {
            val result = runCatching { WifiEngine(this@V1HomeActivity) { appendLog(it) }.sync(profiles, chosen) }
            runOnUiThread {
                if (!isFinishing) {
                    isSyncing = false
                    refreshHomeFromWifi(false)
                    Toast.makeText(
                        this@V1HomeActivity,
                        if (result.isSuccess) "연결 제안 처리 완료: ${result.getOrDefault(0)}개" else "연결 제안 처리 실패",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun home() {
        val info = liveWifiInfo()
        val initialSkin = resolveDisplayedSkin(info)
        val securityType = runCatching { info?.currentSecurityType }.getOrNull()
        val connected = isLiveConnected(info)
        val actual = when {
            !connected -> ConnectionVisualState.IDLE
            securityType == null || securityType == 0 -> ConnectionVisualState.OPEN_WARNING
            else -> SkinMatchResolver.resolveVisualState(false, connected, securityType)
        }
        val displayed = previewState ?: actual
        val at = resolveAtmosphere()
        val isNight = at.dark || at.stars
        val stageManifest = StageLayoutSpecs.forSkin(initialSkin.id)
        val isDiorama = stageManifest != null
        val isManualPreview = uiPrefs.getBoolean("manual_skin_preview", false)
        skin = initialSkin

        applySystemBarContrast(isLightBackground = !isNight)

        root.removeAllViews()
        root.setPadding(0, 0, 0, 0)
        root.setBackgroundColor(if (isNight) 0xFF131B29.toInt() else 0xFFF2EFE9.toInt())

        val scene = FrameLayout(this@V1HomeActivity)

        if (stageManifest != null) {
            val activeLine = SkinMatchResolver.resolveSubwayLine(currentLiveSsid)
            val stage = DioramaStageView(this@V1HomeActivity).apply {
                setManifest(stageManifest)
                setAtmosphere(at)
                setSubwayLine(activeLine)
                setTrademarkSafeMode(SkinMatchResolver.trademarkSafeMode)
                setConnectionState(displayed, animateTransition = false)
            }
            dioramaView = stage
            scene.addView(stage, FrameLayout.LayoutParams(-1, -1))

            // 124dp transparent central click target positioned over each stage's focal zone
            val centerTarget = View(this@V1HomeActivity).apply {
                isClickable = true
                isFocusable = true
                contentDescription = "공공 Wi-Fi 연결 및 무대 연출"
                setOnClickListener { triggerPrimaryWifiAction(it) }
                setOnLongClickListener {
                    stage.triggerDepartureCycle()
                    true
                }
            }
            val topOffsetDp = when (initialSkin.id) {
                "open" -> 150
                "cafe" -> 150
                "public" -> 90
                else -> 42
            }
            scene.addView(
                centerTarget,
                FrameLayout.LayoutParams(dp(128), dp(128), Gravity.CENTER).apply {
                    topMargin = dp(topOffsetDp)
                }
            )
        } else {
            val atmosphereView = AtmosphereViews(this@V1HomeActivity).apply {
                setAtmosphere(at)
                setSkin(initialSkin)
                horizon.trademarkSafeMode = SkinMatchResolver.trademarkSafeMode
            }
            scene.addView(atmosphereView, FrameLayout.LayoutParams(-1, -1))

            val pBtn = PulseActionButtonView(this@V1HomeActivity).apply {
                setState(displayed)
                isClickable = true
                setOnClickListener { triggerPrimaryWifiAction(it) }
            }
            pulse = pBtn
            scene.addView(pBtn, FrameLayout.LayoutParams(dp(220), dp(220), Gravity.CENTER))
        }

        // Top floating glass 2-tier modular chassis
        val headerWrap = LinearLayout(this@V1HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(6))
        }
        homeHeaderWrap = headerWrap

        val headerCard = LinearLayout(this@V1HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
            background = roundedBg(
                fill = if (isNight) 0xCC111827.toInt() else 0xDEFFFFFF.toInt(),
                radiusDp = 20f,
                strokeColor = if (isNight) 0x3894A3B8 else 0x260F172A,
                strokeDp = 1f
            )
        }

        val titleRow = LinearLayout(this@V1HomeActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val activeLine = SkinMatchResolver.resolveSubwayLine(currentLiveSsid)
        val headerTitle = if (initialSkin.id == "subway") {
            if (SkinMatchResolver.trademarkSafeMode) "${SkinMatchResolver.safeLabel(initialSkin)} · ${activeLine.shortBadge}"
            else "${initialSkin.title} · ${activeLine.title}"
        } else {
            if (SkinMatchResolver.trademarkSafeMode) SkinMatchResolver.safeLabel(initialSkin) else initialSkin.title
        }

        venueLabel = txt(headerTitle, 18f, if (isNight) 0xFFF8FAFC.toInt() else 0xFF0F172A.toInt(), bold = true)
        titleRow.addView(venueLabel, LinearLayout.LayoutParams(0, -2, 1f))

        val modePill = TextView(this@V1HomeActivity).apply {
            text = when {
                !isDiorama -> "지하철 3D 보기"
                isManualPreview -> "자동 복귀"
                else -> "연출 테스트"
            }
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (!isDiorama) Color.WHITE else if (isNight) 0xFFE2E8F0.toInt() else 0xFF334155.toInt())
            setPadding(dp(11), dp(5), dp(11), dp(5))
            background = ripplePill(
                fill = if (!isDiorama) colAccentBlue else if (isNight) 0xFF232E3F.toInt() else 0xFFE8EEF5.toInt(),
                radiusDp = 12f
            )
            setOnClickListener {
                runCatching { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                if (!isDiorama) {
                    val sub = VenueSkinPresets.all.firstOrNull { it.id == "subway" } ?: return@setOnClickListener
                    skin = sub
                    uiPrefs.edit()
                        .putBoolean("manual_skin_preview", true)
                        .putString("selected_skin_id", "subway")
                        .apply()
                    showTab("홈")
                } else if (isManualPreview) {
                    uiPrefs.edit().putBoolean("manual_skin_preview", false).apply()
                    SkinMatchResolver.clearManualChipOverride()
                    showTab("홈")
                } else {
                    dioramaView?.triggerDepartureCycle()
                }
            }
        }
        titleRow.addView(modePill, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        headerCard.addView(titleRow)

        val subRow = LinearLayout(this@V1HomeActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        connectionLabel = txt(
            statusSubtitleFor(displayed, currentLiveSsid, initialSkin.id),
            12f,
            when {
                displayed == ConnectionVisualState.OPEN_WARNING -> colAmber
                isNight -> 0xFFCBD5E1.toInt()
                else -> 0xFF475569.toInt()
            }
        )
        subRow.addView(connectionLabel, LinearLayout.LayoutParams(0, -2, 1f))

        val badge = badgePill("보안 주의 · 개방형", colAmber, 0xFF111827.toInt()).apply {
            visibility = if (displayed == ConnectionVisualState.OPEN_WARNING) View.VISIBLE else View.GONE
        }
        warningBadge = badge
        subRow.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        headerCard.addView(subRow)
        headerWrap.addView(headerCard)

        // Subway 12-line dynamic chips (strictly only on subway stage)
        if (initialSkin.id == "subway") {
            val lineStripScroll = HorizontalScrollView(this@V1HomeActivity).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(10), 0, 0)
            }
            val lineStrip = LinearLayout(this@V1HomeActivity).apply { orientation = LinearLayout.HORIZONTAL }
            fun rebuildLineChips() {
                lineStrip.removeAllViews()
                val currentLineId = SkinMatchResolver.selectedSubwayLineId
                SubwayLinePalette.all.forEach { spec ->
                    val isSelected = spec.id == currentLineId
                    val pill = TextView(this@V1HomeActivity).apply {
                        text = spec.shortBadge
                        textSize = 12f
                        setTypeface(typeface, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                        setPadding(dp(13), dp(6), dp(13), dp(6))
                        setTextColor(
                            if (isSelected) Color.WHITE
                            else if (isNight) 0xFFE2E8F0.toInt()
                            else 0xFF1E293B.toInt()
                        )
                        background = ripplePill(
                            fill = if (isSelected) spec.color else if (isNight) 0xCC161E2B.toInt() else 0xE6FFFFFF.toInt(),
                            radiusDp = 15f,
                            strokeColor = if (isSelected) spec.color else if (isNight) 0x4494A3B8 else 0x330F172A,
                            strokeDp = 1f
                        )
                        setOnClickListener {
                            runCatching { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                            SkinMatchResolver.selectedSubwayLineId = spec.id
                            uiPrefs.edit().putString("subway_line_id", spec.id).apply()
                            dioramaView?.setSubwayLine(spec)
                            venueLabel.text = if (SkinMatchResolver.trademarkSafeMode)
                                "${SkinMatchResolver.safeLabel(initialSkin)} · ${spec.shortBadge}"
                            else "${initialSkin.title} · ${spec.title}"
                            rebuildLineChips()
                        }
                    }
                    lineStrip.addView(
                        pill,
                        LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
                    )
                }
            }
            rebuildLineChips()
            lineStripScroll.addView(lineStrip)
            headerWrap.addView(lineStripScroll)
        }

        scene.addView(headerWrap, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val oldParent = dock.parent as? ViewGroup
        oldParent?.removeView(dock)
        populateDock("홈", isNight)
        val dockWrap = FrameLayout(this@V1HomeActivity).apply {
            setPadding(dp(18), 0, dp(18), dp(12))
            addView(dock, FrameLayout.LayoutParams(-1, dp(60)))
        }
        homeDockWrap = dockWrap
        scene.addView(dockWrap, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        root.addView(scene, LinearLayout.LayoutParams(-1, -1))
    }

    private fun listing() {
        val isDarkScreen = dark()
        fun group(title: String, subtitle: String, items: List<Profile>, mode: Int) {
            if (items.isEmpty()) return
            val headRow = LinearLayout(this@V1HomeActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(14), dp(2), dp(6))
            }
            headRow.addView(txt(title, 16f, if (isDarkScreen) 0xFFF8FAFC.toInt() else 0xFF0F172A.toInt(), bold = true))
            headRow.addView(
                badgePill("${items.size}", if (isDarkScreen) 0xFF222935.toInt() else 0xFFE2E8F0.toInt(), if (isDarkScreen) 0xFF94A3B8.toInt() else 0xFF475569.toInt()),
                LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) }
            )
            body.addView(headRow)
            if (subtitle.isNotBlank()) {
                body.addView(txt(subtitle, 12f, if (mode == 2) colAmber else 0xFF8B95A1.toInt()).apply {
                    setPadding(dp(2), 0, dp(2), dp(10))
                })
            }

            items.forEach { p ->
                val isSelectedTarget = selected.contains(p.id)
                val itemCard = surfaceCard(isDarkScreen)
                val topRow = LinearLayout(this@V1HomeActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topRow.addView(
                    txt(p.displayName.ifBlank { p.ssid }, 15f, if (isDarkScreen) Color.WHITE else 0xFF0F172A.toInt(), bold = true),
                    LinearLayout.LayoutParams(0, -2, 1f)
                )
                val (tagLabel, tagBg, tagFg) = when (mode) {
                    0 -> Triple(if (isSelectedTarget) "선택됨" else "자동연결", if (isSelectedTarget) 0x2910B981 else 0x263182F6, if (isSelectedTarget) colEmerald else 0xFF60A5FA.toInt())
                    1 -> Triple("비밀번호", if (isDarkScreen) 0xFF252D3A.toInt() else 0xFFE2E8F0.toInt(), if (isDarkScreen) 0xFFCBD5E1.toInt() else 0xFF475569.toInt())
                    else -> Triple("개방형 주의", 0x29F59E0B, colAmber)
                }
                topRow.addView(badgePill(tagLabel, tagBg, tagFg), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
                itemCard.addView(topRow)

                itemCard.addView(
                    txt(p.provider, 12.5f, 0xFF8B95A1.toInt()).apply { setPadding(0, dp(4), 0, dp(12)) }
                )

                val btnLabel = when (mode) {
                    0 -> if (isSelectedTarget) "자동연결 선택 해제" else "자동연결 대상으로 선택"
                    1 -> "비밀번호 복사"
                    else -> "보안 주의 상태로 홈 미리보기"
                }
                val actionBtn = pillButton(
                    label = btnLabel,
                    primary = (mode == 0 && !isSelectedTarget),
                    fillOverride = when {
                        mode == 0 && isSelectedTarget -> if (isDarkScreen) 0xFF1F2F2A.toInt() else 0xFFD1FAE5.toInt()
                        mode == 2 -> 0x29F59E0B
                        else -> null
                    },
                    textColorOverride = when {
                        mode == 0 && isSelectedTarget -> colEmerald
                        mode == 2 -> colAmber
                        else -> null
                    }
                ) {
                    when (mode) {
                        0 -> {
                            if (selected.contains(p.id)) selected.remove(p.id) else selected.add(p.id)
                            prefs.edit().putStringSet("selected", selected).apply()
                            Toast.makeText(
                                this@V1HomeActivity,
                                if (selected.contains(p.id)) "자동연결 대상으로 저장했습니다." else "선택을 해제했습니다.",
                                Toast.LENGTH_SHORT
                            ).show()
                            showTab("목록")
                        }
                        1 -> {
                            val safe = LogRedactor.clean(p.effectivePassword().orEmpty())
                            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("Wi-Fi 접속 정보", safe))
                            Toast.makeText(this@V1HomeActivity, "마스킹 정책을 적용해 복사했습니다.", Toast.LENGTH_SHORT).show()
                        }
                        else -> {
                            previewState = ConnectionVisualState.OPEN_WARNING
                            showTab("홈")
                        }
                    }
                }
                itemCard.addView(actionBtn, LinearLayout.LayoutParams(-1, -2))
                body.addView(itemCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            }
        }

        group("바로 자동연결되는 곳", "신뢰된 공공·교통 암호화 네트워크", profiles.filter { it.tier <= 2 && it.authType != "OPEN" }, 0)

        val passwords = profiles.filter {
            it.tier == 3 && (!it.effectivePassword().isNullOrBlank() || !it.identity.isNullOrBlank())
        }
        group("비밀번호 복사해서 쓰는 곳", "매장·브랜드 공용 비밀번호 제공", if (passwordExpanded) passwords else passwords.take(4), 1)
        if (passwords.size > 4) {
            body.addView(
                pillButton(if (passwordExpanded) "목록 접기" else "전체 보기 (${passwords.size}곳)") {
                    passwordExpanded = !passwordExpanded
                    showTab("목록")
                },
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
            )
        }

        val opens = profiles.filter { it.tier == 4 || it.authType == "OPEN" }
        val openHeader = LinearLayout(this@V1HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(10), dp(2), dp(10))
        }
        openHeader.addView(txt("비밀번호 없는 열린 와이파이", 16f, if (isDarkScreen) 0xFFF8FAFC.toInt() else 0xFF0F172A.toInt(), bold = true))
        openHeader.addView(txt("개방형 네트워크는 암호화되지 않을 수 있어 자동 연결하지 않습니다.", 12f, colAmber).apply { setPadding(0, dp(3), 0, 0) })
        body.addView(openHeader)

        if (openExpanded) group("보안 주의 · 수동 확인", "", opens, 2)
        body.addView(
            pillButton(if (openExpanded) "열린 와이파이 접기" else "열린 와이파이 목록 보기 (${opens.size}곳)") {
                openExpanded = !openExpanded
                showTab("목록")
            },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
        )
    }

    private fun settings() {
        body.setPadding(0, 0, 0, dp(16))

        fun section(title: String, subtitle: String? = null, content: LinearLayout.() -> Unit) {
            val c = surfaceCard(isDarkSurface = true)
            c.addView(txt(title, 15.5f, 0xFFF8FAFC.toInt(), bold = true))
            if (!subtitle.isNullOrBlank()) {
                c.addView(txt(subtitle, 12f, 0xFF8B95A1.toInt()).apply { setPadding(0, dp(3), 0, dp(14)) })
            } else {
                c.addView(View(this@V1HomeActivity), LinearLayout.LayoutParams(1, dp(12)))
            }
            c.content()
            body.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }

        fun segmentedBar(
            options: List<Pair<String, String?>>,
            currentValue: () -> String?,
            onSelect: (String?) -> Unit
        ): LinearLayout {
            val track = LinearLayout(this@V1HomeActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(4), dp(4), dp(4), dp(4))
                background = roundedBg(0xFF10141B.toInt(), 14f, 0xFF232B38.toInt(), 1f)
            }
            fun render() {
                track.removeAllViews()
                val cur = currentValue()
                options.forEach { (label, value) ->
                    val active = (cur == value)
                    val seg = TextView(this@V1HomeActivity).apply {
                        text = label
                        textSize = 12.5f
                        gravity = Gravity.CENTER
                        maxLines = 1
                        setTypeface(typeface, if (active) Typeface.BOLD else Typeface.NORMAL)
                        setTextColor(if (active) Color.WHITE else 0xFF94A3B8.toInt())
                        setPadding(dp(6), dp(9), dp(6), dp(9))
                        background = if (active) roundedBg(colAccentBlue, 10f) else ripplePill(Color.TRANSPARENT, 10f)
                        setOnClickListener {
                            runCatching { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                            onSelect(value)
                            render()
                        }
                    }
                    track.addView(seg, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        leftMargin = dp(2)
                        rightMargin = dp(2)
                    })
                }
            }
            render()
            return track
        }

        // Section 1: 3D Diorama Skin & Time Preview
        section("스킨 11종 · 주야간 미리보기", "지하철 · 메인 라운지 · 고속철도 · 카페 · 공공공간 5무대 실사 3D 적용") {
            val previewFrame = FrameLayout(this@V1HomeActivity).apply {
                background = roundedBg(0xFF0E131B.toInt(), 16f, 0xFF2A3342.toInt(), 1f)
            }
            clipRounded(previewFrame, 16f)

            fun renderLivePreview() {
                settingsMiniDiorama?.stop()
                settingsMiniDiorama = null
                previewFrame.removeAllViews()
                val at = resolveAtmosphere()
                val manifest = StageLayoutSpecs.forSkin(skin.id)
                if (manifest != null) {
                    val mini = DioramaStageView(this@V1HomeActivity).apply {
                        compactPreviewMode = true
                        setManifest(manifest)
                        setAtmosphere(at)
                        setSubwayLine(SkinMatchResolver.resolveSubwayLine(currentLiveSsid))
                        setTrademarkSafeMode(SkinMatchResolver.trademarkSafeMode)
                        setConnectionState(previewState ?: ConnectionVisualState.IDLE, animateTransition = false)
                        setOnClickListener { triggerDepartureCycle() }
                    }
                    settingsMiniDiorama = mini
                    previewFrame.addView(mini, FrameLayout.LayoutParams(-1, -1))
                    val chipText = if (skin.id == "subway") "3D 적용됨 · 탭해서 출발 테스트" else "3D 실사 적용됨 · 탭해서 연출 테스트"
                    previewFrame.addView(
                        badgePill(chipText, 0xCC0F172A.toInt(), 0xFFF8FAFC.toInt()),
                        FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                            rightMargin = dp(10)
                            bottomMargin = dp(10)
                        }
                    )
                } else {
                    val fallback = HorizonSkinView(this@V1HomeActivity).apply {
                        setAtmosphere(at)
                        setSkin(skin)
                    }
                    previewFrame.addView(fallback, FrameLayout.LayoutParams(-1, -1))
                    previewFrame.addView(
                        badgePill("Phase 3B 디오라마 예정", 0xCC0F172A.toInt(), 0xFFCBD5E1.toInt()),
                        FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                            rightMargin = dp(10)
                            bottomMargin = dp(10)
                        }
                    )
                }
            }
            renderLivePreview()
            addView(previewFrame, LinearLayout.LayoutParams(-1, dp(220)).apply { bottomMargin = dp(12) })

            val skinGrid = LinearLayout(this@V1HomeActivity).apply { orientation = LinearLayout.VERTICAL }
            fun renderSkinGrid() {
                skinGrid.removeAllViews()
                val items = VenueSkinPresets.all
                var idx = 0
                while (idx < items.size) {
                    val row = LinearLayout(this@V1HomeActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    for (col in 0 until 2) {
                        val pos = idx + col
                        if (pos < items.size) {
                            val p = items[pos]
                            val isSelected = (skin.id == p.id)
                            val has3d = (StageLayoutSpecs.forSkin(p.id) != null)
                            val baseLabel = if (SkinMatchResolver.trademarkSafeMode) SkinMatchResolver.safeLabel(p) else p.title
                            val displayLabel = if (has3d) "$baseLabel · 3D" else baseLabel

                            val tile = TextView(this@V1HomeActivity).apply {
                                text = displayLabel
                                textSize = 12.5f
                                gravity = Gravity.CENTER
                                maxLines = 1
                                setTypeface(typeface, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                                setTextColor(
                                    when {
                                        isSelected -> Color.WHITE
                                        has3d -> 0xFF93C5FD.toInt()
                                        else -> 0xFFCBD5E1.toInt()
                                    }
                                )
                                minHeight = dp(42)
                                setPadding(dp(10), dp(9), dp(10), dp(9))
                                background = ripplePill(
                                    fill = if (isSelected) colAccentBlue else colChipIdleDark,
                                    radiusDp = 12f,
                                    strokeColor = if (isSelected) colAccentBlue else if (has3d) 0x663182F6 else colChipStrokeDark,
                                    strokeDp = 1f
                                )
                                isClickable = true
                                isFocusable = true
                                setOnClickListener {
                                    runCatching { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                                    skin = p
                                    uiPrefs.edit()
                                        .putBoolean("manual_skin_preview", true)
                                        .putString("selected_skin_id", p.id)
                                        .apply()
                                    renderSkinGrid()
                                    renderLivePreview()
                                }
                            }
                            row.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply {
                                if (col == 0) rightMargin = dp(4) else leftMargin = dp(4)
                            })
                        } else {
                            row.addView(View(this@V1HomeActivity), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(4) })
                        }
                    }
                    skinGrid.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
                    idx += 2
                }
            }
            renderSkinGrid()
            addView(skinGrid)

            addView(
                pillButton("선택한 스킨으로 홈에서 바로 보기", primary = true) {
                    uiPrefs.edit()
                        .putBoolean("manual_skin_preview", true)
                        .putString("selected_skin_id", skin.id)
                        .apply()
                    showTab("홈")
                },
                LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(6)
                    bottomMargin = dp(16)
                }
            )

            addView(dividerView(true))

            addView(txt("시간대", 13f, 0xFFCBD5E1.toInt(), bold = true).apply { setPadding(0, dp(10), 0, dp(8)) })
            addView(
                segmentedBar(
                    options = listOf("자동" to "auto", "낮" to "day", "노을" to "sunset", "밤" to "night"),
                    currentValue = { uiPrefs.getString("time_mode", "auto") }
                ) { v ->
                    uiPrefs.edit().putString("time_mode", v ?: "auto").apply()
                    renderLivePreview()
                }
            )

            addView(txt("테마", 13f, 0xFFCBD5E1.toInt(), bold = true).apply { setPadding(0, dp(14), 0, dp(8)) })
            addView(
                segmentedBar(
                    options = listOf("자동" to "auto", "라이트" to "light", "다크" to "dark"),
                    currentValue = { uiPrefs.getString("theme_mode", "auto") }
                ) { v ->
                    uiPrefs.edit().putString("theme_mode", v ?: "auto").apply()
                    renderLivePreview()
                }
            )

            addView(txt("연결 상태 미리보기", 13f, 0xFFCBD5E1.toInt(), bold = true).apply { setPadding(0, dp(14), 0, dp(8)) })
            addView(
                segmentedBar(
                    options = listOf(
                        "실제" to null,
                        "대기" to ConnectionVisualState.IDLE.name,
                        "탐색" to ConnectionVisualState.SCANNING.name,
                        "안심" to ConnectionVisualState.SECURE_CONNECTED.name,
                        "주의" to ConnectionVisualState.OPEN_WARNING.name
                    ),
                    currentValue = { previewState?.name }
                ) { name ->
                    previewState = name?.let { ConnectionVisualState.valueOf(it) }
                    renderLivePreview()
                }
            )
        }

        // Section 2: Daily Switches
        section("일상 설정") {
            val switchMeta = listOf(
                Triple("수동 스킨 미리보기 모드", "실제 Wi-Fi와 무관하게 위에서 고른 스킨을 홈에 고정", "manual_skin_preview"),
                Triple("상표 안전 모드", "공개 브랜드명·로고 대신 중립 안전 라벨 표시", "상표 안전 모드"),
                Triple("자동연결 활성화", "신뢰된 공공·교통 Wi-Fi 우선 제안 유지", "자동연결 활성화"),
                Triple("상태 안내 알림", "연결 및 개방형 보안 주의 안내 표시", "상태 안내 알림")
            )
            switchMeta.forEachIndexed { idx, (titleText, descText, prefKey) ->
                val defaultVal = (prefKey != "manual_skin_preview")
                val row = LinearLayout(this@V1HomeActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, dp(8))
                }
                val leftCol = LinearLayout(this@V1HomeActivity).apply { orientation = LinearLayout.VERTICAL }
                leftCol.addView(txt(titleText, 14f, 0xFFF1F5F9.toInt(), bold = true))
                leftCol.addView(txt(descText, 11.5f, 0xFF8B95A1.toInt()).apply { setPadding(0, dp(2), 0, 0) })
                row.addView(leftCol, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(12) })

                val sw = Switch(this@V1HomeActivity).apply {
                    isChecked = uiPrefs.getBoolean(prefKey, defaultVal)
                    setOnCheckedChangeListener { _, v ->
                        uiPrefs.edit().putBoolean(prefKey, v).apply()
                        if (prefKey == "상표 안전 모드") {
                            SkinMatchResolver.trademarkSafeMode = v
                            settingsMiniDiorama?.setTrademarkSafeMode(v)
                        } else if (prefKey == "manual_skin_preview" && !v) {
                            SkinMatchResolver.clearManualChipOverride()
                        }
                    }
                }
                row.addView(sw)
                addView(row)
                if (idx < switchMeta.lastIndex) addView(dividerView(true))
            }
        }

        // Section 3: Developer & Diagnostics
        section("개발자 · 진단 도구", "권한·BSSID·GPS 스냅샷 및 기존 진단 화면") {
            addView(
                pillButton("기존 개발자 진단 화면 열기") {
                    startActivity(Intent(this@V1HomeActivity, MainActivity::class.java))
                },
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            )

            snapshotButton = pillButton("권한·BSSID·GPS 1회 스냅샷 복사") {
                if (snapshotInProgress) return@pillButton
                snapshotInProgress = true
                snapshotButton.isEnabled = false
                snapshotButton.text = "스냅샷 수집 중... (최대 8초)"
                snapshotCancellation = DeveloperDiagnosticsController(this@V1HomeActivity)
                    .collectSnapshotAsync(currentInsets) { safe ->
                        snapshotCancellation = null
                        snapshotInProgress = false
                        if (!isFinishing && !isDestroyed) {
                            val cleaned = LogRedactor.clean(safe)
                            snapshotOutput.text = cleaned
                            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("Masked diagnostics", cleaned))
                            Toast.makeText(this@V1HomeActivity, "마스킹된 스냅샷을 복사했습니다.", Toast.LENGTH_SHORT).show()
                            snapshotButton.isEnabled = true
                            snapshotButton.text = "권한·BSSID·GPS 1회 스냅샷 복사"
                        }
                    }
            }
            addView(snapshotButton, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

            snapshotOutput = txt("스냅샷 결과가 여기에 표시됩니다.", 11f, 0xFFCBD5E1.toInt()).apply {
                typeface = Typeface.MONOSPACE
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            val outScroll = ScrollView(this@V1HomeActivity).apply {
                background = roundedBg(0xFF0B0E14.toInt(), 12f, 0xFF232B38.toInt(), 1f)
                addView(snapshotOutput)
            }
            addView(outScroll, LinearLayout.LayoutParams(-1, dp(165)))
        }

        body.addView(
            txt("KRWiFi v1.0 · Phase 3A Real Architectural 5-Stage Suite", 11.5f, 0xFF64748B.toInt()).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(16))
            },
            LinearLayout.LayoutParams(-1, -2)
        )
    }

    override fun onResume() {
        super.onResume()
        pulse?.resumeAnimations()
        dioramaView?.resumeAnimations()
        settingsMiniDiorama?.resumeAnimations()
        if (currentTab == "홈") refreshHomeFromWifi(isSyncing)
    }

    private fun cancelSnapshotCollection() {
        snapshotCancellation?.cancel()
        snapshotCancellation = null
        snapshotInProgress = false
        if (::snapshotButton.isInitialized) {
            snapshotButton.isEnabled = true
            snapshotButton.text = "권한·BSSID·GPS 1회 스냅샷 복사"
        }
    }

    override fun onPause() {
        cancelSnapshotCollection()
        pulse?.stop()
        dioramaView?.pauseAnimations()
        settingsMiniDiorama?.pauseAnimations()
        super.onPause()
    }

    override fun onDestroy() {
        cancelSnapshotCollection()
        pulse?.stop()
        dioramaView?.stop()
        settingsMiniDiorama?.stop()
        super.onDestroy()
    }
}
