package com.krwifi.auto

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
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
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * KRWiFi Phase 4 Core Shell (Pattern 1: 55:45 Split + System Light/Dark Auto-Sync + 3-Motion Package).
 * - Upper 55%: Full-bleed pluggable DioramaStageView (breathing zoom + ambient venue overlay, zero overlap).
 * - Lower 45%: 100% opaque rounded Control Deck with permanently fixed thumb-zone primary button.
 * - Animated 260ms slide-up 100% opaque Bottom Sheet + smooth scrim fade (zero text bleed-through).
 * - Category-agnostic dynamic filter chips (auto-adapts when Phase 3 profiles.json categories arrive).
 * - Scrollable Settings sheet with bottom inset padding, zero clipping, collapsed Developer Tools.
 * - Preserves Opt-out default ON, Blocker 1/2/3 safety guards, plain Korean copy, and 12 protected files 0-Diff.
 */
class V1HomeActivity : Activity() {

    private val selectionPrefs by lazy { getSharedPreferences("selection", 0) }
    private val domainPrefs by lazy { getSharedPreferences("local_domains", 0) }
    private val uiPrefs by lazy { getSharedPreferences("ui", 0) }

    private lateinit var palette: ShellPalette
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
    private var activeFilterKey: String = FILTER_ALL
    private var sheetExpanded: Boolean = false
    private var lastSnapshot: WifiConnectionController.LiveWifiSnapshot? = null
    private var pendingConnectAfterPermission = false
    private var pendingAutoArmAfterPermission = false

    // Persistent Home Shell Views (55:45 Split)
    private lateinit var rootContainer: FrameLayout
    private lateinit var stageView: ShellDioramaStageView
    private lateinit var topBar: LinearLayout
    private lateinit var venuePill: LinearLayout
    private lateinit var venueIconView: VenueSymbolIconView
    private lateinit var venueLabelView: TextView
    private lateinit var settingsBtn: FrameLayout
    private lateinit var settingsGearIcon: SettingsGearIconView

    // Lower 45% Fixed Thumb-Zone Control Deck
    private lateinit var controlDeck: LinearLayout
    private lateinit var statusBadgePill: LinearLayout
    private lateinit var statusDotView: View
    private lateinit var statusBadgeText: TextView
    private lateinit var heroTitleView: TextView
    private lateinit var heroSubView: TextView
    private lateinit var primaryActionBtn: TextView
    private lateinit var secondaryActionBtn: TextView
    private lateinit var dockBar: LinearLayout
    private lateinit var dockTitleView: TextView
    private lateinit var dockSubView: TextView
    private lateinit var dockChevronView: TextView

    // Animated 100% Opaque Expandable Bottom Sheet + Dim Scrim
    private lateinit var sheetScrim: View
    private lateinit var sheetModal: LinearLayout
    private lateinit var sheetTitleView: TextView
    private lateinit var sheetMetaView: TextView
    private lateinit var sheetOpenSwitch: Switch
    private lateinit var sheetResetBtn: TextView
    private lateinit var filterRow: LinearLayout
    private lateinit var profileListContainer: LinearLayout

    private var suppressSheetSwitchEvent = false
    private var topInsetPx = 0
    private var bottomInsetPx = 0

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = ShellTheme.resolve(this)
        configureEdgeToEdge()

        autoArmEnabled = uiPrefs.getBoolean(KEY_AUTO_ARM_ENABLED, true)
        excludeOpenWifi = uiPrefs.getBoolean(KEY_EXCLUDE_OPEN_WIFI, false)
        excludedIds.addAll(uiPrefs.getStringSet(KEY_EXCLUDED_IDS, emptySet()).orEmpty())
        SkinMatchResolver.clearManualChipOverride()

        controller = WifiConnectionController(this) { msg ->
            android.util.Log.i("KRWiFiShell", msg)
        }

        buildShellHierarchyOnce()
        setContentView(rootContainer)

        loadProfiles(forceRemote = false)
        Scheduler.schedule(this)
    }

    override fun onStart() {
        super.onStart()
        stageView.setAnimationsActive(true)
        controller.startObserving { snapshot ->
            applyLiveSnapshot(snapshot)
        }
        refreshNearbySignals()
    }

    override fun onStop() {
        debouncedAutoArmTask?.let { uiHandler.removeCallbacks(it) }
        stageView.setAnimationsActive(false)
        controller.stopObserving()
        super.onStop()
    }

    override fun onDestroy() {
        debouncedAutoArmTask?.let { uiHandler.removeCallbacks(it) }
        stageView.release()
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
            val navFlags = if (palette.isDark) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(
                navFlags,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }
    }

    private fun buildShellHierarchyOnce() {
        val density = resources.displayMetrics.density
        val screenH = resources.displayMetrics.heightPixels

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(palette.bgCanvas)
        }

        // Layer 1: Upper 55% Full-Bleed Diorama Stage (extends slightly behind deck top radius for seamless join)
        val stageHeightPx = (screenH * 0.60f).toInt().coerceAtLeast(dp(340))
        stageView = ShellDioramaStageView(this)
        rootContainer.addView(
            stageView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                stageHeightPx,
                Gravity.TOP
            )
        )

        // Layer 2: Floating Top Bar over Stage (Venue 1-line pill + 48dp Settings Gear)
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(10))
        }

        venuePill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            setPadding(dp(12), dp(8), dp(14), dp(8))
            background = ShellTheme.pillDrawable(density, palette.topPillFill, palette.topPillStroke)
            elevation = 4f * density
        }
        venueIconView = VenueSymbolIconView(this)
        venuePill.addView(venueIconView, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
            marginEnd = dp(8)
        })
        venueLabelView = TextView(this).apply {
            text = "주변 공간"
            textSize = 13.5f
            setTextColor(palette.topPillText)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        venuePill.addView(venueLabelView)
        topBar.addView(venuePill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        settingsBtn = FrameLayout(this).apply {
            background = ShellTheme.pillDrawable(density, palette.topPillFill, palette.topPillStroke)
            elevation = 4f * density
            isClickable = true
            isFocusable = true
            contentDescription = "설정"
            settingsGearIcon = SettingsGearIconView(this@V1HomeActivity).apply {
                setIconTint(palette.topPillText)
            }
            addView(settingsGearIcon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            setOnClickListener { openSettingsSheet() }
        }
        ShellTheme.attachTactileSpring(settingsBtn, 0.92f)
        topBar.addView(settingsBtn, LinearLayout.LayoutParams(dp(48), dp(48)))

        rootContainer.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        // Layer 3: Lower 45% 100% Opaque Fixed Thumb-Zone Control Deck (Never blocks diorama focal center)
        val deckMinHeightPx = (screenH * 0.43f).toInt().coerceAtLeast(dp(300))
        controlDeck = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = deckMinHeightPx
            background = ShellTheme.topRoundedSurface(density, palette.deckSurface, topRadiusDp = 28f)
            elevation = 12f * density
            setPadding(dp(24), dp(22), dp(24), dp(16))
        }

        // Status Badge Pill ("● 안전하게 연결됨")
        statusBadgePill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(5), dp(12), dp(5))
            background = ShellTheme.pillDrawable(density, ShellTheme.tintedFill(palette.accentBlue, 0x1E))
        }
        statusDotView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.accentBlue)
            }
        }
        statusBadgePill.addView(statusDotView, LinearLayout.LayoutParams(dp(8), dp(8)).apply {
            marginEnd = dp(6)
        })
        statusBadgeText = TextView(this).apply {
            text = "자동 연결 준비"
            textSize = 12f
            setTextColor(palette.accentBlue)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
        }
        statusBadgePill.addView(statusBadgeText)
        controlDeck.addView(statusBadgePill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // Hero Title (SSID when connected / Auto-connect summary when idle)
        heroTitleView = TextView(this).apply {
            text = "공공 Wi-Fi 준비 중"
            textSize = 24f
            setTextColor(palette.textPrimary)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        controlDeck.addView(heroTitleView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        // Hero Subtitle (Security + Signal or Everyday Status)
        heroSubView = TextView(this).apply {
            text = "앱을 닫아도 근처에 가면 자동으로 연결돼요"
            textSize = 14f
            setTextColor(palette.textSecondary)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.35f)
        }
        controlDeck.addView(heroSubView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        // Flexible spacer keeps Primary Action Button + Bottom Dock anchored consistently in the Thumb Zone
        controlDeck.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))

        // Permanently Fixed Thumb-Zone Primary Action Button (with tactile spring)
        primaryActionBtn = TextView(this).apply {
            text = "자동 연결 켜기"
            textSize = 15.5f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(54)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = ShellTheme.roundedSurface(density, palette.accentBlue, radiusDp = 16f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onPrimaryActionTapped() }
        }
        ShellTheme.attachTactileSpring(primaryActionBtn, 0.96f)
        controlDeck.addView(primaryActionBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })

        // Contextual Secondary Escape Hatch / Permission Chip (only visible when actionable)
        secondaryActionBtn = TextView(this).apply {
            visibility = View.GONE
            textSize = 13f
            setTextColor(palette.textSecondary)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = ShellTheme.roundedSurface(density, palette.cardSurface, radiusDp = 12f)
            isClickable = true
            isFocusable = true
        }
        ShellTheme.attachTactileSpring(secondaryActionBtn, 0.97f)
        controlDeck.addView(secondaryActionBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        // Subtle Hairline Divider above Wi-Fi List Dock
        controlDeck.addView(View(this).apply {
            setBackgroundColor(palette.divider)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1)).apply {
            topMargin = dp(16)
            bottomMargin = dp(8)
        })

        // Docked Bottom Bar -> Opens 100% Opaque Animated Bottom Sheet
        dockBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            isClickable = true
            isFocusable = true
            setOnClickListener { setSheetExpanded(true) }
        }
        ShellTheme.attachTactileSpring(dockBar, 0.98f)

        val dockTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dockTitleView = TextView(this).apply {
            text = "공공 Wi-Fi 목록"
            textSize = 15f
            setTextColor(palette.textPrimary)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        dockSubView = TextView(this).apply {
            text = "목록을 불러오고 있어요"
            textSize = 12.5f
            setTextColor(palette.textMuted)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        dockTextCol.addView(dockTitleView)
        dockTextCol.addView(dockSubView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })
        dockBar.addView(dockTextCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(12)
        })

        dockChevronView = TextView(this).apply {
            text = "목록 ▲"
            textSize = 12.5f
            setTextColor(palette.textSecondary)
            setTypeface(null, Typeface.BOLD)
            minimumHeight = dp(36)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = ShellTheme.pillDrawable(density, palette.chipSurface)
        }
        dockBar.addView(dockChevronView)
        controlDeck.addView(dockBar)

        rootContainer.addView(
            controlDeck,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        // Layer 4: Smooth Fade Dim Scrim (blocks background bleed & taps while sheet is open)
        sheetScrim = View(this).apply {
            setBackgroundColor(palette.scrimDim)
            visibility = View.GONE
            alpha = 0f
            isClickable = true
            setOnClickListener { setSheetExpanded(false) }
        }
        rootContainer.addView(
            sheetScrim,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Layer 5: 100% Opaque Animated Slide-Up Bottom Sheet (zero bleed-through)
        val modalH = (screenH * 0.80f).toInt().coerceAtLeast(dp(440))
        sheetModal = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ShellTheme.topRoundedSurface(density, palette.deckSurface, topRadiusDp = 28f)
            elevation = 20f * density
            visibility = View.GONE
            isClickable = true
        }

        val handleBar = View(this).apply {
            background = ShellTheme.pillDrawable(density, palette.handleBar)
        }
        sheetModal.addView(handleBar, LinearLayout.LayoutParams(dp(34), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(10)
        })

        val sheetHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(24), dp(10), dp(24), dp(10))
        }
        val sheetTitleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sheetTitleView = TextView(this).apply {
            text = "공공 Wi-Fi 목록"
            textSize = 17f
            setTextColor(palette.textPrimary)
            setTypeface(null, Typeface.BOLD)
        }
        sheetMetaView = TextView(this).apply {
            text = "불러오는 중..."
            textSize = 12.5f
            setTextColor(palette.textMuted)
        }
        sheetTitleCol.addView(sheetTitleView)
        sheetTitleCol.addView(sheetMetaView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })
        sheetHeader.addView(sheetTitleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(12)
        })

        val closeSheetBtn = TextView(this).apply {
            text = "닫기 ▼"
            textSize = 12.5f
            setTextColor(palette.textSecondary)
            setTypeface(null, Typeface.BOLD)
            minimumHeight = dp(38)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = ShellTheme.pillDrawable(density, palette.chipSurface)
            isClickable = true
            isFocusable = true
            setOnClickListener { setSheetExpanded(false) }
        }
        ShellTheme.attachTactileSpring(closeSheetBtn, 0.94f)
        sheetHeader.addView(closeSheetBtn)
        sheetModal.addView(sheetHeader)

        // Blocker 1 Bulk Toggle Card inside Bottom Sheet
        val openRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = ShellTheme.roundedSurface(density, palette.cardSurface, radiusDp = 16f)
        }
        val openTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        openTextCol.addView(TextView(this).apply {
            text = "비밀번호 없는 Wi-Fi 포함"
            textSize = 14f
            setTextColor(palette.textPrimary)
            setTypeface(null, Typeface.BOLD)
        })
        openTextCol.addView(TextView(this).apply {
            text = "끄면 비밀번호·보안 인증 Wi-Fi만 자동 연결해요"
            textSize = 12f
            setTextColor(palette.textMuted)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })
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
        sheetModal.addView(openRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(24)
            marginEnd = dp(24)
            bottomMargin = dp(10)
        })

        // Reset Exclusions button
        sheetResetBtn = TextView(this).apply {
            text = "제외 설정 초기화 (전체 다시 켜기)"
            textSize = 13f
            setTextColor(palette.accentBlue)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = ShellTheme.roundedSurface(
                density,
                ShellTheme.tintedFill(palette.accentBlue, 0x1E),
                radiusDp = 12f
            )
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener { resetAllExclusions() }
        }
        ShellTheme.attachTactileSpring(sheetResetBtn, 0.97f)
        sheetModal.addView(sheetResetBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(24)
            marginEnd = dp(24)
            bottomMargin = dp(10)
        })

        // Category-Agnostic Dynamic Filter Chips
        val filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(24), 0, dp(24), dp(10))
            clipToPadding = false
        }
        filterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filterScroll.addView(filterRow)
        sheetModal.addView(filterScroll)

        // Profile Cards List
        val listScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        profileListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(2), dp(24), dp(28))
        }
        listScroll.addView(profileListContainer)
        sheetModal.addView(listScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        rootContainer.addView(
            sheetModal,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                modalH,
                Gravity.BOTTOM
            )
        )

        // System Bars Inset Safe Padding (Galaxy S24+ status bar & gesture nav bar)
        rootContainer.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            topInsetPx = bars.top
            bottomInsetPx = bars.bottom
            topBar.setPadding(dp(20), topInsetPx + dp(12), dp(20), dp(10))
            controlDeck.setPadding(dp(24), dp(22), dp(24), bottomInsetPx + dp(14))
            sheetModal.setPadding(0, 0, 0, bottomInsetPx)
            insets
        }

        renderDynamicFilterChips()
    }

    /**
     * Smooth 260ms Bottom Sheet Slide-Up / Slide-Down + Scrim Fade (Motion #2).
     */
    private fun setSheetExpanded(expanded: Boolean) {
        if (sheetExpanded == expanded) return
        sheetExpanded = expanded

        val slideDist = (resources.displayMetrics.heightPixels * 0.82f)
        if (expanded) {
            syncSheetSwitchState()
            refreshNearbySignals()
            renderDynamicFilterChips()
            renderProfileCards()

            sheetScrim.animate().cancel()
            sheetModal.animate().cancel()

            sheetScrim.visibility = View.VISIBLE
            sheetScrim.alpha = 0f
            sheetScrim.animate().alpha(1f).setDuration(240L).start()

            sheetModal.visibility = View.VISIBLE
            sheetModal.translationY = slideDist
            sheetModal.animate()
                .translationY(0f)
                .setDuration(260L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .setListener(null)
                .start()
        } else {
            sheetScrim.animate().cancel()
            sheetModal.animate().cancel()

            sheetScrim.animate()
                .alpha(0f)
                .setDuration(210L)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (!sheetExpanded) sheetScrim.visibility = View.GONE
                    }
                }).start()

            sheetModal.animate()
                .translationY(slideDist)
                .setDuration(230L)
                .setInterpolator(DecelerateInterpolator())
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (!sheetExpanded) sheetModal.visibility = View.GONE
                    }
                }).start()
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
        val accent = ShellTheme.stateAccent(palette, snap.visualState, pausedVisual)

        stageView.updateStage(
            venueId = preset.id,
            state = snap.visualState,
            isDark = palette.isDark,
            masterPaused = pausedVisual,
            animate = true
        )

        venueIconView.setVenue(preset.id, accent)
        venueLabelView.text = ShellTheme.cleanVenueLabel(preset.id, SkinMatchResolver.safeLabel(preset))

        // Style Status Pill
        (statusDotView.background as? GradientDrawable)?.setColor(accent)
        statusBadgePill.background = ShellTheme.pillDrawable(density, ShellTheme.tintedFill(accent, 0x1E))
        statusBadgeText.setTextColor(accent)

        when (snap.visualState) {
            ConnectionVisualState.IDLE -> {
                statusBadgeText.text = when {
                    !snap.wifiEnabled -> "Wi-Fi 꺼짐"
                    !autoArmEnabled -> "자동 연결 일시 중지"
                    snap.osSuggestionCount > 0 -> "자동 연결 대기 중"
                    else -> "자동 연결 준비"
                }
                heroTitleView.text = when {
                    !snap.wifiEnabled -> "Wi-Fi가 꺼져 있어요"
                    !autoArmEnabled -> "자동 연결 일시 중지"
                    snap.osSuggestionCount > 0 -> "공공 Wi-Fi ${snap.osSuggestionCount}곳 대기"
                    else -> "자동 연결을 켜 보세요"
                }
                heroSubView.text = snap.statusHint ?: when {
                    !snap.wifiEnabled -> "Wi-Fi를 켜면 근처 공공 Wi-Fi에 자동 연결돼요"
                    !autoArmEnabled -> "아래 버튼을 눌러 자동 연결을 다시 켜세요"
                    snap.osSuggestionCount > 0 -> "앱을 닫아도 근처에 가면 알아서 연결돼요"
                    else -> "아래 버튼을 눌러 자동 연결을 시작하세요"
                }
                val isPrimaryEmphasis = !autoArmEnabled || (snap.wifiEnabled && snap.osSuggestionCount == 0)
                primaryActionBtn.text = when {
                    !snap.wifiEnabled -> "Wi-Fi 켜기"
                    !autoArmEnabled -> "자동 연결 다시 켜기"
                    snap.osSuggestionCount > 0 -> "자동 연결 일시 중지"
                    else -> "자동 연결 켜기"
                }
                stylePrimaryButton(density, emphasized = isPrimaryEmphasis)
            }
            ConnectionVisualState.SCANNING -> {
                statusBadgeText.text = "주변 Wi-Fi 찾는 중"
                heroTitleView.text = "자동 연결 준비 중"
                heroSubView.text = snap.statusHint ?: "대기 목록을 확인하고 있어요"
                primaryActionBtn.text = "자동 연결 일시 중지"
                stylePrimaryButton(density, emphasized = false)
            }
            ConnectionVisualState.SECURE_CONNECTED -> {
                val ssidLabel = snap.displaySsid ?: "보안 Wi-Fi"
                val sec = WifiConnectionController.securityLabel(snap.securityType)
                val sig = WifiConnectionController.signalLabel(snap.rssiDbm)
                statusBadgeText.text = "안전하게 연결됨"
                heroTitleView.text = ssidLabel
                heroSubView.text = snap.statusHint
                    ?: listOfNotNull(sec, sig.takeIf { it.isNotBlank() }).joinToString(" · ")
                primaryActionBtn.text = "연결 끊기"
                stylePrimaryButton(density, emphasized = false)
            }
            ConnectionVisualState.OPEN_WARNING -> {
                val ssidLabel = snap.displaySsid ?: "개방형 Wi-Fi"
                val sig = WifiConnectionController.signalLabel(snap.rssiDbm)
                statusBadgeText.text = "비밀번호 없음 · 주의"
                heroTitleView.text = ssidLabel
                heroSubView.text = snap.statusHint
                    ?: listOfNotNull("보안 약함 · 민감 정보 주의", sig.takeIf { it.isNotBlank() }).joinToString(" · ")
                primaryActionBtn.text = "연결 끊기"
                stylePrimaryButton(density, emphasized = false)
            }
        }

        // Contextual Secondary Escape Hatch / Permission Action
        val connectedManaged = if (snap.isConnected && snap.isManagedSuggestionActive) {
            findConnectedManagedProfile(snap)
        } else null
        val connectedIsTemp = snap.isConnected && snap.isManagedSuggestionActive &&
            snap.displaySsid != null &&
            controller.activeTempTestSsid()?.equals(snap.displaySsid, ignoreCase = true) == true

        when {
            Build.VERSION.SDK_INT >= 33 && !controller.hasNearbyPermission() -> {
                secondaryActionBtn.visibility = View.VISIBLE
                secondaryActionBtn.setTextColor(palette.accentBlue)
                secondaryActionBtn.background = ShellTheme.roundedSurface(
                    density, ShellTheme.tintedFill(palette.accentBlue, 0x1C), 12f
                )
                secondaryActionBtn.text = "근처 Wi-Fi 권한 허용하기"
                secondaryActionBtn.setOnClickListener {
                    pendingAutoArmAfterPermission = true
                    requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), REQ_NEARBY_WIFI)
                }
            }
            connectedManaged != null || connectedIsTemp -> {
                secondaryActionBtn.visibility = View.VISIBLE
                secondaryActionBtn.setTextColor(palette.accentWarn)
                secondaryActionBtn.background = ShellTheme.roundedSurface(
                    density, ShellTheme.tintedFill(palette.accentWarn, 0x1E), 12f
                )
                secondaryActionBtn.text = "이 Wi-Fi 자동 연결 끄기 (${snap.displaySsid})"
                secondaryActionBtn.setOnClickListener { excludeCurrentManagedWifi(snap) }
            }
            snap.ssidMasked && !controller.hasLocationPermission() -> {
                secondaryActionBtn.visibility = View.VISIBLE
                secondaryActionBtn.setTextColor(palette.textSecondary)
                secondaryActionBtn.background = ShellTheme.roundedSurface(density, palette.cardSurface, 12f)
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

    private fun stylePrimaryButton(density: Float, emphasized: Boolean) {
        if (emphasized) {
            primaryActionBtn.setTextColor(0xFFFFFFFF.toInt())
            primaryActionBtn.background = ShellTheme.roundedSurface(density, palette.accentBlue, radiusDp = 16f)
        } else {
            primaryActionBtn.setTextColor(palette.textPrimary)
            primaryActionBtn.background = ShellTheme.roundedSurface(density, palette.secondaryBtnBg, radiusDp = 16f)
        }
    }

    private fun updateSummaries() {
        val snap = lastSnapshot
        val osCount = snap?.osSuggestionCount ?: controller.readOsSuggestionLedger().count
        val nearbyMatched = profiles.count { p ->
            val norm = SkinMatchResolver.normalizeSsid(p.ssid)
            norm != null && nearbySignals.containsKey(norm)
        }

        if (profiles.isEmpty()) {
            dockSubView.text = "목록을 불러오고 있어요"
            sheetMetaView.text = "불러오는 중..."
            return
        }

        val summary = controller.evaluateEligibility(profiles, optOutCandidateIds(), localDomainsMap())
        val modePrefix = if (excludeOpenWifi) "보안만 · " else ""
        val nearbyPrefix = if (nearbyMatched > 0) "근처 ${nearbyMatched}곳 · " else ""

        dockTitleView.text = "공공 Wi-Fi (${osCount}/${profiles.size})"
        dockSubView.text = "${nearbyPrefix}${modePrefix}바로 연결 ${summary.eligible.size}곳 · 보안 주소 필요 ${summary.missingDomainEap.size}곳"

        sheetTitleView.text = "공공 Wi-Fi (${osCount}/${profiles.size})"
        sheetMetaView.text = "${modePrefix}바로 연결 ${summary.eligible.size}곳 · 보안 주소 필요 ${summary.missingDomainEap.size}곳"
        sheetResetBtn.visibility = if (excludedIds.isNotEmpty() || excludeOpenWifi) View.VISIBLE else View.GONE
    }

    /**
     * Category-agnostic filter chips: automatically reflects whatever categories exist in profiles.json
     * so future Phase 3 DB expansion needs zero UI layout rewrites.
     */
    private fun buildDynamicFilterPairs(): List<Pair<String, String>> {
        val out = mutableListOf(
            FILTER_ALL to "전체",
            FILTER_SECURE to "보안",
            FILTER_OPEN to "개방"
        )
        val seenCats = LinkedHashSet<String>()
        for (p in profiles) {
            val cat = p.category.trim().lowercase()
            if (cat.isNotEmpty()) seenCats.add(cat)
        }
        for (cat in seenCats) {
            val label = when (cat) {
                "transit" -> "교통"
                "public", "municipal" -> "공공"
                "brand", "cafe" -> "매장 · 카페"
                "airport" -> "공항"
                "medical", "campus" -> "병원 · 학교"
                else -> cat
            }
            val key = "cat:$label"
            if (out.none { it.first == key }) {
                out.add(key to label)
            }
        }
        out.add(FILTER_OFF to "꺼둠")
        return out
    }

    private fun categoryGroupLabel(rawCategory: String): String = when (rawCategory.trim().lowercase()) {
        "transit" -> "교통"
        "public", "municipal" -> "공공"
        "brand", "cafe" -> "매장 · 카페"
        "airport" -> "공항"
        "medical", "campus" -> "병원 · 학교"
        else -> rawCategory.trim().lowercase()
    }

    private fun renderDynamicFilterChips() {
        val density = resources.displayMetrics.density
        filterRow.removeAllViews()
        val pairs = buildDynamicFilterPairs()
        if (pairs.none { it.first == activeFilterKey }) {
            activeFilterKey = FILTER_ALL
        }
        for ((key, label) in pairs) {
            val active = key == activeFilterKey
            val chip = TextView(this).apply {
                text = label
                textSize = 13f
                setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (active) 0xFFFFFFFF.toInt() else palette.textSecondary)
                minimumHeight = dp(40)
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = ShellTheme.pillDrawable(
                    density = density,
                    fillColor = if (active) palette.accentBlue else palette.chipSurface
                )
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    activeFilterKey = key
                    renderDynamicFilterChips()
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
            when {
                activeFilterKey == FILTER_ALL -> true
                activeFilterKey == FILTER_SECURE -> p.authType != "OPEN"
                activeFilterKey == FILTER_OPEN -> p.authType == "OPEN"
                activeFilterKey == FILTER_OFF -> isOff
                activeFilterKey.startsWith("cat:") -> {
                    val targetLabel = activeFilterKey.removePrefix("cat:")
                    categoryGroupLabel(p.category) == targetLabel
                }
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
                text = if (activeFilterKey == FILTER_OFF) "꺼 둔 공공 Wi-Fi가 없어요." else "표시할 Wi-Fi가 없어요."
                textSize = 14f
                setTextColor(palette.textMuted)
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
                background = ShellTheme.roundedSurface(density, palette.cardSurface, radiusDp = 16f)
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
                setTextColor(if (isEnabledNow) palette.textPrimary else palette.textMuted)
                setTypeface(null, Typeface.BOLD)
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
            }
            val subView = TextView(this).apply {
                text = "${p.displayName} · ${p.provider}"
                textSize = 12f
                setTextColor(palette.textMuted)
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

            val badgeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val (badgeText, badgeColor) = when {
                blockedByOpenToggle -> "개방형 일괄 제외" to palette.textMuted
                excludedIds.contains(p.id) -> "꺼짐" to palette.textMuted
                p.authType == "OPEN" -> "비밀번호 없음 · 주의" to palette.accentWarn
                p.authType == "WPA2_PSK" -> "보안 Wi-Fi" to palette.accentSecure
                needsDomain -> "보안 주소 입력 필요" to palette.accentWarn
                else -> "보안 연결 준비됨" to palette.accentSecure
            }
            badgeRow.addView(makeCalmBadge(badgeText, badgeColor))

            if (armedInOs && isEnabledNow && autoArmEnabled) {
                badgeRow.addView(
                    makeCalmBadge("자동 연결 켜짐", palette.accentSecure),
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(6) }
                )
            }
            if (rssi != null) {
                badgeRow.addView(
                    makeCalmBadge("근처 있음", palette.accentBlue),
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

            if (p.authType == "EAP_PEAP" && p.tier == 3) {
                val actionRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val domainBtn = TextView(this).apply {
                    text = if (needsDomain) "보안 주소 입력" else "주소: ${localDomain.orEmpty()}"
                    textSize = 12f
                    setTextColor(palette.accentBlue)
                    setTypeface(null, Typeface.BOLD)
                    minimumHeight = dp(38)
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    background = ShellTheme.pillDrawable(
                        density,
                        ShellTheme.tintedFill(palette.accentBlue, 0x1E)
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
                    setTextColor(palette.textSecondary)
                    minimumHeight = dp(38)
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    background = ShellTheme.pillDrawable(density, palette.chipSurface)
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
            background = ShellTheme.pillDrawable(density, ShellTheme.tintedFill(color, 0x1E))
        }
    }

    /**
     * Clean Adaptive Settings Sheet:
     * - Rounded opaque surface synced with Light/Dark mode.
     * - Guaranteed ScrollView + bottom inset padding + 84% height cap (zero clipping).
     * - Developer Tools collapsed under 1 expandable row at bottom.
     */
    private fun openSettingsSheet() {
        val density = resources.displayMetrics.density
        val maxDialogH = (resources.displayMetrics.heightPixels * 0.84f).toInt().coerceAtLeast(dp(420))

        val outerWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ShellTheme.roundedSurface(density, palette.deckSurface, radiusDp = 24f)
        }

        var dialogRef: AlertDialog? = null

        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(20), dp(14), dp(20), dp(10))
        }
        val titleView = TextView(this).apply {
            text = "설정"
            textSize = 18f
            setTextColor(palette.textPrimary)
            setTypeface(null, Typeface.BOLD)
        }
        val closeBtn = TextView(this).apply {
            text = "닫기"
            textSize = 13f
            setTextColor(palette.textSecondary)
            setTypeface(null, Typeface.BOLD)
            minimumHeight = dp(40)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = ShellTheme.pillDrawable(density, palette.chipSurface)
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
            setPadding(dp(20), dp(6), dp(20), bottomInsetPx + dp(32))
        }

        // Group 1: Auto-connect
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
            setTextColor(palette.textPrimary)
            setTypeface(null, Typeface.BOLD)
        })
        openCol.addView(TextView(this).apply {
            text = "끄면 암호화된 보안 Wi-Fi만 자동 연결"
            textSize = 12f
            setTextColor(palette.textMuted)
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

        // Group 3: Collapsed Developer Tools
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
            setTextColor(palette.textSecondary)
            setTypeface(null, Typeface.BOLD)
        }
        val devArrow = TextView(this).apply {
            text = "열기 ▸"
            textSize = 12f
            setTextColor(palette.textMuted)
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
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        outerWrap.post {
            if (outerWrap.height > maxDialogH) {
                dlg.window?.setLayout(
                    (resources.displayMetrics.widthPixels * 0.92f).toInt(),
                    maxDialogH
                )
            }
        }
    }

    private fun makeSectionLabel(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 12.5f
            setTextColor(palette.textMuted)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(6), 0, dp(6), dp(8))
        }
    }

    private fun makeGroupedCard(density: Float): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ShellTheme.roundedSurface(density, palette.cardSurface, radiusDp = 18f)
        }
    }

    private fun makeDivider(): View {
        return View(this).apply {
            setBackgroundColor(palette.divider)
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
                setTextColor(palette.textPrimary)
                setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(this@V1HomeActivity).apply {
                text = subtitle
                textSize = 12f
                setTextColor(palette.textMuted)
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
                setTextColor(palette.textPrimary)
                setPadding(dp(18), dp(14), dp(18), dp(18))
                setBackgroundColor(palette.deckSurface)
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
                    renderDynamicFilterChips()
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
                    dockSubView.text = "목록을 불러오지 못했어요: ${e.message}"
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
        private const val FILTER_ALL = "all"
        private const val FILTER_SECURE = "secure"
        private const val FILTER_OPEN = "open"
        private const val FILTER_OFF = "off"
    }
}
