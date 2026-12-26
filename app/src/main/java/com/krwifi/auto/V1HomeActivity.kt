package com.krwifi.auto

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.wifi.SupplicantState
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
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
    private var homeHeaderWrap: LinearLayout? = null
    private var homeDockWrap: FrameLayout? = null
    private lateinit var snapshotOutput: TextView
    private lateinit var snapshotButton: Button
    private var snapshotCancellation: android.os.CancellationSignal? = null
    private var snapshotInProgress = false
    private var currentInsets: WindowInsets? = null
    private var currentTab = "홈"
    private val log = StringBuilder()
    private val shizuku by lazy { ShizukuBridge { appendLog(it) } }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun dark() = if (currentTab == "설정") true else uiPrefs.getString("theme_mode", "auto")?.let {
        when (it) {
            "light" -> false
            "dark" -> true
            else -> (resources.configuration.uiMode and 0x30) == 0x20
        }
    } ?: false

    private fun txt(
        s: String,
        size: Float = 14f,
        color: Int = if (dark()) 0xfff3f4f6.toInt() else 0xff111827.toInt()
    ) = TextView(this@V1HomeActivity).apply {
        text = s
        textSize = size
        setTextColor(color)
    }

    private fun button(s: String, fn: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        setOnClickListener { fn() }
        minHeight = dp(44)
    }

    private fun card() = LinearLayout(this@V1HomeActivity).apply {
        orientation = 1
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(0xff1c222d.toInt())
        }
    }

    private fun chip(s: String, active: Boolean = false, activeColor: Int = 0xff2563eb.toInt(), fn: () -> Unit) =
        TextView(this@V1HomeActivity).apply {
            text = s
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setTextColor(if (active) Color.WHITE else if (dark()) 0xffdbe4ee.toInt() else 0xff344054.toInt())
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(if (active) activeColor else if (dark()) 0xff303a49.toInt() else 0xffe8eef5.toInt())
            }
            setOnClickListener { fn() }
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
        pulse?.stop()
        pulse = null
        homeHeaderWrap = null
        homeDockWrap = null
        warningBadge = null

        root = LinearLayout(this@V1HomeActivity).apply {
            orientation = 1
            setBackgroundColor(if (dark()) 0xff12161e.toInt() else 0xfff7f9fc.toInt())
            if (tab != "홈") setPadding(dp(20), 0, dp(20), 0) else setPadding(0, 0, 0, 0)
        }

        // Branch insets by tab so "홈" remains 100% full-bleed edge-to-edge without padding overwrite!
        root.setOnApplyWindowInsetsListener { v, ins ->
            currentInsets = ins
            val bars = ins.getInsets(WindowInsets.Type.systemBars())
            if (currentTab == "홈") {
                v.setPadding(0, 0, 0, 0)
                homeHeaderWrap?.setPadding(dp(20), bars.top + dp(12), dp(20), dp(8))
                homeDockWrap?.setPadding(dp(20), 0, dp(20), bars.bottom + dp(12))
            } else {
                v.setPadding(dp(20), bars.top, dp(20), 0)
                (dock.parent as? View)?.let { container ->
                    (container.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                        lp.bottomMargin = bars.bottom + dp(8)
                        container.layoutParams = lp
                    }
                }
                if (::scroll.isInitialized) scroll.setPadding(0, 0, 0, dp(92) + bars.bottom)
            }
            ins
        }

        dock = GlassDockView(this@V1HomeActivity).apply { applyTheme(dark()) }

        if (tab != "홈") {
            root.addView(txt("공공 Wi-Fi", 23f).apply {
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(10), 0, dp(2))
            })
            root.addView(
                txt(
                    when (tab) {
                        "목록" -> "장소별 Wi-Fi 사용 방법"
                        else -> "앱 동작과 화면 설정"
                    }, 12f, 0xff8290a0.toInt()
                ).apply { setPadding(0, 0, 0, dp(10)) }
            )
            body = LinearLayout(this@V1HomeActivity).apply { orientation = 1 }
            scroll = ScrollView(this@V1HomeActivity).apply {
                clipToPadding = false
                isFillViewport = false
                addView(body)
            }
            root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            populateDock(tab, dark())
            val dockWrap = LinearLayout(this@V1HomeActivity).apply {
                gravity = Gravity.CENTER
                addView(dock, LinearLayout.LayoutParams(-1, dp(60)))
            }
            root.addView(dockWrap)
        }

        setContentView(root)
        when (tab) {
            "홈" -> home()
            "목록" -> listing()
            else -> settings()
        }
        root.requestApplyInsets()
    }

    private fun populateDock(activeTab: String, isDarkDock: Boolean) {
        dock.removeAllViews()
        dock.applyTheme(isDarkDock)
        listOf("홈", "목록", "설정").forEach { label ->
            val b = TextView(this@V1HomeActivity).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 14f
                setTypeface(typeface, if (activeTab == label) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(
                    if (activeTab == label) 0xff2563eb.toInt()
                    else if (isDarkDock) Color.WHITE
                    else 0xff344054.toInt()
                )
                setOnClickListener { showTab(label) }
            }
            dock.addView(b, LinearLayout.LayoutParams(0, dp(60), 1f))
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
        return if (uiPrefs.getBoolean("manual_skin_preview", false)) skin
        else SkinMatchResolver.resolveSkin(ssid, null)
    }

    private fun statusSubtitleFor(state: ConnectionVisualState, ssid: String?): String = when (state) {
        ConnectionVisualState.IDLE -> "중앙 출입문을 탭해 공공 Wi-Fi 연결"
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
            connectionLabel.text = statusSubtitleFor(displayed, currentLiveSsid)
            val isNight = resolveAtmosphere().let { it.dark || it.stars }
            connectionLabel.setTextColor(
                when {
                    displayed == ConnectionVisualState.OPEN_WARNING -> 0xfff59e0b.toInt()
                    isNight -> 0xffcbd5e1.toInt()
                    else -> 0xff334155.toInt()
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
            // In manual preview mode, tapping the central 112dp target lets the user experience the full PSD/2-car/signboard cycle immediately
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
        skin = initialSkin

        root.removeAllViews()
        root.setPadding(0, 0, 0, 0)
        root.setBackgroundColor(if (isNight) 0xff131b29.toInt() else 0xfff2efe9.toInt())

        val scene = FrameLayout(this@V1HomeActivity)
        val stageManifest = StageLayoutSpecs.forSkin(initialSkin.id)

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

            // 112dp x 112dp transparent central click target positioned cleanly over the doorway
            val centerTarget = View(this@V1HomeActivity).apply {
                isClickable = true
                isFocusable = true
                contentDescription = "공공 Wi-Fi 연결 및 열차 연출"
                setOnClickListener { triggerPrimaryWifiAction(it) }
                setOnLongClickListener {
                    stage.triggerDepartureCycle()
                    true
                }
            }
            scene.addView(
                centerTarget,
                FrameLayout.LayoutParams(dp(112), dp(112), Gravity.CENTER).apply {
                    topMargin = dp(42)
                }
            )
        } else {
            // Fallback for non-migrated skins (preserves protected AtmosphereViews 100%)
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

        // Top 2-tier modular chassis (18sp Bold + 12sp Medium, zero clutter, 20dp horizontal padding)
        val headerWrap = LinearLayout(this@V1HomeActivity).apply {
            orientation = 1
            setPadding(dp(20), dp(16), dp(20), dp(8))
        }
        homeHeaderWrap = headerWrap

        val titleRow = LinearLayout(this@V1HomeActivity).apply {
            orientation = 0
            gravity = Gravity.CENTER_VERTICAL
        }
        val activeLine = SkinMatchResolver.resolveSubwayLine(currentLiveSsid)
        val headerTitle = if (initialSkin.id == "subway") {
            if (SkinMatchResolver.trademarkSafeMode) "${SkinMatchResolver.safeLabel(initialSkin)} · ${activeLine.shortBadge}"
            else "${initialSkin.title} · ${activeLine.title}"
        } else {
            if (SkinMatchResolver.trademarkSafeMode) SkinMatchResolver.safeLabel(initialSkin) else initialSkin.title
        }

        venueLabel = txt(headerTitle, 18f).apply {
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (isNight) 0xfff8fafc.toInt() else 0xff0f172a.toInt())
        }
        titleRow.addView(venueLabel, LinearLayout.LayoutParams(0, -2, 1f))

        // Mandatory OPEN_WARNING badge (#F59E0B)
        val badge = TextView(this@V1HomeActivity).apply {
            text = "보안 주의 · 개방형"
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xff111827.toInt())
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xfff59e0b.toInt())
            }
            visibility = if (displayed == ConnectionVisualState.OPEN_WARNING) View.VISIBLE else View.GONE
        }
        warningBadge = badge
        titleRow.addView(badge)
        headerWrap.addView(titleRow)

        connectionLabel = txt(
            statusSubtitleFor(displayed, currentLiveSsid),
            12f,
            when {
                displayed == ConnectionVisualState.OPEN_WARNING -> 0xfff59e0b.toInt()
                isNight -> 0xffcbd5e1.toInt()
                else -> 0xff334155.toInt()
            }
        ).apply {
            setPadding(0, dp(3), 0, 0)
        }
        headerWrap.addView(connectionLabel)

        // Subway 12-line dynamic test chips (1~9호선 · 신분당 · 공항 · GTX-A)
        if (initialSkin.id == "subway") {
            val lineStripScroll = HorizontalScrollView(this@V1HomeActivity).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(10), 0, 0)
            }
            val lineStrip = LinearLayout(this@V1HomeActivity).apply { orientation = 0 }
            fun rebuildLineChips() {
                lineStrip.removeAllViews()
                val currentLineId = SkinMatchResolver.selectedSubwayLineId
                SubwayLinePalette.all.forEach { spec ->
                    val isSelected = spec.id == currentLineId
                    val pill = TextView(this@V1HomeActivity).apply {
                        text = spec.shortBadge
                        textSize = 11.5f
                        setTypeface(typeface, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                        setPadding(dp(11), dp(5), dp(11), dp(5))
                        setTextColor(
                            if (isSelected) Color.WHITE
                            else if (isNight) 0xffe2e8f0.toInt()
                            else 0xff1e293b.toInt()
                        )
                        background = GradientDrawable().apply {
                            cornerRadius = dp(14).toFloat()
                            setColor(
                                if (isSelected) spec.color
                                else if (isNight) 0x991e293b.toInt()
                                else 0xccf8fafc.toInt()
                            )
                            setStroke(dp(1), if (isSelected) spec.color else 0x4494a3b8)
                        }
                        setOnClickListener {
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

        // Overlay floating glass dock cleanly over the bottom edge of the full-bleed stage
        val oldParent = dock.parent as? ViewGroup
        oldParent?.removeView(dock)
        populateDock("홈", isNight)
        val dockWrap = FrameLayout(this@V1HomeActivity).apply {
            setPadding(dp(20), 0, dp(20), dp(12))
            addView(dock, FrameLayout.LayoutParams(-1, dp(60)))
        }
        homeDockWrap = dockWrap
        scene.addView(dockWrap, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        root.addView(scene, LinearLayout.LayoutParams(-1, -1))
    }

    private fun listing() {
        fun group(title: String, items: List<Profile>, mode: Int) {
            if (items.isEmpty()) return
            body.addView(txt(title, 17f).apply {
                setPadding(0, dp(16), 0, dp(8))
                setTypeface(typeface, Typeface.BOLD)
            })
            items.forEach { p ->
                body.addView(card().apply {
                    addView(txt(p.displayName.ifBlank { p.ssid }, 15f, Color.WHITE))
                    addView(txt(p.provider, 12f, 0xff9aa8b8.toInt()).apply { setPadding(0, dp(4), 0, dp(8)) })
                    val action = when (mode) {
                        0 -> "자동연결 대상으로 선택"
                        1 -> "비밀번호 복사"
                        else -> "개방형 · 보안 주의"
                    }
                    addView(button(action) {
                        when (mode) {
                            0 -> {
                                selected.add(p.id)
                                prefs.edit().putStringSet("selected", selected).apply()
                                Toast.makeText(
                                    this@V1HomeActivity,
                                    "선택 저장 완료. 설정에서 기존 동기화 화면을 열어 실행하세요.",
                                    Toast.LENGTH_LONG
                                ).show()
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
                    })
                }.also { it.setPadding(dp(14), dp(12), dp(14), dp(12)) })
            }
        }
        group("바로 자동연결되는 곳", profiles.filter { it.tier <= 2 && it.authType != "OPEN" }, 0)
        val passwords = profiles.filter {
            it.tier == 3 && (!it.effectivePassword().isNullOrBlank() || !it.identity.isNullOrBlank())
        }
        group("비밀번호 복사해서 쓰는 곳", if (passwordExpanded) passwords else passwords.take(4), 1)
        if (passwords.size > 4) {
            body.addView(button(if (passwordExpanded) "접기" else "더보기") {
                passwordExpanded = !passwordExpanded
                showTab("목록")
            })
        }
        val opens = profiles.filter { it.tier == 4 || it.authType == "OPEN" }
        body.addView(txt("비밀번호 없는 열린 와이파이", 17f).apply {
            setPadding(0, dp(16), 0, dp(8))
            setTypeface(typeface, Typeface.BOLD)
        })
        body.addView(txt("개방형 네트워크는 암호화되지 않을 수 있습니다.", 12f, 0xfff59e0b.toInt()))
        if (openExpanded) group("보안 주의 · 자동 연결하지 않음", opens, 2)
        body.addView(button(if (openExpanded) "열린 와이파이 접기" else "열린 와이파이 목록 보기") {
            openExpanded = !openExpanded
            showTab("목록")
        })
    }

    private fun settings() {
        body.setPadding(0, 0, 0, dp(12))
        fun section(title: String, content: LinearLayout.() -> Unit) {
            val c = card()
            c.addView(txt(title, 16f, Color.WHITE).apply {
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, dp(10))
            })
            c.content()
            body.addView(c)
            body.addView(View(this@V1HomeActivity), LinearLayout.LayoutParams(1, dp(12)))
        }
        section("일상 설정") {
            listOf("자동연결 활성화", "상표 안전 모드", "상태 안내 알림").forEach { label ->
                addView(Switch(this@V1HomeActivity).apply {
                    text = label
                    setTextColor(Color.WHITE)
                    isChecked = uiPrefs.getBoolean(label, true)
                    setOnCheckedChangeListener { _, v ->
                        uiPrefs.edit().putBoolean(label, v).apply()
                        if (label == "상표 안전 모드") {
                            SkinMatchResolver.trademarkSafeMode = v
                            dioramaView?.setTrademarkSafeMode(v)
                        }
                    }
                })
            }
            addView(Switch(this@V1HomeActivity).apply {
                text = "수동 스킨 미리보기 모드"
                setTextColor(Color.WHITE)
                isChecked = uiPrefs.getBoolean("manual_skin_preview", false)
                setOnCheckedChangeListener { _, enabled ->
                    uiPrefs.edit().putBoolean("manual_skin_preview", enabled).apply()
                    if (!enabled) SkinMatchResolver.clearManualChipOverride()
                    showTab("홈")
                }
            })
        }
        section("스킨 11종 · 주야간 미리보기") {
            val preview = HorizonSkinView(this@V1HomeActivity).apply {
                setAtmosphere(resolveAtmosphere())
                setSkin(skin)
                layoutParams = LinearLayout.LayoutParams(-1, dp(130))
            }
            addView(preview)
            VenueSkinPresets.all.forEach { p ->
                addView(chip(if (SkinMatchResolver.trademarkSafeMode) SkinMatchResolver.safeLabel(p) else p.title, skin.id == p.id) {
                    skin = p
                    preview.setSkin(p)
                    preview.setAtmosphere(resolveAtmosphere())
                    preview.invalidate()
                    uiPrefs.edit().putBoolean("manual_skin_preview", true).apply()
                })
            }
            addView(txt("시간대", 13f, 0xffcbd5e1.toInt()).apply { setPadding(0, dp(12), 0, dp(5)) })
            addView(LinearLayout(this@V1HomeActivity).apply {
                orientation = 0
                listOf("자동" to "auto", "낮" to "day", "노을" to "sunset", "밤" to "night").forEach { (l, v) ->
                    addView(chip(l, uiPrefs.getString("time_mode", "auto") == v) {
                        uiPrefs.edit().putString("time_mode", v).apply()
                        preview.setAtmosphere(resolveAtmosphere())
                        preview.invalidate()
                    })
                }
            })
            addView(txt("테마", 13f, 0xffcbd5e1.toInt()).apply { setPadding(0, dp(12), 0, dp(5)) })
            addView(LinearLayout(this@V1HomeActivity).apply {
                orientation = 0
                listOf("자동" to "auto", "라이트" to "light", "다크" to "dark").forEach { (l, v) ->
                    addView(chip(l, uiPrefs.getString("theme_mode", "auto") == v) {
                        uiPrefs.edit().putString("theme_mode", v).apply()
                        showTab("설정")
                    })
                }
            })
            addView(txt("버튼 상태 미리보기", 13f, 0xffcbd5e1.toInt()).apply { setPadding(0, dp(12), 0, dp(5)) })
            addView(LinearLayout(this@V1HomeActivity).apply {
                orientation = 0
                listOf(
                    "실제" to null,
                    "대기" to ConnectionVisualState.IDLE,
                    "탐색" to ConnectionVisualState.SCANNING,
                    "안심" to ConnectionVisualState.SECURE_CONNECTED,
                    "보안 주의" to ConnectionVisualState.OPEN_WARNING
                ).forEach { (l, v) ->
                    addView(chip(l, previewState == v) {
                        previewState = v
                        showTab("홈")
                    })
                }
            })
        }
        section("개발자 · 고급 옵션") {
            addView(button("기존 개발자 진단 화면 열기") {
                startActivity(Intent(this@V1HomeActivity, MainActivity::class.java))
            })
            snapshotButton = button("권한·BSSID·GPS 1회 스냅샷 복사") {
                if (snapshotInProgress) return@button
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
            addView(snapshotButton)
            snapshotOutput = txt("스냅샷 결과가 여기에 표시됩니다.", 11f, 0xffcbd5e1.toInt()).apply {
                typeface = Typeface.MONOSPACE
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(0xff0d1118.toInt())
                }
            }
            val outScroll = ScrollView(this@V1HomeActivity).apply { addView(snapshotOutput) }
            addView(outScroll, LinearLayout.LayoutParams(-1, dp(180)))
        }
        body.addView(txt("앱 버전 1.0 · Android Framework Views", 11f, 0xff8290a0.toInt()).apply {
            setPadding(0, dp(8), 0, dp(12))
        })
    }

    override fun onResume() {
        super.onResume()
        pulse?.resumeAnimations()
        dioramaView?.resumeAnimations()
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
        super.onPause()
    }

    override fun onDestroy() {
        cancelSnapshotCollection()
        pulse?.stop()
        dioramaView?.stop()
        super.onDestroy()
    }
}
