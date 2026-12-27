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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * KRWiFi Clean One UI Utility Home Activity (Phase 3 Pivot).
 * - Solid surface (#0D0F14) + subtle status gradient + 100% opaque rounded focus cards (#191D24).
 * - Top 1-line minimal vector venue chip (24dp Material Symbols style) + 48dp Settings gear.
 * - 100% opaque expandable Bottom Sheet (#161A22) + 72% modal dim scrim (zero bleed-through).
 * - Scrollable Settings sheet with bottom inset padding, zero colorful borders, collapsed Developer Tools.
 * - Everyday Korean UX writing + Opt-out default ON + Blocker 1/2/3 safety guards.
 * - Samsung One UI 24dp outer margins, M3 16dp card padding, 48dp min touch targets, 200% font scale safe.
 */
class V1HomeActivity : Activity() {

    private val selectionPrefs by lazy { getSharedPreferences("selection", 0) }
    private val domainPrefs by lazy { getSharedPreferences("local_domains", 0) }
    private val uiPrefs by lazy { getSharedPreferences("ui", 0) }

    private lateinit var controller: WifiConnectionController
    private val uiHandler = Handler(Looper.getMainLooper())
    private var debouncedAutoArmTask: Runnable? = null

    private var profiles: List<Profile> = emptyList()
    private val excludedIds = linkedSetOf<String>()
    private var autoArmEnabled: Boolean = true
    private var excludeOpenWifi: Boolean = false
    private var nearbySignals: Map<String, Int> = emptyMap()
    private var dbSource: String = "내장"
    private var dbVersion: String = ""
    private var activeFilter: String = "전체"
    private var sheetExpanded: Boolean = false
    private var lastSnapshot: WifiConnectionController.LiveWifiSnapshot? = null
    private var pendingConnectAfterPermission = false
    private var pendingAutoArmAfterPermission = false

    // Persistent Home Views
    private lateinit var rootContainer: FrameLayout
    private lateinit var surfaceBackdrop: OneUiSurfaceBackdropView
    private lateinit var topBar: LinearLayout
    private lateinit var venueIconView: VenueSymbolIconView
    private lateinit var venueLabelView: TextView
    private lateinit var settingsBtn: FrameLayout

    private lateinit var homeScroll: ScrollView
    private lateinit var statusIconView: OneUiStatusIconView
    private lateinit var stateTitleView: TextView
    private lateinit var stateSubView: TextView
    private lateinit var primaryActionBtn: TextView
    private lateinit var secondaryActionBtn: TextView

    private lateinit var summaryTitleView: TextView
    private lateinit var summarySubView: TextView

    // 100% Opaque Bottom Sheet + Scrim
    private lateinit var sheetScrim: View
    private lateinit var sheetContainer: LinearLayout
    private lateinit var sheetTitleView: TextView
    private lateinit var sheetMetaView: TextView
    private lateinit var sheetChevronView: TextView
    private lateinit var sheetBody: LinearLayout
    private lateinit var sheetOpenSwitch: Switch
    private lateinit var sheetResetBtn: TextView
    private lateinit var filterRow: LinearLayout
    private lateinit var profileListContainer: LinearLayout

    private var suppressSheetSwitchEvent = false
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var collapsedSheetHeightPx = 0

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureEdgeToEdge()

        autoArmEnabled = uiPrefs.getBoolean(KEY_AUTO_ARM_ENABLED, true)
        excludeOpenWifi = uiPrefs.getBoolean(KEY_EXCLUDE_OPEN_WIFI, false)
        excludedIds.addAll(uiPrefs.getStringSet(KEY_EXCLUDED_IDS, emptySet()).orEmpty())
        // Clear any leftover legacy manual photo skin overrides
        SkinMatchResolver.clearManualChipOverride()

        controller = WifiConnectionController(this) { msg ->
            android.util.Log.i("KRWiFiOneUI", msg)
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
        debouncedAutoArmTask?.let { uiHandler.removeCallbacks(it) }
        controller.stopObserving()
        super.onStop()
    }

    override fun onDestroy() {
        debouncedAutoArmTask?.let { uiHandler.removeCallbacks(it) }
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
            setBackgroundColor(OneUiTokens.BG_CANVAS)
        }

        // Layer 1: Calm solid canvas + subtle status gradient
        surfaceBackdrop = OneUiSurfaceBackdropView(this)
        rootContainer.addView(
            surfaceBackdrop,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Layer 2: Main vertical column (Top Bar + Scrollable Home Cards)
        val homeFrame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Top Bar (One UI 24dp outer horizontal margin, 48dp touch target gear)
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(14), dp(24), dp(10))
        }

        val venueChip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            setPadding(dp(12), dp(8), dp(14), dp(8))
            background = OneUiTokens.pillDrawable(density, fillColor = OneUiTokens.SURFACE_CARD)
        }
        venueIconView = VenueSymbolIconView(this)
        venueChip.addView(venueIconView, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
            marginEnd = dp(8)
        })
        venueLabelView = TextView(this).apply {
            text = "주변 공간"
            textSize = 13f
            setTextColor(OneUiTokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        venueChip.addView(venueLabelView)
        topBar.addView(venueChip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        settingsBtn = FrameLayout(this).apply {
            background = OneUiTokens.pillDrawable(density, fillColor = OneUiTokens.SURFACE_CARD)
            isClickable = true
            isFocusable = true
            contentDescription = "설정"
            addView(
                SettingsGearIconView(this@V1HomeActivity),
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            )
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                openSettingsSheet()
            }
        }
        topBar.addView(settingsBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        homeFrame.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // Scrollable Home Content (200% font scale safe, never overlaps bottom sheet)
        homeScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        val contentCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(24))
        }

        // Primary One UI Focus Card (100% opaque #191D24, 26dp radius, zero border)
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(28), dp(20), dp(22))
            background = OneUiTokens.roundedSurface(
                density = density,
                fillColor = OneUiTokens.SURFACE_CARD,
                radiusDp = 26f
            )
        }

        statusIconView = OneUiStatusIconView(this)
        statusCard.addView(statusIconView, LinearLayout.LayoutParams(dp(64), dp(64)))

        stateTitleView = TextView(this).apply {
            text = "자동 연결 준비 중"
            textSize = 22f
            setTextColor(OneUiTokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.2f)
        }
        statusCard.addView(stateTitleView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(18) })

        stateSubView = TextView(this).apply {
            text = "앱을 닫아도 근처 공공 Wi-Fi에 자동 연결돼요"
            textSize = 14f
            setTextColor(OneUiTokens.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.4f)
        }
        statusCard.addView(stateSubView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        primaryActionBtn = TextView(this).apply {
            text = "자동 연결 켜기"
            textSize = 15f
            setTextColor(OneUiTokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(52)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = OneUiTokens.roundedSurface(
                density = density,
                fillColor = OneUiTokens.ACCENT_BLUE,
                radiusDp = 16f
            )
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onPrimaryActionTapped()
            }
        }
        statusCard.addView(primaryActionBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(24) })

        // Contextual Secondary Button (only shown for permissions or Blocker 1 1-tap Wi-Fi opt-out)
        secondaryActionBtn = TextView(this).apply {
            visibility = View.GONE
            textSize = 14f
            setTextColor(OneUiTokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = OneUiTokens.roundedSurface(
                density = density,
                fillColor = OneUiTokens.SURFACE_CHIP,
                radiusDp = 14f
            )
        }
        statusCard.addView(secondaryActionBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        contentCol.addView(statusCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // Summary Focus Card (Blocker 3 split clarity, tappable -> opens Bottom Sheet)
        val summaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(20), dp(16), dp(20), dp(16))
            background = OneUiTokens.roundedSurface(
                density = density,
                fillColor = OneUiTokens.SURFACE_CARD,
                radiusDp = 22f
            )
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                setSheetExpanded(true)
            }
        }
        val summaryCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        summaryTitleView = TextView(this).apply {
            text = "자동 연결 대기 목록"
            textSize = 15f
            setTextColor(OneUiTokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
        }
        summarySubView = TextView(this).apply {
            text = "공공 Wi-Fi 목록을 불러오고 있어요"
            textSize = 13f
            setTextColor(OneUiTokens.TEXT_MUTED)
            setLineSpacing(0f, 1.35f)
        }
        summaryCol.addView(summaryTitleView)
        summaryCol.addView(summarySubView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        summaryCard.addView(summaryCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(12)
        })
        val summaryArrow = TextView(this).apply {
            text = "보기"
            textSize = 13f
            setTextColor(OneUiTokens.ACCENT_SCAN)
            setTypeface(null, Typeface.BOLD)
        }
        summaryCard.addView(summaryArrow)

        contentCol.addView(summaryCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })

        homeScroll.addView(contentCol)
        homeFrame.addView(homeScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        rootContainer.addView(homeFrame, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // Layer 3: 72% Dim Scrim behind expanded Bottom Sheet (blocks bleed-through & taps)
        sheetScrim = View(this).apply {
            setBackgroundColor(OneUiTokens.SCRIM_DIM)
            visibility = View.GONE
            isClickable = true
            setOnClickListener { setSheetExpanded(false) }
        }
        rootContainer.addView(sheetScrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // Layer 4: 100% Opaque Bottom Sheet (#161A22, M3 28dp top radius, 32x4dp handle)
        sheetContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = OneUiTokens.topRoundedSurface(
                density = density,
                fillColor = OneUiTokens.SURFACE_SHEET,
                topRadiusDp = 28f
            )
            elevation = 16f * density
            isClickable = true
        }

        // Top Header (Drag Handle + Title + Meta + Expand/Collapse Button)
        val sheetHeaderWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                setSheetExpanded(!sheetExpanded)
            }
        }
        val handleBar = View(this).apply {
            background = OneUiTokens.pillDrawable(density, fillColor = 0x55CBD5E1)
        }
        sheetHeaderWrap.addView(handleBar, LinearLayout.LayoutParams(dp(32), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(10)
        })

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(24), dp(10), dp(24), dp(12))
        }
        val headerTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sheetTitleView = TextView(this).apply {
            text = "공공 Wi-Fi 목록"
            textSize = 16f
            setTextColor(OneUiTokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        sheetMetaView = TextView(this).apply {
            text = "목록 확인 중..."
            textSize = 12f
            setTextColor(OneUiTokens.TEXT_MUTED)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        headerTextCol.addView(sheetTitleView)
        headerTextCol.addView(sheetMetaView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(3) })

        headerRow.addView(headerTextCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(12)
        })

        sheetChevronView = TextView(this).apply {
            text = "열기 ▲"
            textSize = 12f
            setTextColor(OneUiTokens.TEXT_SECONDARY)
            setTypeface(null, Typeface.BOLD)
            minimumHeight = dp(36)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = OneUiTokens.pillDrawable(density, fillColor = OneUiTokens.SURFACE_CHIP)
        }
        headerRow.addView(sheetChevronView)
        sheetHeaderWrap.addView(headerRow)
        sheetContainer.addView(sheetHeaderWrap)

        // Track collapsed height so Home scroll content never gets covered by the docked bar
        sheetContainer.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            if (!sheetExpanded) {
                val measured = bottom - top
                if (measured > 0 && measured != collapsedSheetHeightPx) {
                    collapsedSheetHeightPx = measured
                    updateHomeScrollBottomPadding()
                }
            }
        }

        // Expandable Sheet Body
        sheetBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        // Blocker 1 Toggle Card inside Bottom Sheet
        val openRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = OneUiTokens.roundedSurface(
                density = density,
                fillColor = OneUiTokens.SURFACE_CARD,
                radiusDp = 16f
            )
        }
        val openTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val openTitle = TextView(this).apply {
            text = "비밀번호 없는 Wi-Fi 포함"
            textSize = 14f
            setTextColor(OneUiTokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
        }
        val openSub = TextView(this).apply {
            text = "끄면 비밀번호·보안 인증 Wi-Fi만 자동 연결해요"
            textSize = 12f
            setTextColor(OneUiTokens.TEXT_MUTED)
        }
        openTextCol.addView(openTitle)
        openTextCol.addView(openSub, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })
        openRow.addView(openTextCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(12)
        })

        sheetOpenSwitch = Switch(this).apply {
            isChecked = !excludeOpenWifi
            minimumHeight = dp(48)
            setOnCheckedChangeListener { btn, includeOpen ->
                if (suppressSheetSwitchEvent) return@setOnCheckedChangeListener
                btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                excludeOpenWifi = !includeOpen
                persistOptOutState()
                runBackgroundAutoArm(showToast = true, requestPermissionIfMissing = includeOpen)
                renderProfileCards()
            }
        }
        openRow.addView(sheetOpenSwitch)
        sheetBody.addView(openRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(24)
            marginEnd = dp(24)
            bottomMargin = dp(10)
        })

        // Reset Exclusions button (only shown when user has excluded items)
        sheetResetBtn = TextView(this).apply {
            text = "제외 설정 초기화 (전체 다시 켜기)"
            textSize = 13f
            setTextColor(OneUiTokens.ACCENT_SCAN)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = OneUiTokens.roundedSurface(
                density = density,
                fillColor = OneUiTokens.tintedFill(OneUiTokens.ACCENT_BLUE, 0x24),
                radiusDp = 12f
            )
            visibility = View.GONE
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                resetAllExclusions()
            }
        }
        sheetBody.addView(sheetResetBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(24)
            marginEnd = dp(24)
            bottomMargin = dp(10)
        })

        // Filter Chips
        val filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(24), 0, dp(24), dp(10))
            clipToPadding = false
        }
        filterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filterScroll.addView(filterRow)
        sheetBody.addView(filterScroll)

        // Profile List
        val listScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        profileListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(2), dp(24), dp(24))
        }
        listScroll.addView(profileListContainer)
        sheetBody.addView(listScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        sheetContainer.addView(sheetBody, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        rootContainer.addView(sheetContainer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))

        // Insets (S24+ Status Bar & Gesture Navigation Safe)
        rootContainer.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            topInsetPx = bars.top
            bottomInsetPx = bars.bottom
            topBar.setPadding(dp(24), topInsetPx + dp(12), dp(24), dp(10))
            applySheetGeometry()
            updateHomeScrollBottomPadding()
            insets
        }

        renderFilterChips()
    }

    private fun updateHomeScrollBottomPadding() {
        val dockH = if (collapsedSheetHeightPx > 0) collapsedSheetHeightPx else (dp(88) + bottomInsetPx)
        homeScroll.setPadding(0, 0, 0, dockH + dp(16))
    }

    private fun applySheetGeometry() {
        val lp = sheetContainer.layoutParams as FrameLayout.LayoutParams
        val screenH = resources.displayMetrics.heightPixels
        if (sheetExpanded) {
            lp.height = (screenH * 0.78f).toInt().coerceAtLeast(dp(420))
            sheetContainer.setPadding(0, 0, 0, bottomInsetPx)
            sheetBody.visibility = View.VISIBLE
            sheetScrim.visibility = View.VISIBLE
            sheetChevronView.text = "닫기 ▼"
        } else {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            sheetContainer.setPadding(0, 0, 0, bottomInsetPx + dp(8))
            sheetBody.visibility = View.GONE
            sheetScrim.visibility = View.GONE
            sheetChevronView.text = "열기 ▲"
        }
        sheetContainer.layoutParams = lp
    }

    private fun setSheetExpanded(expanded: Boolean) {
        if (sheetExpanded == expanded) return
        sheetExpanded = expanded
        applySheetGeometry()
        if (expanded) {
            syncSheetSwitchState()
            refreshNearbySignals()
            renderProfileCards()
        }
    }

    private fun syncSheetSwitchState() {
        suppressSheetSwitchEvent = true
        sheetOpenSwitch.isChecked = !excludeOpenWifi
        suppressSheetSwitchEvent = false
    }

    private fun optOutCandidateIds(): Set<String> {
        val out = LinkedHashSet<String>()
        for (p in profiles) {
            if (excludedIds.contains(p.id)) continue
            if (excludeOpenWifi && p.authType == "OPEN") continue
            out.add(p.id)
        }
        return out
    }

    private fun effectiveSelectedIds(): Set<String> {
        return if (autoArmEnabled) optOutCandidateIds() else emptySet()
    }

    private fun persistOptOutState() {
        uiPrefs.edit()
            .putBoolean(KEY_AUTO_ARM_ENABLED, autoArmEnabled)
            .putBoolean(KEY_EXCLUDE_OPEN_WIFI, excludeOpenWifi)
            .putStringSet(KEY_EXCLUDED_IDS, excludedIds.toSet())
            .apply()
        selectionPrefs.edit()
            .putStringSet("selected", effectiveSelectedIds())
            .apply()
    }

    private fun resetAllExclusions() {
        excludedIds.clear()
        excludeOpenWifi = false
        syncSheetSwitchState()
        persistOptOutState()
        runBackgroundAutoArm(showToast = true, requestPermissionIfMissing = true)
        renderProfileCards()
    }

    private fun scheduleBackgroundAutoArm(showToast: Boolean, requestPermissionIfMissing: Boolean) {
        debouncedAutoArmTask?.let { uiHandler.removeCallbacks(it) }
        val task = Runnable {
            runBackgroundAutoArm(showToast = showToast, requestPermissionIfMissing = requestPermissionIfMissing)
        }
        debouncedAutoArmTask = task
        uiHandler.postDelayed(task, if (showToast) 80L else 300L)
    }

    private fun runBackgroundAutoArm(showToast: Boolean, requestPermissionIfMissing: Boolean) {
        if (profiles.isEmpty()) return
        persistOptOutState()

        if (!autoArmEnabled) {
            controller.disarmAllSuggestions {
                if (showToast) toast("자동 연결을 일시 중지했어요.")
            }
            return
        }

        if (Build.VERSION.SDK_INT >= 33 && !controller.hasNearbyPermission()) {
            if (requestPermissionIfMissing) {
                pendingAutoArmAfterPermission = true
                requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), REQ_NEARBY_WIFI)
            }
            return
        }

        controller.syncBackgroundAutoArm(profiles, effectiveSelectedIds(), localDomainsMap()) { res ->
            updateSummaries()
            if (showToast) {
                when {
                    res.errorMessage != null -> toast("자동 연결 등록 오류: ${res.errorMessage}")
                    res.osLedger.count > 0 -> toast("자동 연결 대기 ${res.osLedger.count}곳이 준비됐어요.")
                    res.skippedEapDomainCount > 0 ->
                        toast("바로 연결 가능한 항목이 없어요. 보안 주소 입력이 필요해요.")
                    else -> toast("켜져 있는 Wi-Fi가 없어요. 목록을 확인해 주세요.")
                }
            }
        }
    }

    private fun onPrimaryActionTapped() {
        val snap = lastSnapshot ?: controller.currentSnapshot()

        if (snap.isConnected) {
            controller.disconnectOneTap { result ->
                when (result) {
                    is WifiConnectionController.DisconnectResult.Disconnected -> {
                        if (result.disarmedOs) {
                            autoArmEnabled = false
                            persistOptOutState()
                            controller.refreshNow()
                            toast("연결을 끊고 자동 연결을 일시 중지했어요.")
                        } else {
                            toast("Wi-Fi 연결을 끊었어요.")
                        }
                    }
                    is WifiConnectionController.DisconnectResult.RequiresSystemPanel -> {
                        openInternetDisconnectPanel()
                    }
                    is WifiConnectionController.DisconnectResult.Error -> {
                        toast("연결 끊기 실패: ${result.message}")
                    }
                }
            }
            return
        }

        if (!snap.wifiEnabled) {
            toast("Wi-Fi가 꺼져 있어요. 인터넷 패널에서 켜 주세요.")
            openInternetDisconnectPanel()
            return
        }

        if (!autoArmEnabled) {
            autoArmEnabled = true
            persistOptOutState()
            if (Build.VERSION.SDK_INT >= 33 && !controller.hasNearbyPermission()) {
                pendingConnectAfterPermission = true
                requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), REQ_NEARBY_WIFI)
                return
            }
            triggerConnect()
            return
        }

        if (snap.osSuggestionCount > 0) {
            autoArmEnabled = false
            persistOptOutState()
            controller.disarmAllSuggestions {
                toast("자동 연결을 일시 중지했어요.")
            }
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
        val activeIds = effectiveSelectedIds()
        if (activeIds.isEmpty()) {
            toast("켜져 있는 공공 Wi-Fi가 없어요. 목록에서 선택해 주세요.")
            setSheetExpanded(true)
            return
        }
        controller.connectSelected(profiles, activeIds, localDomainsMap()) { result ->
            when (result) {
                is WifiConnectionController.ConnectResult.Synced -> {
                    toast("자동 연결 대기 ${result.osLedgerCount}곳이 켜졌어요.")
                }
                is WifiConnectionController.ConnectResult.NoSelection -> {
                    toast("켜져 있는 공공 Wi-Fi가 없어요.")
                    setSheetExpanded(true)
                }
                is WifiConnectionController.ConnectResult.NeedsEapDomain -> {
                    toast("${result.profile.ssid}: 보안 주소 입력이 필요해요.")
                    showDomainInputDialog(result.profile)
                }
                is WifiConnectionController.ConnectResult.Error -> {
                    toast(result.message)
                }
            }
        }
    }

    private fun findConnectedManagedProfile(snap: WifiConnectionController.LiveWifiSnapshot): Profile? {
        val norm = SkinMatchResolver.normalizeSsid(snap.displaySsid) ?: return null
        return profiles.firstOrNull { p -> SkinMatchResolver.normalizeSsid(p.ssid) == norm }
    }

    private fun excludeCurrentManagedWifi(snap: WifiConnectionController.LiveWifiSnapshot) {
        val ssid = snap.displaySsid ?: return
        val matchedProfile = findConnectedManagedProfile(snap)
        val activeTest = controller.activeTempTestSsid()

        if (matchedProfile != null) {
            excludedIds.add(matchedProfile.id)
            persistOptOutState()
            controller.syncBackgroundAutoArm(profiles, effectiveSelectedIds(), localDomainsMap()) { res ->
                toast("'${matchedProfile.ssid}' 자동 연결을 껐어요 (나머지 ${res.osLedger.count}곳 유지)")
            }
        } else if (activeTest != null && activeTest.equals(ssid, ignoreCase = true)) {
            controller.removeTempTestSuggestion(
                profiles = profiles,
                selectedIds = effectiveSelectedIds(),
                localDomains = localDomainsMap(),
                masterEnabled = autoArmEnabled
            ) { ledger ->
                toast("임시 시험 Wi-Fi '$activeTest'을 껐어요 (대기 ${ledger.count}곳).")
            }
        }
    }

    private fun applyLiveSnapshot(snap: WifiConnectionController.LiveWifiSnapshot) {
        lastSnapshot = snap
        val density = resources.displayMetrics.density
        val preset = SkinMatchResolver.resolveSkin(snap.rawSsid)
        val pausedVisual = !autoArmEnabled && !snap.isConnected
        val accent = OneUiTokens.stateAccent(snap.visualState, masterPaused = pausedVisual)

        surfaceBackdrop.setStateTint(
            state = snap.visualState,
            masterPaused = pausedVisual,
            wifiEnabled = snap.wifiEnabled,
            animate = true
        )
        statusIconView.setVisualState(
            state = snap.visualState,
            masterPaused = pausedVisual,
            animate = true
        )

        venueIconView.setVenue(preset.id, accent)
        venueLabelView.text = OneUiTokens.cleanVenueLabel(preset.id, SkinMatchResolver.safeLabel(preset))

        when (snap.visualState) {
            ConnectionVisualState.IDLE -> {
                stateTitleView.text = when {
                    !snap.wifiEnabled -> "Wi-Fi 꺼짐"
                    !autoArmEnabled -> "자동 연결 일시 중지"
                    snap.osSuggestionCount > 0 -> "자동 연결 대기 ${snap.osSuggestionCount}곳"
                    else -> "자동 연결 준비"
                }
                stateSubView.text = snap.statusHint ?: when {
                    !snap.wifiEnabled -> "Wi-Fi를 켜면 근처 공공 Wi-Fi에 자동 연결돼요"
                    !autoArmEnabled -> "아래 버튼을 눌러 자동 연결을 다시 켜세요"
                    snap.osSuggestionCount > 0 -> "앱을 닫아도 근처에 가면 알아서 연결돼요"
                    else -> "아래 버튼을 눌러 자동 연결을 시작하세요"
                }
                val btnFill = when {
                    !snap.wifiEnabled -> OneUiTokens.SURFACE_CHIP
                    !autoArmEnabled -> OneUiTokens.ACCENT_BLUE
                    snap.osSuggestionCount > 0 -> OneUiTokens.SURFACE_CHIP
                    else -> OneUiTokens.ACCENT_BLUE
                }
                primaryActionBtn.text = when {
                    !snap.wifiEnabled -> "Wi-Fi 켜기"
                    !autoArmEnabled -> "자동 연결 다시 켜기"
                    snap.osSuggestionCount > 0 -> "자동 연결 일시 중지"
                    else -> "자동 연결 켜기"
                }
                primaryActionBtn.background = OneUiTokens.roundedSurface(density, fillColor = btnFill, radiusDp = 16f)
            }
            ConnectionVisualState.SCANNING -> {
                stateTitleView.text = "주변 Wi-Fi 찾는 중"
                stateSubView.text = snap.statusHint ?: "자동 연결 대기 목록을 확인하고 있어요"
                primaryActionBtn.text = "자동 연결 일시 중지"
                primaryActionBtn.background = OneUiTokens.roundedSurface(density, fillColor = OneUiTokens.SURFACE_CHIP, radiusDp = 16f)
            }
            ConnectionVisualState.SECURE_CONNECTED -> {
                val ssidLabel = snap.displaySsid ?: "보안 Wi-Fi"
                val sec = WifiConnectionController.securityLabel(snap.securityType)
                val sig = WifiConnectionController.signalLabel(snap.rssiDbm)
                stateTitleView.text = "안전하게 연결됨"
                stateSubView.text = snap.statusHint
                    ?: listOfNotNull(ssidLabel, sec, sig.takeIf { it.isNotBlank() }).joinToString(" · ")
                primaryActionBtn.text = "연결 끊기"
                primaryActionBtn.background = OneUiTokens.roundedSurface(density, fillColor = OneUiTokens.SURFACE_CHIP, radiusDp = 16f)
            }
            ConnectionVisualState.OPEN_WARNING -> {
                val ssidLabel = snap.displaySsid ?: "개방형 Wi-Fi"
                val sig = WifiConnectionController.signalLabel(snap.rssiDbm)
                stateTitleView.text = "비밀번호 없음 · 주의"
                stateSubView.text = snap.statusHint
                    ?: listOfNotNull(ssidLabel, "보안 약함 · 민감 정보 주의", sig.takeIf { it.isNotBlank() }).joinToString(" · ")
                primaryActionBtn.text = "연결 끊기"
                primaryActionBtn.background = OneUiTokens.roundedSurface(density, fillColor = OneUiTokens.SURFACE_CHIP, radiusDp = 16f)
            }
        }

        // Contextual Secondary Button (Permission or Blocker 1 Escape Hatch)
        val connectedManaged = if (snap.isConnected && snap.isManagedSuggestionActive) {
            findConnectedManagedProfile(snap)
        } else null
        val connectedIsTemp = snap.isConnected && snap.isManagedSuggestionActive &&
            snap.displaySsid != null &&
            controller.activeTempTestSsid()?.equals(snap.displaySsid, ignoreCase = true) == true

        when {
            Build.VERSION.SDK_INT >= 33 && !controller.hasNearbyPermission() -> {
                secondaryActionBtn.visibility = View.VISIBLE
                secondaryActionBtn.setTextColor(OneUiTokens.ACCENT_SCAN)
                secondaryActionBtn.background = OneUiTokens.roundedSurface(
                    density, OneUiTokens.tintedFill(OneUiTokens.ACCENT_BLUE, 0x24), 14f
                )
                secondaryActionBtn.text = "근처 Wi-Fi 권한 허용하기"
                secondaryActionBtn.setOnClickListener {
                    pendingAutoArmAfterPermission = true
                    requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), REQ_NEARBY_WIFI)
                }
            }
            connectedManaged != null || connectedIsTemp -> {
                secondaryActionBtn.visibility = View.VISIBLE
                secondaryActionBtn.setTextColor(0xFFFCD34D.toInt())
                secondaryActionBtn.background = OneUiTokens.roundedSurface(
                    density, OneUiTokens.tintedFill(OneUiTokens.ACCENT_WARN, 0x24), 14f
                )
                secondaryActionBtn.text = "이 Wi-Fi 자동 연결 끄기 (${snap.displaySsid})"
                secondaryActionBtn.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    excludeCurrentManagedWifi(snap)
                }
            }
            snap.ssidMasked && !controller.hasLocationPermission() -> {
                secondaryActionBtn.visibility = View.VISIBLE
                secondaryActionBtn.setTextColor(OneUiTokens.TEXT_SECONDARY)
                secondaryActionBtn.background = OneUiTokens.roundedSurface(
                    density, OneUiTokens.SURFACE_CHIP, 14f
                )
                secondaryActionBtn.text = "위치 권한 허용해 Wi-Fi 이름 표시"
                secondaryActionBtn.setOnClickListener {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQ_LOCATION)
                }
            }
            else -> {
                secondaryActionBtn.visibility = View.GONE
                secondaryActionBtn.setOnClickListener(null)
            }
        }

        updateSummaries()
    }

    private fun updateSummaries() {
        val snap = lastSnapshot
        val osCount = snap?.osSuggestionCount ?: controller.readOsSuggestionLedger().count
        val nearbyMatched = profiles.count { p ->
            val norm = SkinMatchResolver.normalizeSsid(p.ssid)
            norm != null && nearbySignals.containsKey(norm)
        }

        if (profiles.isEmpty()) {
            summarySubView.text = "목록을 불러오고 있어요"
            sheetMetaView.text = "불러오는 중..."
            return
        }

        val summary = controller.evaluateEligibility(profiles, optOutCandidateIds(), localDomainsMap())
        val modePrefix = if (excludeOpenWifi) "보안 Wi-Fi만 사용 · " else ""

        summaryTitleView.text = if (!autoArmEnabled) {
            "자동 연결 일시 중지됨"
        } else {
            "자동 연결 대기 ${osCount}곳"
        }
        summarySubView.text = "${modePrefix}바로 연결 가능 ${summary.eligible.size}곳 · 보안 주소 필요 ${summary.missingDomainEap.size}곳"

        val metaParts = mutableListOf<String>()
        if (nearbyMatched > 0) metaParts.add("근처 ${nearbyMatched}곳")
        metaParts.add(if (autoArmEnabled) "${osCount}곳 켜짐" else "일시 중지")
        metaParts.add("전체 ${profiles.size}곳")
        sheetTitleView.text = "공공 Wi-Fi (${osCount}/${profiles.size})"
        sheetMetaView.text = metaParts.joinToString(" · ")
        sheetResetBtn.visibility = if (excludedIds.isNotEmpty() || excludeOpenWifi) View.VISIBLE else View.GONE
    }

    private fun renderFilterChips() {
        val density = resources.displayMetrics.density
        filterRow.removeAllViews()
        val filters = listOf("전체", "보안", "개방", "교통", "공공", "매장", "꺼둠")
        for (name in filters) {
            val active = name == activeFilter
            val chip = TextView(this).apply {
                text = name
                textSize = 13f
                setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (active) OneUiTokens.TEXT_PRIMARY else OneUiTokens.TEXT_MUTED)
                minimumHeight = dp(40)
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = OneUiTokens.pillDrawable(
                    density = density,
                    fillColor = if (active) OneUiTokens.ACCENT_BLUE else OneUiTokens.SURFACE_CHIP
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
        val osSsids = (lastSnapshot?.osSuggestedSsids ?: controller.readOsSuggestionLedger().ssids)
            .map { it.lowercase() }
            .toSet()

        val filtered = profiles.filter { p ->
            val isOff = excludedIds.contains(p.id) || (excludeOpenWifi && p.authType == "OPEN")
            when (activeFilter) {
                "보안" -> p.authType != "OPEN"
                "개방" -> p.authType == "OPEN"
                "교통" -> p.category == "transit"
                "공공" -> p.category == "public" || p.category == "municipal"
                "매장" -> p.category == "brand"
                "꺼둠" -> isOff
                else -> true
            }
        }.sortedWith(
            compareByDescending<Profile> { p ->
                val norm = SkinMatchResolver.normalizeSsid(p.ssid)
                if (norm != null && nearbySignals.containsKey(norm)) 1 else 0
            }.thenBy { p ->
                val isOff = excludedIds.contains(p.id) || (excludeOpenWifi && p.authType == "OPEN")
                if (isOff) 1 else 0
            }.thenBy { it.tier }
        )

        if (filtered.isEmpty()) {
            val empty = TextView(this).apply {
                text = if (activeFilter == "꺼둠") "꺼 둔 공공 Wi-Fi가 없어요." else "표시할 Wi-Fi가 없어요."
                textSize = 14f
                setTextColor(OneUiTokens.TEXT_MUTED)
                setPadding(0, dp(28), 0, dp(28))
                gravity = Gravity.CENTER
            }
            profileListContainer.addView(empty)
            return
        }

        for (p in filtered) {
            val blockedByOpenToggle = excludeOpenWifi && p.authType == "OPEN"
            val isEnabledNow = !excludedIds.contains(p.id) && !blockedByOpenToggle
            val normSsid = SkinMatchResolver.normalizeSsid(p.ssid)
            val rssi = normSsid?.let { nearbySignals[it] }
            val localDomain = domains[p.id] ?: p.domainSuffix
            val needsDomain = p.authType == "EAP_PEAP" && p.tier == 3 && localDomain.isNullOrBlank()
            val armedInOs = normSsid != null && osSsids.contains(normSsid)

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = OneUiTokens.roundedSurface(
                    density = density,
                    fillColor = OneUiTokens.SURFACE_CARD,
                    radiusDp = 16f
                )
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
            }
            val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val ssidView = TextView(this).apply {
                text = p.ssid
                textSize = 15f
                setTextColor(if (isEnabledNow) OneUiTokens.TEXT_PRIMARY else OneUiTokens.TEXT_MUTED)
                setTypeface(null, Typeface.BOLD)
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
            }
            val subView = TextView(this).apply {
                text = "${p.displayName} · ${p.provider}"
                textSize = 12f
                setTextColor(OneUiTokens.TEXT_MUTED)
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
            }
            titleCol.addView(ssidView)
            titleCol.addView(subView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) })
            topRow.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            })

            val sw = Switch(this).apply {
                isChecked = isEnabledNow
                minimumHeight = dp(48)
                setOnCheckedChangeListener { btn, checked ->
                    btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    if (checked && blockedByOpenToggle) {
                        toast("위 '비밀번호 없는 Wi-Fi 포함'을 먼저 켜 주세요.")
                        btn.isChecked = false
                        return@setOnCheckedChangeListener
                    }
                    if (checked) excludedIds.remove(p.id) else excludedIds.add(p.id)
                    persistOptOutState()
                    scheduleBackgroundAutoArm(showToast = false, requestPermissionIfMissing = checked)
                    updateSummaries()
                    renderProfileCards()
                }
            }
            topRow.addView(sw)
            card.addView(topRow)

            // Calm Badge Row (no bright borders)
            val badgeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val (badgeText, badgeColor) = when {
                blockedByOpenToggle -> "개방형 일괄 제외" to OneUiTokens.TEXT_MUTED
                excludedIds.contains(p.id) -> "꺼짐" to OneUiTokens.TEXT_MUTED
                p.authType == "OPEN" -> "비밀번호 없음 · 주의" to OneUiTokens.ACCENT_WARN
                p.authType == "WPA2_PSK" -> "보안 Wi-Fi" to OneUiTokens.ACCENT_SECURE
                needsDomain -> "보안 주소 입력 필요" to OneUiTokens.ACCENT_WARN
                else -> "보안 연결 준비됨" to OneUiTokens.ACCENT_SECURE
            }
            badgeRow.addView(makeCalmBadge(badgeText, badgeColor))

            if (armedInOs && isEnabledNow && autoArmEnabled) {
                badgeRow.addView(
                    makeCalmBadge("자동 연결 켜짐", OneUiTokens.ACCENT_SECURE),
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(6) }
                )
            }
            if (rssi != null) {
                badgeRow.addView(
                    makeCalmBadge("근처 있음", OneUiTokens.ACCENT_SCAN),
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(6) }
                )
            }
            card.addView(badgeRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })

            // EAP Security Domain Helper (for Tier 3 EAP profiles)
            if (p.authType == "EAP_PEAP" && p.tier == 3) {
                val actionRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val domainBtn = TextView(this).apply {
                    text = if (needsDomain) "보안 주소 입력" else "주소: ${localDomain.orEmpty()}"
                    textSize = 12f
                    setTextColor(OneUiTokens.ACCENT_SCAN)
                    setTypeface(null, Typeface.BOLD)
                    minimumHeight = dp(38)
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    background = OneUiTokens.pillDrawable(
                        density,
                        fillColor = OneUiTokens.tintedFill(OneUiTokens.ACCENT_BLUE, 0x24)
                    )
                    setOnClickListener {
                        showDomainInputDialog(p) {
                            updateSummaries()
                            renderProfileCards()
                        }
                    }
                }
                val copyBtn = TextView(this).apply {
                    text = "접속 정보 복사"
                    textSize = 12f
                    setTextColor(OneUiTokens.TEXT_SECONDARY)
                    minimumHeight = dp(38)
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    background = OneUiTokens.pillDrawable(density, fillColor = OneUiTokens.SURFACE_CHIP)
                    setOnClickListener {
                        val payload = "SSID: ${p.ssid}\nID: ${p.identity.orEmpty()}\nPW: ${p.effectivePassword().orEmpty()}"
                        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("KRWiFi", payload))
                        toast("${p.ssid} 접속 정보를 복사했어요.")
                    }
                }
                actionRow.addView(domainBtn)
                actionRow.addView(copyBtn, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) })
                card.addView(actionRow, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) })
            }

            profileListContainer.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }
    }

    private fun makeCalmBadge(label: String, color: Int): TextView {
        val density = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 11.5f
            setTextColor(color)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = OneUiTokens.pillDrawable(
                density = density,
                fillColor = OneUiTokens.tintedFill(color, 0x22)
            )
        }
    }

    /**
     * Clean One UI Settings Dialog:
     * - Guaranteed ScrollView + bottom inset padding + 84% max height (zero clipping of last button).
     * - Zero colorful venue border buttons.
     * - All developer tools collapsed under 1 expandable "개발자 도구" row at the bottom.
     */
    private fun openSettingsSheet() {
        val density = resources.displayMetrics.density
        val maxDialogH = (resources.displayMetrics.heightPixels * 0.84f).toInt().coerceAtLeast(dp(420))

        val outerWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(OneUiTokens.SURFACE_DIALOG)
        }

        var dialogRef: AlertDialog? = null

        // Fixed Top Header
        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(20), dp(14), dp(20), dp(10))
        }
        val titleView = TextView(this).apply {
            text = "설정"
            textSize = 18f
            setTextColor(OneUiTokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
        }
        val closeBtn = TextView(this).apply {
            text = "닫기"
            textSize = 13f
            setTextColor(OneUiTokens.TEXT_SECONDARY)
            setTypeface(null, Typeface.BOLD)
            minimumHeight = dp(40)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = OneUiTokens.pillDrawable(density, fillColor = OneUiTokens.SURFACE_CHIP)
            setOnClickListener { dialogRef?.dismiss() }
        }
        headerBar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerBar.addView(closeBtn)
        outerWrap.addView(headerBar)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            clipToPadding = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(6), dp(20), bottomInsetPx + dp(36))
        }

        // Group 1: Auto-connect Basics
        body.addView(makeSectionLabel("자동 연결"))
        val basicGroup = makeGroupedCard(density)

        val openRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val openCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        openCol.addView(TextView(this).apply {
            text = "비밀번호 없는 Wi-Fi 포함"
            textSize = 14f
            setTextColor(OneUiTokens.TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
        })
        openCol.addView(TextView(this).apply {
            text = "끄면 암호화된 보안 Wi-Fi만 자동 연결"
            textSize = 12f
            setTextColor(OneUiTokens.TEXT_MUTED)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })
        openRow.addView(openCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(10)
        })
        val settingsOpenSwitch = Switch(this).apply {
            isChecked = !excludeOpenWifi
            minimumHeight = dp(48)
            setOnCheckedChangeListener { btn, includeOpen ->
                btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                excludeOpenWifi = !includeOpen
                syncSheetSwitchState()
                persistOptOutState()
                runBackgroundAutoArm(showToast = true, requestPermissionIfMissing = includeOpen)
            }
        }
        openRow.addView(settingsOpenSwitch)
        basicGroup.addView(openRow)

        basicGroup.addView(makeDivider())
        basicGroup.addView(makeListRow("제외 목록 초기화", "꺼 둔 공공 Wi-Fi를 모두 다시 켭니다") {
            resetAllExclusions()
            dialogRef?.dismiss()
        })
        body.addView(basicGroup, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) })

        // Group 2: Data & Permissions
        body.addView(makeSectionLabel("목록 및 권한"))
        val utilGroup = makeGroupedCard(density)
        utilGroup.addView(makeListRow(
            "최신 Wi-Fi 목록 다시 받기",
            "버전 $dbVersion ($dbSource) · 총 ${profiles.size}곳"
        ) {
            loadProfiles(forceRemote = true)
            toast("최신 Wi-Fi 목록을 확인하고 있어요.")
            dialogRef?.dismiss()
        })
        utilGroup.addView(makeDivider())
        utilGroup.addView(makeListRow(
            "권한 확인 및 허용",
            "근처 Wi-Fi 기기 · 위치(이름 표시) 권한 점검"
        ) {
            val needed = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= 33 && !controller.hasNearbyPermission()) {
                needed.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            if (!controller.hasLocationPermission()) {
                needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (needed.isEmpty()) {
                toast("필요한 권한이 모두 허용되어 있어요.")
            } else {
                requestPermissions(needed.toTypedArray(), REQ_LOCATION)
            }
            dialogRef?.dismiss()
        })
        body.addView(utilGroup, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) })

        // Group 3: Collapsed Developer Tools (1 expandable accordion menu at the very bottom)
        val devGroup = makeGroupedCard(density)
        var devExpanded = false

        val devBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val devHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
        }
        val devTitle = TextView(this).apply {
            text = "개발자 도구"
            textSize = 14f
            setTextColor(OneUiTokens.TEXT_SECONDARY)
            setTypeface(null, Typeface.BOLD)
        }
        val devArrow = TextView(this).apply {
            text = "열기 ▸"
            textSize = 12f
            setTextColor(OneUiTokens.TEXT_MUTED)
        }
        devHeaderRow.addView(devTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        devHeaderRow.addView(devArrow)
        devHeaderRow.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            devExpanded = !devExpanded
            devBody.visibility = if (devExpanded) View.VISIBLE else View.GONE
            devArrow.text = if (devExpanded) "접기 ▾" else "열기 ▸"
            if (devExpanded) {
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            }
        }
        devGroup.addView(devHeaderRow)

        devBody.addView(makeDivider())
        devBody.addView(makeListRow("앱 상태 점검", "권한과 자동 연결 대기 목록을 바로 확인해요") {
            dialogRef?.dismiss()
            runAndShowCodeSelfDiagnosis()
        })
        devBody.addView(makeDivider())
        devBody.addView(makeListRow("1분 연결 테스트", "집 공유기나 핫스팟으로 자동 연결을 시험해요") {
            dialogRef?.dismiss()
            openTempHotspotTestDialog()
        })
        devBody.addView(makeDivider())
        devBody.addView(makeListRow("고급 검증 콘솔 열기", "Shizuku · 인증서 점검 · 상세 로그") {
            dialogRef?.dismiss()
            startActivity(Intent(this, MainActivity::class.java))
        })
        devGroup.addView(devBody)

        body.addView(devGroup, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        scroll.addView(body)
        outerWrap.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val dlg = AlertDialog.Builder(this)
            .setView(outerWrap)
            .create()
        dialogRef = dlg
        dlg.show()
        // Cap dialog height to 84% of screen so ScrollView always scrolls cleanly without clipping
        dlg.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.94f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        outerWrap.post {
            if (outerWrap.height > maxDialogH) {
                dlg.window?.setLayout(
                    (resources.displayMetrics.widthPixels * 0.94f).toInt(),
                    maxDialogH
                )
            }
        }
    }

    private fun makeSectionLabel(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 12.5f
            setTextColor(OneUiTokens.TEXT_MUTED)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(6), 0, dp(6), dp(8))
        }
    }

    private fun makeGroupedCard(density: Float): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = OneUiTokens.roundedSurface(
                density = density,
                fillColor = OneUiTokens.SURFACE_CARD,
                radiusDp = 18f
            )
        }
    }

    private fun makeDivider(): View {
        return View(this).apply {
            setBackgroundColor(OneUiTokens.DIVIDER_HAIRLINE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1).coerceAtLeast(1)
            ).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
            }
        }
    }

    private fun makeListRow(title: String, subtitle: String, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            addView(TextView(this@V1HomeActivity).apply {
                text = title
                textSize = 14.5f
                setTextColor(OneUiTokens.TEXT_PRIMARY)
                setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(this@V1HomeActivity).apply {
                text = subtitle
                textSize = 12f
                setTextColor(OneUiTokens.TEXT_MUTED)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) })
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onClick()
            }
        }
    }

    private fun runAndShowCodeSelfDiagnosis() {
        toast("자동 연결 상태를 점검하고 있어요...")
        controller.runQuickSelfDiagnosis(
            profiles = profiles,
            selectedIds = effectiveSelectedIds(),
            localDomains = localDomainsMap(),
            masterEnabled = autoArmEnabled,
            excludeOpenWifi = excludeOpenWifi,
            excludedCount = excludedIds.size
        ) { report ->
            val tv = TextView(this).apply {
                text = report.formattedText
                textSize = 12.5f
                setTextColor(OneUiTokens.TEXT_PRIMARY)
                setPadding(dp(18), dp(14), dp(18), dp(18))
                setBackgroundColor(OneUiTokens.BG_CANVAS)
                setLineSpacing(0f, 1.35f)
                setTextIsSelectable(true)
            }
            val scroll = ScrollView(this).apply { addView(tv) }
            AlertDialog.Builder(this)
                .setTitle("앱 상태 점검")
                .setView(scroll)
                .setPositiveButton("결과 복사") { _, _ ->
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("KRWiFi Status", report.formattedText))
                    toast("점검 결과를 복사했어요.")
                }
                .setNeutralButton("Wi-Fi 설정 열기") { _, _ ->
                    runCatching { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                }
                .setNegativeButton("닫기", null)
                .show()
        }
    }

    private fun openTempHotspotTestDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val guide = TextView(this).apply {
            text = "집 공유기나 핫스팟 이름과 비밀번호를 임시 등록하면, 직접 입력하지 않아도 근처에 있을 때 자동 연결되는지 1분 만에 시험할 수 있어요.\n(이미 저장된 Wi-Fi는 잠시 저장 삭제 또는 자동 재연결 해제 필요)"
            textSize = 12.5f
            setLineSpacing(0f, 1.35f)
        }
        val ssidInput = EditText(this).apply {
            setSingleLine(true)
            hint = "시험할 Wi-Fi 이름"
            setText(controller.activeTempTestSsid() ?: "Seven_wifi")
        }
        val pwInput = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            hint = "비밀번호 8자 이상 (없으면 비워두기)"
            setText(if (controller.activeTempTestSsid() == null) "2127393302" else "")
        }
        box.addView(guide)
        box.addView(ssidInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
        box.addView(pwInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        AlertDialog.Builder(this)
            .setTitle("1분 연결 테스트")
            .setView(box)
            .setPositiveButton("임시 등록 및 확인") { _, _ ->
                if (Build.VERSION.SDK_INT >= 33 && !controller.hasNearbyPermission()) {
                    toast("먼저 근처 Wi-Fi 기기 권한을 허용해 주세요.")
                    requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), REQ_NEARBY_WIFI)
                    return@setPositiveButton
                }
                controller.registerTempTestSuggestion(
                    rawSsid = ssidInput.text.toString(),
                    passphrase = pwInput.text.toString()
                ) { res ->
                    val msg = buildString {
                        appendLine("대상 Wi-Fi: ${res.ssid}")
                        appendLine("등록 결과: ${res.statusLabel}")
                        appendLine("대기 목록 확인: ${if (res.verifiedInOsLedger) "정상 등록됨" else "미확인"}")
                        appendLine("현재 자동 연결 대기: ${res.osLedger.count}곳")
                        appendLine()
                        if (res.verifiedInOsLedger) {
                            append("앱을 닫고 기존 Wi-Fi를 끊은 뒤 5~15초 기다리면 자동으로 연결돼요.")
                        } else if (res.errorMessage != null) {
                            append("사유: ${res.errorMessage}")
                        }
                    }
                    AlertDialog.Builder(this)
                        .setTitle(if (res.verifiedInOsLedger) "임시 시험 준비 완료" else "임시 등록 실패")
                        .setMessage(msg)
                        .setPositiveButton("확인", null)
                        .setNeutralButton("인터넷 패널 열기") { _, _ -> openInternetDisconnectPanel() }
                        .show()
                }
            }
            .setNeutralButton("시험 항목 삭제") { _, _ ->
                controller.removeTempTestSuggestion(
                    profiles = profiles,
                    selectedIds = effectiveSelectedIds(),
                    localDomains = localDomainsMap(),
                    masterEnabled = autoArmEnabled
                ) { ledger ->
                    toast("임시 시험 항목을 삭제했어요 (대기 ${ledger.count}곳).")
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showDomainInputDialog(profile: Profile, onSaved: () -> Unit = {}) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(domainPrefs.getString(profile.id, "") ?: "")
            hint = "예: wifisecure.kr"
        }
        AlertDialog.Builder(this)
            .setTitle("${profile.ssid} · 보안 인증 주소")
            .setMessage("보안 Wi-Fi 인증서 확인을 위한 서버 주소를 한 번만 입력해 주세요.")
            .setView(input)
            .setPositiveButton("저장") { _, _ ->
                val d = input.text.toString().trim().lowercase()
                val valid = d.length in 1..253 && d.matches(
                    Regex("(?i)^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$")
                )
                if (valid) {
                    domainPrefs.edit().putString(profile.id, d).apply()
                    excludedIds.remove(profile.id)
                    persistOptOutState()
                    runBackgroundAutoArm(showToast = true, requestPermissionIfMissing = true)
                    onSaved()
                } else {
                    toast("올바른 주소 형식이 아니에요.")
                }
            }
            .setNegativeButton("취소", null)
            .show()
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
                    persistOptOutState()
                    updateSummaries()
                    if (sheetExpanded) renderProfileCards()
                    lastSnapshot?.let { applyLiveSnapshot(it) }

                    if (autoArmEnabled && controller.hasNearbyPermission()) {
                        val expectedEligible = controller.evaluateEligibility(
                            profiles, effectiveSelectedIds(), localDomainsMap()
                        ).eligible.size
                        val ledger = controller.readOsSuggestionLedger()
                        if (expectedEligible > 0 && ledger.count < expectedEligible) {
                            runBackgroundAutoArm(showToast = false, requestPermissionIfMissing = false)
                        }
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    summarySubView.text = "목록을 불러오지 못했어요: ${e.message}"
                }
            }
        }.start()
    }

    private fun refreshNearbySignals() {
        Thread {
            val found = controller.scanNearbySsidSignals()
            runOnUiThread {
                nearbySignals = found
                updateSummaries()
                if (sheetExpanded) renderProfileCards()
            }
        }.start()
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
        if (requestCode == REQ_NEARBY_WIFI && granted) {
            if (pendingConnectAfterPermission) {
                pendingConnectAfterPermission = false
                pendingAutoArmAfterPermission = false
                triggerConnect()
            } else if (pendingAutoArmAfterPermission) {
                pendingAutoArmAfterPermission = false
                runBackgroundAutoArm(showToast = true, requestPermissionIfMissing = false)
            }
        } else if (requestCode == REQ_LOCATION && granted) {
            controller.refreshNow()
            refreshNearbySignals()
        }
    }

    companion object {
        private const val REQ_NEARBY_WIFI = 201
        private const val REQ_LOCATION = 202
        private const val KEY_AUTO_ARM_ENABLED = "auto_arm_enabled"
        private const val KEY_EXCLUDE_OPEN_WIFI = "exclude_open_wifi"
        private const val KEY_EXCLUDED_IDS = "excluded_profile_ids"
    }
}
