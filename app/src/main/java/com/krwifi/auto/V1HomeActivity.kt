package com.krwifi.auto

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * KRWiFi v2 Phase 2 Home Activity (Layout 2: Upper Showcase + Lower Thumb Zone, Method X).
 * - Band 1 (0..12%): Clean top bar (venue pill + settings gear).
 * - Band 2 (12..50%): Wide-open architectural photo showcase with 0% UI obstruction.
 * - Band 3 (52..85%): One-handed thumb-zone core column dynamically anchored >= 18dp above bottom sheet.
 * - Band 4..5 (86..100%): WRAP_CONTENT collapsed bottom sheet with zero text clipping.
 */
class V1HomeActivity : Activity() {

    private val selectionPrefs by lazy { getSharedPreferences("selection", 0) }
    private val domainPrefs by lazy { getSharedPreferences("local_domains", 0) }
    private val uiPrefs by lazy { getSharedPreferences("ui", 0) }

    private lateinit var controller: WifiConnectionController

    private var profiles: List<Profile> = emptyList()
    private val selectedIds = linkedSetOf<String>()
    private var nearbySignals: Map<String, Int> = emptyMap()
    private var dbSource: String = "내장"
    private var dbVersion: String = ""
    private var activeFilter: String = "전체"
    private var sheetExpanded: Boolean = false
    private var lastSnapshot: WifiConnectionController.LiveWifiSnapshot? = null
    private var pendingConnectAfterPermission = false
    private var timeMode: String = "auto" // "auto" | "day" | "night"

    // Persistent View References (created once in onCreate, never rebuilt via setContentView)
    private lateinit var rootContainer: FrameLayout
    private lateinit var backdropView: AmbientBackdropView
    private lateinit var topBar: LinearLayout
    private lateinit var venuePillDot: View
    private lateinit var venuePillLabel: TextView
    private lateinit var settingsBtn: FrameLayout

    private lateinit var coreColumn: LinearLayout
    private lateinit var coreButton: CoreWifiButtonView
    private lateinit var stateTitleView: TextView
    private lateinit var stateSubView: TextView
    private lateinit var helperChip: TextView

    private lateinit var sheetScrim: View
    private lateinit var sheetContainer: LinearLayout
    private lateinit var sheetHeader: LinearLayout
    private lateinit var sheetTitle: TextView
    private lateinit var sheetMeta: TextView
    private lateinit var sheetChevron: TextView
    private lateinit var sheetBody: LinearLayout
    private lateinit var filterRow: LinearLayout
    private lateinit var recommendBanner: LinearLayout
    private lateinit var profileListContainer: LinearLayout

    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var collapsedSheetHeightPx = 0

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float): Float = v * resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureEdgeToEdge()

        selectedIds.addAll(selectionPrefs.getStringSet("selected", emptySet()).orEmpty())
        timeMode = uiPrefs.getString("time_mode", "auto") ?: "auto"
        uiPrefs.getString("manual_venue_id", null)?.takeIf { it.isNotBlank() }?.let { savedId ->
            SkinMatchResolver.setManualChipOverride(savedId, null)
        }

        controller = WifiConnectionController(this) { msg ->
            android.util.Log.i("KRWiFiV2", msg)
        }

        buildViewHierarchyOnce()
        setContentView(rootContainer)

        loadProfiles(forceRemote = false)
        Scheduler.schedule(this)
    }

    override fun onStart() {
        super.onStart()
        controller.startObserving { snapshot ->
            applyLiveSnapshot(snapshot)
        }
        refreshNearbySignals()
    }

    override fun onStop() {
        controller.stopObserving()
        super.onStop()
    }

    override fun onDestroy() {
        backdropView.release()
        controller.shutdown()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (sheetExpanded) {
            setSheetExpanded(false)
            return
        }
        super.onBackPressed()
    }

    private fun isNightNow(): Boolean = when (timeMode) {
        "day" -> false
        "night" -> true
        else -> {
            val hour = runCatching {
                ZonedDateTime.now(ZoneId.of("Asia/Seoul")).hour
            }.getOrDefault(12)
            hour < 6 || hour >= 18
        }
    }

    @Suppress("DEPRECATION")
    private fun configureEdgeToEdge() {
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.decorView.post {
            window.insetsController?.setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }
    }

    private fun buildViewHierarchyOnce() {
        val density = resources.displayMetrics.density

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(OptionATokens.BG_BASE)
        }

        // Layer 1: Architectural Photo Backdrop (Layout 2 focal scrim + 350ms crossfade)
        backdropView = AmbientBackdropView(this)
        rootContainer.addView(
            backdropView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Layer 2: Band 1 Clean Top Bar (Venue Pill + Settings Gear ONLY; zero debug UI)
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(10))
        }

        val venuePill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(9), dp(16), dp(9))
            background = OptionATokens.pillDrawable(density)
        }
        venuePillDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(OptionATokens.ACCENT_IDLE)
            }
        }
        venuePill.addView(venuePillDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply {
            marginEnd = dp(8)
        })
        venuePillLabel = TextView(this).apply {
            text = "주변 공간 대기 중"
            textSize = 13f
            setTextColor(OptionATokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        venuePill.addView(venuePillLabel)
        topBar.addView(venuePill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        settingsBtn = FrameLayout(this).apply {
            background = OptionATokens.pillDrawable(density)
            isClickable = true
            isFocusable = true
            contentDescription = "설정"
            addView(
                SettingsGearIconView(this@V1HomeActivity),
                FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            )
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                openSettingsSheet()
            }
        }
        topBar.addView(settingsBtn, LinearLayout.LayoutParams(dp(44), dp(44)))

        rootContainer.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        // Layer 3: Band 3 Lower Thumb-Zone Core Column (opens Band 2 12..50% for pure photo showcase)
        coreColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), 0, dp(20), 0)
        }

        coreButton = CoreWifiButtonView(this).apply {
            setOnClickListener { onCoreButtonTapped() }
        }
        coreColumn.addView(coreButton, LinearLayout.LayoutParams(dp(156), dp(156)))

        stateTitleView = TextView(this).apply {
            text = "공공 Wi-Fi 대기 중"
            textSize = 19f
            setTextColor(OptionATokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setShadowLayer(dpf(8f), 0f, dpf(2f), 0xCC000000.toInt())
        }
        coreColumn.addView(
            stateTitleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        )

        stateSubView = TextView(this).apply {
            text = "중앙 버튼을 탭해 자동연결을 시작하세요"
            textSize = 13f
            setTextColor(OptionATokens.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(dpf(6f), 0f, dpf(1f), 0xCC000000.toInt())
        }
        coreColumn.addView(
            stateSubView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        )

        // Reserved height slot (INVISIBLE when inactive) prevents vertical button jumping on state change
        helperChip = TextView(this).apply {
            text = "위치 권한 허용해 현재 SSID · 장소 자동 감지"
            visibility = View.INVISIBLE
            isClickable = false
            textSize = 12f
            setTextColor(OptionATokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = OptionATokens.pillDrawable(
                density,
                fillColor = 0xD9141B26.toInt(),
                strokeColor = OptionATokens.BORDER_STRONG
            )
            gravity = Gravity.CENTER
        }
        coreColumn.addView(
            helperChip,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        )

        rootContainer.addView(
            coreColumn,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply { bottomMargin = dp(114) }
        )

        // Sync backdrop focal scrim & state halo directly to coreButton's real on-screen Y coordinate
        coreColumn.addOnLayoutChangeListener { _, _, top, _, _, _, _, _, _ ->
            val btnTop = top + coreButton.top.toFloat()
            val btnCenter = btnTop + coreButton.height * 0.5f
            if (btnCenter > 0f) {
                backdropView.setCoreFocalAnchor(btnCenter, btnTop)
            }
        }

        // Layer 4: Scrim behind expanded bottom sheet
        sheetScrim = View(this).apply {
            setBackgroundColor(0x99000000.toInt())
            visibility = View.GONE
            setOnClickListener { setSheetExpanded(false) }
        }
        rootContainer.addView(
            sheetScrim,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Layer 5: Band 5 Bottom Sheet (WRAP_CONTENT collapsed -> zero clipping; expandable card list)
        sheetContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(OptionATokens.SURFACE_SHEET)
                setStroke(dp(1), OptionATokens.BORDER_GLASS)
                val r = dpf(24f)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }

        val handleBar = View(this).apply {
            background = GradientDrawable().apply {
                setColor(0x55FFFFFF)
                cornerRadius = dpf(99f)
            }
        }
        sheetContainer.addView(
            handleBar,
            LinearLayout.LayoutParams(dp(38), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(10)
            }
        )

        sheetHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(14))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                setSheetExpanded(!sheetExpanded)
            }
        }

        val headerTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sheetTitle = TextView(this).apply {
            text = "주변 · 등록 공공 Wi-Fi"
            textSize = 15f
            setTextColor(OptionATokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
        }
        sheetMeta = TextView(this).apply {
            text = "프로필 불러오는 중..."
            textSize = 12f
            setTextColor(OptionATokens.TEXT_MUTED)
            setSingleLine(true)
        }
        headerTextCol.addView(sheetTitle)
        headerTextCol.addView(sheetMeta, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(3) })

        sheetHeader.addView(headerTextCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        sheetChevron = TextView(this).apply {
            text = "열기 ▲"
            textSize = 12f
            setTextColor(OptionATokens.TEXT_SECONDARY)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = OptionATokens.pillDrawable(density, fillColor = OptionATokens.SURFACE_CARD)
        }
        sheetHeader.addView(sheetChevron)
        sheetContainer.addView(sheetHeader)

        // Dynamically lock coreColumn >= 18dp above the actual collapsed bottom sheet height (font-scale safe)
        sheetContainer.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            if (!sheetExpanded) {
                val measured = bottom - top
                if (measured > 0 && measured != collapsedSheetHeightPx) {
                    collapsedSheetHeightPx = measured
                    applyCoreThumbAnchor()
                }
            }
        }

        // Expandable Body
        sheetBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        val filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(20), 0, dp(20), dp(10))
            clipToPadding = false
        }
        filterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filterScroll.addView(filterRow)
        sheetBody.addView(filterScroll)

        // Quick Recommend Banner (shown when 0 profiles selected)
        recommendBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = OptionATokens.glassCardDrawable(
                density,
                fillColor = 0xD9172554.toInt(),
                strokeColor = 0x5560A5FA,
                radiusDp = 16f
            )
            visibility = View.GONE
        }
        val recTitle = TextView(this).apply {
            text = "선택된 공공 Wi-Fi가 없습니다"
            textSize = 13f
            setTextColor(OptionATokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
        }
        val recSub = TextView(this).apply {
            text = "공식 확인된 기본 공공 Wi-Fi를 한 번에 선택할 수 있습니다."
            textSize = 12f
            setTextColor(OptionATokens.TEXT_SECONDARY)
        }
        val recBtn = TextView(this).apply {
            text = "기본 공공 Wi-Fi 3종 원탭 선택"
            textSize = 12f
            setTextColor(OptionATokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = OptionATokens.pillDrawable(
                density,
                fillColor = OptionATokens.ACCENT_IDLE,
                strokeColor = 0x44FFFFFF
            )
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                selectDefaultStarterProfiles()
            }
        }
        recommendBanner.addView(recTitle)
        recommendBanner.addView(recSub, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(3) })
        recommendBanner.addView(recBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
        sheetBody.addView(
            recommendBanner,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(20)
                marginEnd = dp(20)
                bottomMargin = dp(10)
            }
        )

        val listScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
        }
        profileListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(2), dp(20), dp(20))
        }
        listScroll.addView(profileListContainer)
        sheetBody.addView(listScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        sheetContainer.addView(
            sheetBody,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        rootContainer.addView(
            sheetContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        // System Bars Inset Handling (Galaxy S24+ status & gesture navigation bar safe)
        rootContainer.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            topInsetPx = bars.top
            bottomInsetPx = bars.bottom
            topBar.setPadding(dp(20), topInsetPx + dp(12), dp(20), dp(10))
            applySheetGeometry()
            applyCoreThumbAnchor()
            insets
        }

        renderFilterChips()
    }

    private fun applyCoreThumbAnchor() {
        val lp = coreColumn.layoutParams as FrameLayout.LayoutParams
        val sheetH = if (collapsedSheetHeightPx > 0) collapsedSheetHeightPx else (dp(88) + bottomInsetPx)
        val desiredMargin = sheetH + dp(18)
        if (lp.bottomMargin != desiredMargin) {
            lp.bottomMargin = desiredMargin
            coreColumn.layoutParams = lp
        }
    }

    private fun applySheetGeometry() {
        val lp = sheetContainer.layoutParams as FrameLayout.LayoutParams
        val screenH = resources.displayMetrics.heightPixels
        if (sheetExpanded) {
            lp.height = (screenH * 0.66f).toInt().coerceAtLeast(dp(380))
            sheetContainer.setPadding(0, 0, 0, bottomInsetPx)
            sheetBody.visibility = View.VISIBLE
            sheetScrim.visibility = View.VISIBLE
            sheetChevron.text = "닫기 ▼"
        } else {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            sheetContainer.setPadding(0, 0, 0, bottomInsetPx + dp(6))
            sheetBody.visibility = View.GONE
            sheetScrim.visibility = View.GONE
            sheetChevron.text = "열기 ▲"
        }
        sheetContainer.layoutParams = lp
    }

    private fun setSheetExpanded(expanded: Boolean) {
        if (sheetExpanded == expanded) return
        sheetExpanded = expanded
        applySheetGeometry()
        if (expanded) {
            refreshNearbySignals()
            renderProfileCards()
        }
    }

    private fun onCoreButtonTapped() {
        val snap = lastSnapshot ?: controller.currentSnapshot()
        if (snap.isConnected) {
            controller.disconnectOneTap { result ->
                when (result) {
                    is WifiConnectionController.DisconnectResult.Disconnected -> {
                        toast("Wi-Fi 연결을 해제했습니다.")
                    }
                    is WifiConnectionController.DisconnectResult.RequiresSystemPanel -> {
                        openInternetDisconnectPanel()
                    }
                    is WifiConnectionController.DisconnectResult.Error -> {
                        toast("해제 요청 실패: ${result.message}")
                    }
                }
            }
            return
        }

        if (!snap.wifiEnabled) {
            toast("Wi-Fi가 꺼져 있습니다. 인터넷 패널에서 켜주세요.")
            openInternetDisconnectPanel()
            return
        }

        if (Build.VERSION.SDK_INT >= 33 && !controller.hasNearbyPermission()) {
            pendingConnectAfterPermission = true
            requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), REQ_NEARBY_WIFI)
            return
        }

        triggerConnect()
    }

    private fun triggerConnect() {
        controller.connectSelected(profiles, selectedIds, localDomainsMap()) { result ->
            when (result) {
                is WifiConnectionController.ConnectResult.Synced -> {
                    val extra = if (result.skippedEapDomainCount > 0) {
                        " (도메인 미입력 EAP ${result.skippedEapDomainCount}건 제외)"
                    } else ""
                    toast("자동연결 제안 ${result.count}개 활성화$extra")
                }
                is WifiConnectionController.ConnectResult.NoSelection -> {
                    toast("먼저 하단에서 연결할 Wi-Fi를 선택하세요.")
                    setSheetExpanded(true)
                }
                is WifiConnectionController.ConnectResult.NeedsEapDomain -> {
                    toast("${result.profile.ssid}: 로컬 서버 도메인 입력이 필요합니다.")
                    setSheetExpanded(true)
                    showDomainInputDialog(result.profile)
                }
                is WifiConnectionController.ConnectResult.Error -> {
                    toast(result.message)
                }
            }
        }
    }

    private fun applyLiveSnapshot(snap: WifiConnectionController.LiveWifiSnapshot) {
        lastSnapshot = snap
        val preset = SkinMatchResolver.resolveSkin(snap.rawSsid)
        val venueLabel = SkinMatchResolver.safeLabel(preset)
        val accent = OptionATokens.stateAccent(snap.visualState)

        backdropView.transitionTo(
            venueId = preset.id,
            state = snap.visualState,
            isNight = isNightNow(),
            animate = true
        )
        coreButton.setVisualState(snap.visualState, animate = true)

        venuePillLabel.text = venueLabel
        (venuePillDot.background as? GradientDrawable)?.setColor(accent)

        when (snap.visualState) {
            ConnectionVisualState.IDLE -> {
                stateTitleView.text = if (snap.wifiEnabled) "공공 Wi-Fi 대기 중" else "Wi-Fi 꺼짐"
                stateSubView.text = snap.statusHint ?: when {
                    !snap.wifiEnabled -> "Wi-Fi를 켜면 원탭 자동연결이 동작합니다"
                    selectedIds.isEmpty() -> "하단 목록에서 공공 Wi-Fi를 선택해 주세요"
                    else -> "선택된 ${selectedIds.size}개 프로필 · 버튼 1탭 연결"
                }
            }
            ConnectionVisualState.SCANNING -> {
                stateTitleView.text = "주변 공공 Wi-Fi 탐색 중"
                stateSubView.text = snap.statusHint ?: "OS 자동연결 제안을 등록하고 있습니다"
            }
            ConnectionVisualState.SECURE_CONNECTED -> {
                val ssidLabel = snap.displaySsid ?: "보안 Wi-Fi 연결됨"
                val sec = WifiConnectionController.securityLabel(snap.securityType)
                val sig = WifiConnectionController.signalLabel(snap.rssiDbm)
                stateTitleView.text = "안심 보안 연결"
                stateSubView.text = snap.statusHint
                    ?: listOfNotNull(ssidLabel, sec, sig.takeIf { it.isNotBlank() }).joinToString(" · ")
            }
            ConnectionVisualState.OPEN_WARNING -> {
                val ssidLabel = snap.displaySsid ?: "개방형 Wi-Fi 연결됨"
                val sig = WifiConnectionController.signalLabel(snap.rssiDbm)
                stateTitleView.text = "개방형 Wi-Fi 주의"
                stateSubView.text = snap.statusHint
                    ?: listOfNotNull(ssidLabel, "비암호화 망 · 민감 정보 주의", sig.takeIf { it.isNotBlank() }).joinToString(" · ")
            }
        }

        // Contextual Helper Chip (uses INVISIBLE when hidden so thumb-zone button never jumps)
        when {
            !snap.wifiEnabled -> {
                helperChip.visibility = View.VISIBLE
                helperChip.isClickable = true
                helperChip.text = "인터넷 패널에서 Wi-Fi 켜기"
                helperChip.setOnClickListener { openInternetDisconnectPanel() }
            }
            snap.ssidMasked && !controller.hasLocationPermission() -> {
                helperChip.visibility = View.VISIBLE
                helperChip.isClickable = true
                helperChip.text = "위치 권한 허용해 현재 SSID · 장소 자동 감지"
                helperChip.setOnClickListener {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQ_LOCATION)
                }
            }
            else -> {
                helperChip.visibility = View.INVISIBLE
                helperChip.isClickable = false
                helperChip.setOnClickListener(null)
            }
        }

        updateSheetSummary()
    }

    private fun updateSheetSummary() {
        val nearbyMatched = profiles.count { p ->
            val norm = SkinMatchResolver.normalizeSsid(p.ssid)
            norm != null && nearbySignals.containsKey(norm)
        }
        val parts = mutableListOf("선택 ${selectedIds.size}개", "전체 ${profiles.size}개")
        if (nearbyMatched > 0) parts.add(0, "주변 감지 ${nearbyMatched}개")
        sheetMeta.text = parts.joinToString(" · ")
        recommendBanner.visibility = if (selectedIds.isEmpty() && profiles.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun renderFilterChips() {
        val density = resources.displayMetrics.density
        filterRow.removeAllViews()
        val filters = listOf("전체", "보안", "개방", "교통", "공공", "브랜드")
        for (name in filters) {
            val active = name == activeFilter
            val chip = TextView(this).apply {
                text = name
                textSize = 12f
                setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (active) OptionATokens.TEXT_PRIMARY else OptionATokens.TEXT_MUTED)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = OptionATokens.pillDrawable(
                    density,
                    fillColor = if (active) OptionATokens.ACCENT_IDLE else OptionATokens.SURFACE_CARD,
                    strokeColor = if (active) 0x55FFFFFF else OptionATokens.BORDER_GLASS
                )
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    activeFilter = name
                    renderFilterChips()
                    renderProfileCards()
                }
            }
            filterRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) })
        }
    }

    private fun renderProfileCards() {
        val density = resources.displayMetrics.density
        profileListContainer.removeAllViews()
        val domains = localDomainsMap()

        val filtered = profiles.filter { p ->
            when (activeFilter) {
                "보안" -> p.authType != "OPEN"
                "개방" -> p.authType == "OPEN"
                "교통" -> p.category == "transit"
                "공공" -> p.category == "public" || p.category == "municipal"
                "브랜드" -> p.category == "brand"
                else -> true
            }
        }.sortedWith(
            compareByDescending<Profile> { p ->
                val norm = SkinMatchResolver.normalizeSsid(p.ssid)
                if (norm != null && nearbySignals.containsKey(norm)) 1 else 0
            }.thenByDescending { selectedIds.contains(it.id) }
                .thenBy { it.tier }
        )

        if (filtered.isEmpty()) {
            val empty = TextView(this).apply {
                text = "표시할 공공 Wi-Fi 프로필이 없습니다."
                textSize = 13f
                setTextColor(OptionATokens.TEXT_MUTED)
                setPadding(0, dp(24), 0, dp(24))
                gravity = Gravity.CENTER
            }
            profileListContainer.addView(empty)
            return
        }

        for (p in filtered) {
            val isCheckedNow = selectedIds.contains(p.id)
            val normSsid = SkinMatchResolver.normalizeSsid(p.ssid)
            val rssi = normSsid?.let { nearbySignals[it] }
            val localDomain = domains[p.id] ?: p.domainSuffix
            val needsDomain = p.authType == "EAP_PEAP" && p.tier == 3 && localDomain.isNullOrBlank()

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = OptionATokens.glassCardDrawable(
                    density,
                    fillColor = if (isCheckedNow) 0xD9192638.toInt() else OptionATokens.SURFACE_CARD,
                    strokeColor = if (isCheckedNow) 0x553B82F6 else OptionATokens.BORDER_GLASS,
                    radiusDp = 18f
                )
            }

            // Top row: SSID + Checkbox
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val ssidView = TextView(this).apply {
                text = p.ssid
                textSize = 15f
                setTextColor(OptionATokens.TEXT_PRIMARY)
                setTypeface(null, Typeface.BOLD)
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
            }
            val subView = TextView(this).apply {
                text = "${p.displayName} · ${p.provider}"
                textSize = 12f
                setTextColor(OptionATokens.TEXT_MUTED)
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
            }
            titleCol.addView(ssidView)
            titleCol.addView(subView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) })
            topRow.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val checkBox = CheckBox(this).apply {
                isChecked = isCheckedNow
                setOnCheckedChangeListener { btn, checked ->
                    btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    if (checked) selectedIds.add(p.id) else selectedIds.remove(p.id)
                    persistSelection()
                    updateSheetSummary()
                    lastSnapshot?.let { applyLiveSnapshot(it) }
                    renderProfileCards()
                }
            }
            topRow.addView(checkBox)
            card.addView(topRow)

            // Badge row
            val badgeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val (badgeText, badgeColor) = when {
                p.authType == "OPEN" -> "개방형 주의" to OptionATokens.ACCENT_OPEN_WARN
                p.authType == "WPA2_PSK" -> "WPA2 안심" to OptionATokens.ACCENT_SECURE
                needsDomain -> "로컬 도메인 필요" to OptionATokens.ACCENT_OPEN_WARN
                else -> "EAP 보안 준비됨" to OptionATokens.ACCENT_SECURE
            }
            badgeRow.addView(makeMiniBadge(badgeText, badgeColor))

            if (rssi != null) {
                badgeRow.addView(
                    makeMiniBadge("주변 감지 ${rssi}dBm", OptionATokens.ACCENT_SCANNING),
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(6) }
                )
            }
            card.addView(badgeRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })

            // Inline EAP helper row (for Tier 3 EAP profiles)
            if (p.authType == "EAP_PEAP" && p.tier == 3) {
                val actionRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val domainText = localDomain ?: "도메인 미입력"
                val domainBtn = TextView(this).apply {
                    text = if (needsDomain) "도메인 입력" else "도메인: $domainText"
                    textSize = 11f
                    setTextColor(OptionATokens.TEXT_PRIMARY)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(11), dp(6), dp(11), dp(6))
                    background = OptionATokens.pillDrawable(
                        density,
                        fillColor = 0x333B82F6,
                        strokeColor = 0x663B82F6
                    )
                    setOnClickListener { showDomainInputDialog(p) }
                }
                val copyBtn = TextView(this).apply {
                    text = "ID/PW 복사"
                    textSize = 11f
                    setTextColor(OptionATokens.TEXT_SECONDARY)
                    setPadding(dp(11), dp(6), dp(11), dp(6))
                    background = OptionATokens.pillDrawable(density, fillColor = OptionATokens.SURFACE_GLASS)
                    setOnClickListener {
                        val payload = "SSID: ${p.ssid}\nID: ${p.identity.orEmpty()}\nPW: ${p.effectivePassword().orEmpty()}"
                        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("KRWiFi", payload))
                        toast("${p.ssid} 계정 정보를 복사했습니다.")
                    }
                }
                actionRow.addView(domainBtn)
                actionRow.addView(copyBtn, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) })
                card.addView(actionRow, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) })
            }

            profileListContainer.addView(
                card,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            )
        }
    }

    private fun makeMiniBadge(label: String, color: Int): TextView {
        val density = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 11f
            setTextColor(color)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = OptionATokens.pillDrawable(
                density,
                fillColor = (color and 0x00FFFFFF) or (0x22 shl 24),
                strokeColor = (color and 0x00FFFFFF) or (0x55 shl 24)
            )
        }
    }

    private fun openSettingsSheet() {
        val density = resources.displayMetrics.density
        val scroll = ScrollView(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(20))
            setBackgroundColor(0xFF0F172A.toInt())
        }

        val header = TextView(this).apply {
            text = "설정 · 공간 배경 프리뷰"
            textSize = 17f
            setTextColor(OptionATokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
        }
        body.addView(header)

        val dbInfo = TextView(this).apply {
            text = "DB $dbVersion ($dbSource) · 등록 프로필 ${profiles.size}개"
            textSize = 12f
            setTextColor(OptionATokens.TEXT_MUTED)
        }
        body.addView(dbInfo, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4); bottomMargin = dp(14) })

        var dialogRef: AlertDialog? = null

        // Day / Night / Auto Segmented Control
        val timeLabel = TextView(this).apply {
            text = "시간대 분위기 (주간 · 야간 실사 전환)"
            textSize = 13f
            setTextColor(OptionATokens.TEXT_SECONDARY)
            setTypeface(null, Typeface.BOLD)
        }
        body.addView(timeLabel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        val segmentRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = OptionATokens.glassCardDrawable(
                density,
                fillColor = 0xFF0B1018.toInt(),
                strokeColor = OptionATokens.BORDER_GLASS,
                radiusDp = 14f
            )
        }
        val modes = listOf("auto" to "자동", "day" to "주간", "night" to "야간")
        for ((modeKey, modeTitle) in modes) {
            val active = timeMode == modeKey
            val seg = TextView(this).apply {
                text = modeTitle
                textSize = 12f
                setTextColor(if (active) OptionATokens.TEXT_PRIMARY else OptionATokens.TEXT_MUTED)
                setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(9), dp(8), dp(9))
                background = if (active) {
                    OptionATokens.glassCardDrawable(
                        density,
                        fillColor = OptionATokens.ACCENT_IDLE,
                        strokeColor = 0x44FFFFFF,
                        radiusDp = 10f
                    )
                } else null
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    timeMode = modeKey
                    uiPrefs.edit().putString("time_mode", modeKey).apply()
                    lastSnapshot?.let { snap -> applyLiveSnapshot(snap) }
                    dialogRef?.dismiss()
                }
            }
            segmentRow.addView(seg, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        body.addView(segmentRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) })

        // 2-Column Venue Skin Grid (isolated in Settings, never blocks real Wi-Fi actions)
        val gridLabel = TextView(this).apply {
            text = "장소 배경 선택 (실사 배경 적용: ● 표시)"
            textSize = 13f
            setTextColor(OptionATokens.TEXT_SECONDARY)
            setTypeface(null, Typeface.BOLD)
        }
        body.addView(gridLabel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        val nightFlag = isNightNow()
        val presets = VenueSkinPresets.all
        var i = 0
        while (i < presets.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0..1) {
                val idx = i + col
                if (idx < presets.size) {
                    val preset = presets[idx]
                    val hasPhoto = VenueThemeRegistry.hasDrawableAsset(this, preset.id, nightFlag)
                    val prefix = if (hasPhoto) "● " else ""
                    val tile = TextView(this).apply {
                        text = prefix + SkinMatchResolver.safeLabel(preset)
                        textSize = 12f
                        setTextColor(OptionATokens.TEXT_PRIMARY)
                        setTypeface(null, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        setPadding(dp(10), dp(12), dp(10), dp(12))
                        background = OptionATokens.glassCardDrawable(
                            density,
                            fillColor = OptionATokens.SURFACE_CARD,
                            strokeColor = (OptionATokens.venueAmbientTint(preset.id) and 0x00FFFFFF) or (0x99 shl 24),
                            radiusDp = 14f
                        )
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            SkinMatchResolver.setManualChipOverride(preset.id, lastSnapshot?.rawSsid)
                            uiPrefs.edit().putString("manual_venue_id", preset.id).apply()
                            lastSnapshot?.let { snap -> applyLiveSnapshot(snap) }
                            dialogRef?.dismiss()
                        }
                    }
                    row.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (col == 0) marginEnd = dp(8)
                    })
                } else {
                    row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                }
            }
            body.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
            i += 2
        }

        // Utility Actions (isolated from Home)
        body.addView(makeSettingsAction("장소 자동 감지로 복귀") {
            SkinMatchResolver.clearManualChipOverride()
            uiPrefs.edit().remove("manual_venue_id").apply()
            controller.refreshNow()
            toast("실시간 Wi-Fi 장소 자동 감지로 복귀했습니다.")
            dialogRef?.dismiss()
        })

        body.addView(makeSettingsAction("원격 Wi-Fi DB 새로고침") {
            loadProfiles(forceRemote = true)
            toast("원격 DB를 새로고침합니다.")
            dialogRef?.dismiss()
        })

        body.addView(makeSettingsAction("위치·근처 Wi-Fi 권한 확인") {
            val needed = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= 33 && !controller.hasNearbyPermission()) {
                needed.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            if (!controller.hasLocationPermission()) {
                needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (needed.isEmpty()) {
                toast("필수 권한이 모두 허용되어 있습니다.")
            } else {
                requestPermissions(needed.toTypedArray(), REQ_LOCATION)
            }
            dialogRef?.dismiss()
        })

        body.addView(makeSettingsAction("고급 검증 콘솔 열기 (Shizuku · TOFU · 로그)") {
            dialogRef?.dismiss()
            startActivity(Intent(this, MainActivity::class.java))
        })

        scroll.addView(body)
        val dlg = AlertDialog.Builder(this)
            .setView(scroll)
            .create()
        dialogRef = dlg
        dlg.show()
    }

    private fun makeSettingsAction(title: String, onClick: () -> Unit): TextView {
        val density = resources.displayMetrics.density
        return TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(OptionATokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = OptionATokens.glassCardDrawable(
                density,
                fillColor = OptionATokens.SURFACE_CARD,
                strokeColor = OptionATokens.BORDER_GLASS,
                radiusDp = 14f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onClick()
            }
        }
    }

    private fun showDomainInputDialog(profile: Profile) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(domainPrefs.getString(profile.id, "") ?: "")
            hint = "예: wifisecure.kr"
        }
        AlertDialog.Builder(this)
            .setTitle("${profile.ssid} · 서버 도메인")
            .setMessage("현장 AP 인증서의 SAN/CN과 일치하는 도메인을 입력하세요.")
            .setView(input)
            .setPositiveButton("저장") { _, _ ->
                val d = input.text.toString().trim().lowercase()
                val valid = d.length in 1..253 && d.matches(
                    Regex("(?i)^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$")
                )
                if (valid) {
                    domainPrefs.edit().putString(profile.id, d).apply()
                    selectedIds.add(profile.id)
                    persistSelection()
                    renderProfileCards()
                    updateSheetSummary()
                    toast("${profile.ssid} 로컬 도메인 저장 완료")
                } else {
                    toast("유효한 도메인 형식이 아닙니다.")
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun selectDefaultStarterProfiles() {
        val starterIds = setOf("seoul-open", "public-free", "seven-wifi")
        var added = 0
        for (p in profiles) {
            if (starterIds.contains(p.id)) {
                selectedIds.add(p.id)
                added++
            }
        }
        if (added == 0 && profiles.isNotEmpty()) {
            profiles.filter { it.tier == 2 || it.tier == 4 }.take(3).forEach { selectedIds.add(it.id) }
        }
        persistSelection()
        updateSheetSummary()
        renderProfileCards()
        lastSnapshot?.let { applyLiveSnapshot(it) }
        toast("기본 공공 Wi-Fi를 선택했습니다. 버튼으로 바로 연결하세요.")
    }

    private fun openInternetDisconnectPanel() {
        val opened = runCatching {
            startActivity(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
            true
        }.getOrDefault(false)
        if (!opened) {
            runCatching { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
        }
    }

    private fun loadProfiles(forceRemote: Boolean) {
        Thread {
            try {
                val loaded = ProfileRepository(this).load(forceRemote)
                val arr = loaded.json.getJSONArray("profiles")
                val parsed = ArrayList<Profile>(arr.length())
                for (i in 0 until arr.length()) {
                    parsed.add(Profile.from(arr.getJSONObject(i)))
                }
                runOnUiThread {
                    profiles = parsed
                    dbSource = loaded.source
                    dbVersion = loaded.json.optString("version")
                    parsed.filter { it.defaultEnabled && it.tier <= 2 }.forEach { selectedIds.add(it.id) }
                    persistSelection()
                    updateSheetSummary()
                    if (sheetExpanded) renderProfileCards()
                    lastSnapshot?.let { applyLiveSnapshot(it) }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    sheetMeta.text = "DB 로드 실패: ${e.message}"
                }
            }
        }.start()
    }

    private fun refreshNearbySignals() {
        Thread {
            val found = controller.scanNearbySsidSignals()
            runOnUiThread {
                nearbySignals = found
                updateSheetSummary()
                if (sheetExpanded) renderProfileCards()
            }
        }.start()
    }

    private fun persistSelection() {
        selectionPrefs.edit().putStringSet("selected", selectedIds.toSet()).apply()
    }

    private fun localDomainsMap(): Map<String, String> {
        return domainPrefs.all.mapNotNull { (k, v) ->
            (v as? String)?.takeIf { it.isNotBlank() }?.let { k to it }
        }.toMap()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        if (requestCode == REQ_NEARBY_WIFI && granted && pendingConnectAfterPermission) {
            pendingConnectAfterPermission = false
            triggerConnect()
        } else if (requestCode == REQ_LOCATION && granted) {
            controller.refreshNow()
            refreshNearbySignals()
        }
    }

    companion object {
        private const val REQ_NEARBY_WIFI = 201
        private const val REQ_LOCATION = 202
    }
}
