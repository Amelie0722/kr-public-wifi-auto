package com.krwifi.auto

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * KRWiFi v0.1.5 Home Activity — Samsung One UI Native Dark Redesign.
 * - Pure native Android View + WindowInsets API (zero AndroidX dependencies).
 * - Single-column upper hero (#000000) with topInset + 16dp safe spacing and 0px status bar overlap.
 * - Persistent One UI dark bottom sheet (#101012) with 22dp cards (#17171A), #3E91FF switches/accents.
 * - Single-source profile bucket aggregation (activeReadyCount + manualExcludedCount + reviewProfiles == totalCount)
 *   and B-plan collapsible '수동 설정·확인 필요' section at bottom of main list.
 * - Preserves Galaxy 3-line portal guide card, Seven_wifi one-time default-OFF migration,
 *   security address dialog, Captive Portal 1-tap launch, and all 0-Diff protected files.
 */
class V1HomeActivity : Activity() {

    private data class ProfileBuckets(
        val totalCount: Int,
        val mainProfiles: List<Profile>,
        val reviewProfiles: List<Profile>,
        val activeReadyCount: Int,
        val manualExcludedCount: Int
    )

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
    private var activeFilterKey: String = FILTER_ALL
    private var sheetCollapsed: Boolean = true
    private var lastSnapshot: WifiConnectionController.LiveWifiSnapshot? = null
    private var pendingConnectAfterPermission = false
    private var pendingAutoArmAfterPermission = false

    private lateinit var rootContainer: FrameLayout
    private lateinit var mainColumn: LinearLayout
    private lateinit var heroSection: LinearLayout
    private lateinit var statusBadgePill: LinearLayout
    private lateinit var statusDotView: View
    private lateinit var statusBadgeText: TextView
    private lateinit var settingsBtn: FrameLayout
    private lateinit var gearIconDrawable: GearIconDrawable
    private lateinit var heroTitleView: TextView
    private lateinit var heroSubView: TextView
    private lateinit var telemetryHudPill: LinearLayout
    private lateinit var telemetryDotView: View
    private lateinit var primaryActionBtn: TextView
    private lateinit var secondaryRow: LinearLayout
    private lateinit var secondaryLeftBtn: TextView
    private lateinit var secondaryRightBtn: TextView

    private lateinit var sheetSpacer: View
    private lateinit var wifiSheetScrim: View
    private lateinit var sheetContainer: LinearLayout
    private lateinit var sheetTitleView: TextView
    private lateinit var sheetMetaView: TextView
    private lateinit var sheetChevronView: TextView
    private lateinit var sheetScroll: ScrollView
    private lateinit var sheetOpenSwitch: Switch
    private lateinit var sheetResetBtn: TextView
    private lateinit var filterRow: LinearLayout
    private lateinit var profileListContainer: LinearLayout

    // Stage 1 UI/UX views (pure Android View/Canvas, zero AndroidX)
    private lateinit var skylineView: SkylineBPlusView
    private lateinit var dioramaView: DioramaWorldView
    private lateinit var powerDialView: CeramicPowerDialView
    private lateinit var dialSubLabelView: TextView
    private lateinit var homeQuickChip: TextView
    private lateinit var glassSheetScrim: View
    private lateinit var glassSettingsSheet: GlassSettingsSheet
    private lateinit var previewBarContainer: LinearLayout
    private lateinit var previewTabRow: LinearLayout
    private lateinit var previewChipRow: LinearLayout
    private val fontMedium: Typeface by lazy { resources.getFont(R.font.pretendard_medium) }
    private val fontBold: Typeface by lazy { resources.getFont(R.font.pretendard_bold) }
    private var isGlassSheetVisible: Boolean = false
    private var isPreviewBarVisible: Boolean = false
    private var activePreviewTab: Int = 0
    private var previewCategory: DioramaWorldView.Category? = null
    private var previewSeasonIdx: Int? = null
    private var previewTimeIdx: Int? = null
    private var previewStateMode: Int? = null // null=real, 0=OFF, 1=SCANNING, 2=ON, 3=PORTAL_WAITING

    // 2-layer gyro parallax sensor state
    private var sensorManager: SensorManager? = null
    private var parallaxSensor: Sensor? = null
    private var parallaxRegistered = false
    private var filteredTiltX = 0f
    private var filteredTiltY = 0f
    private val rotMatrix = FloatArray(9)
    private val orientAngles = FloatArray(3)
    private val parallaxListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val rawX: Float
            val rawY: Float
            when (event.sensor.type) {
                Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                    SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                    SensorManager.getOrientation(rotMatrix, orientAngles)
                    // roll (index 2) -> horizontal tilt, pitch (index 1) -> vertical tilt
                    rawX = (orientAngles[2] / 0.45f).coerceIn(-1f, 1f)
                    rawY = ((orientAngles[1] + 0.35f) / 0.45f).coerceIn(-1f, 1f)
                }
                Sensor.TYPE_GRAVITY -> {
                    rawX = (-event.values[0] / 4.5f).coerceIn(-1f, 1f)
                    rawY = ((event.values[1] - 4.0f) / 4.5f).coerceIn(-1f, 1f)
                }
                else -> return
            }
            val alpha = 0.12f
            filteredTiltX += (rawX - filteredTiltX) * alpha
            filteredTiltY += (rawY - filteredTiltY) * alpha
            val maxPx = 11f * resources.displayMetrics.density
            val pxX = filteredTiltX * maxPx
            val pxY = filteredTiltY * maxPx
            if (::skylineView.isInitialized) skylineView.setParallaxOffset(pxX, pxY)
            if (::dioramaView.isInitialized) dioramaView.setParallaxOffset(pxX, pxY)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private var suppressSheetSwitchEvent = false
    private var insetsListenerInstalled = false
    private var initialHeroLeft = 0
    private var initialHeroTop = 0
    private var initialHeroRight = 0
    private var initialHeroBottom = 0
    private var initialSheetLeft = 0
    private var initialSheetTop = 0
    private var initialSheetRight = 0
    private var initialSheetBottom = 0
    private var topInsetPx = 0
    private var bottomInsetPx = 0

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureEdgeToEdge()

        autoArmEnabled = uiPrefs.getBoolean(KEY_AUTO_ARM_ENABLED, true)
        excludeOpenWifi = uiPrefs.getBoolean(KEY_EXCLUDE_OPEN_WIFI, false)
        if (uiPrefs.contains(KEY_EXCLUDED_IDS)) {
            excludedIds.addAll(uiPrefs.getStringSet(KEY_EXCLUDED_IDS, emptySet()).orEmpty())
        }
        if (!uiPrefs.getBoolean(KEY_MIGRATED_SEVEN_WIFI_DEFAULT_OFF_V1, false)) {
            excludedIds.add(SEVEN_WIFI_PROFILE_ID)
            uiPrefs.edit()
                .putStringSet(KEY_EXCLUDED_IDS, excludedIds.toSet())
                .putBoolean(KEY_MIGRATED_SEVEN_WIFI_DEFAULT_OFF_V1, true)
                .apply()
        }
        SkinMatchResolver.clearManualChipOverride()

        controller = WifiConnectionController(this) { msg ->
            android.util.Log.i("KRWiFiPortal", msg)
        }

        buildOneUiHierarchyOnce()
        setContentView(rootContainer)
        installWindowInsetsOnce()

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        parallaxSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)

        loadProfiles(forceRemote = false)
        Scheduler.schedule(this)
    }

    override fun onStart() {
        super.onStart()
        requestInsetsSync()
        skylineView.refreshTimeState()
        syncNightModeAppearance(skylineView.isNightMode)
        skylineView.resumeAmbientLoop()
        dioramaView.resumePhysicsLoop()
        powerDialView.resumeScanAnimation()
        controller.startObserving { snapshot ->
            applyLiveSnapshot(snapshot)
        }
        refreshNearbySignals()
    }

    override fun onResume() {
        super.onResume()
        val prefAutoArm = uiPrefs.getBoolean(KEY_AUTO_ARM_ENABLED, true)
        if (prefAutoArm != autoArmEnabled) {
            autoArmEnabled = prefAutoArm
            lastSnapshot?.let { applyLiveSnapshot(it) }
            updateSummaries()
            controller.refreshNow()
        }
        if (::skylineView.isInitialized) skylineView.resumeAmbientLoop()
        if (::dioramaView.isInitialized) dioramaView.resumePhysicsLoop()
        if (::powerDialView.isInitialized) powerDialView.resumeScanAnimation()
        registerParallaxSensorIfAllowed()
    }

    override fun onPause() {
        unregisterParallaxSensor()
        if (::skylineView.isInitialized) skylineView.stopAmbientLoop()
        if (::dioramaView.isInitialized) dioramaView.stopPhysicsLoop()
        if (::powerDialView.isInitialized) powerDialView.stopScanAnimation()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyDarkSystemBarAppearance()
            requestInsetsSync()
        }
    }

    override fun onStop() {
        debouncedAutoArmTask?.let { uiHandler.removeCallbacks(it) }
        unregisterParallaxSensor()
        if (::dioramaView.isInitialized) dioramaView.stopPhysicsLoop()
        if (::powerDialView.isInitialized) powerDialView.stopScanAnimation()
        if (::skylineView.isInitialized) skylineView.stopFade()
        controller.stopObserving()
        super.onStop()
    }

    private fun registerParallaxSensorIfAllowed() {
        if (parallaxRegistered) return
        val sm = sensorManager ?: return
        val sensor = parallaxSensor ?: return
        val scale = runCatching {
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        if (scale <= 0f) return
        parallaxRegistered = sm.registerListener(parallaxListener, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    private fun unregisterParallaxSensor() {
        if (parallaxRegistered) {
            sensorManager?.unregisterListener(parallaxListener)
            parallaxRegistered = false
        }
        filteredTiltX = 0f
        filteredTiltY = 0f
        if (::skylineView.isInitialized) skylineView.setParallaxOffset(0f, 0f)
        if (::dioramaView.isInitialized) dioramaView.setParallaxOffset(0f, 0f)
    }

    override fun onDestroy() {
        debouncedAutoArmTask?.let { uiHandler.removeCallbacks(it) }
        previewCategory = null
        previewSeasonIdx = null
        previewTimeIdx = null
        previewStateMode = null
        controller.shutdown()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun configureEdgeToEdge() {
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.decorView.setBackgroundColor(COLOR_BG_ROOT)
        window.decorView.post { applyDarkSystemBarAppearance() }
    }

    private fun applyDarkSystemBarAppearance() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }
    }

    private fun resolveStatusBarHeightFallbackPx(): Int {
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val fromRes = if (resId > 0) resources.getDimensionPixelSize(resId) else 0
        return if (fromRes > 0) fromRes else dp(28)
    }

    private fun extractTopInsetPx(insets: WindowInsets?): Int {
        val raw = if (insets == null) {
            0
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.getInsets(
                WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
            ).top
        } else {
            @Suppress("DEPRECATION")
            insets.systemWindowInsetTop
        }
        return if (raw > 0) raw else resolveStatusBarHeightFallbackPx()
    }

    private fun extractBottomInsetPx(insets: WindowInsets?): Int {
        if (insets == null) return 0
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.getInsets(WindowInsets.Type.systemBars()).bottom
        } else {
            @Suppress("DEPRECATION")
            insets.systemWindowInsetBottom
        }
    }

    private fun applyResolvedInsets(resolvedTop: Int, resolvedBottom: Int) {
        val safeTop = if (resolvedTop > 0) resolvedTop else resolveStatusBarHeightFallbackPx()
        val safeBottom = resolvedBottom.coerceAtLeast(0)
        topInsetPx = safeTop
        bottomInsetPx = safeBottom

        val targetHeroTop = initialHeroTop + safeTop + dp(16)
        val targetHeroBottom = (if (isPreviewBarVisible) dp(148) else dp(76)) + safeBottom
        if (heroSection.paddingTop != targetHeroTop ||
            heroSection.paddingLeft != initialHeroLeft ||
            heroSection.paddingRight != initialHeroRight ||
            heroSection.paddingBottom != targetHeroBottom
        ) {
            heroSection.setPadding(
                initialHeroLeft,
                targetHeroTop,
                initialHeroRight,
                targetHeroBottom
            )
        }

        val targetSheetBottom = initialSheetBottom + safeBottom
        if (sheetContainer.paddingBottom != targetSheetBottom ||
            sheetContainer.paddingLeft != initialSheetLeft ||
            sheetContainer.paddingTop != initialSheetTop ||
            sheetContainer.paddingRight != initialSheetRight
        ) {
            sheetContainer.setPadding(
                initialSheetLeft,
                initialSheetTop,
                initialSheetRight,
                targetSheetBottom
            )
        }
        if (sheetCollapsed && sheetContainer.layoutParams is FrameLayout.LayoutParams) {
            val desiredH = dp(64) + safeBottom
            val lp = sheetContainer.layoutParams as FrameLayout.LayoutParams
            if (lp.height != desiredH) {
                lp.height = desiredH
                sheetContainer.layoutParams = lp
            }
        }
        if (::homeQuickChip.isInitialized && homeQuickChip.layoutParams is FrameLayout.LayoutParams) {
            val desiredBottom = dp(74) + safeBottom
            val qLp = homeQuickChip.layoutParams as FrameLayout.LayoutParams
            if (qLp.bottomMargin != desiredBottom) {
                qLp.bottomMargin = desiredBottom
                homeQuickChip.layoutParams = qLp
            }
        }
    }

    private fun installWindowInsetsOnce() {
        if (insetsListenerInstalled) return
        insetsListenerInstalled = true

        // Prevent Theme.Material.Light.NoActionBar's screen_simple.xml LinearLayout (fitsSystemWindows=true)
        // from intercepting or zeroing insets before our layout applies them.
        (findViewById<View>(android.R.id.content)?.parent as? View)?.setFitsSystemWindows(false)

        window.decorView.setOnApplyWindowInsetsListener { view, insets ->
            val resolvedTop = extractTopInsetPx(insets)
            val resolvedBottom = extractBottomInsetPx(insets)
            applyResolvedInsets(resolvedTop, resolvedBottom)
            view.onApplyWindowInsets(insets)
        }

        rootContainer.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                requestInsetsSync()
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        })

        requestInsetsSync()
        window.decorView.post { requestInsetsSync() }
    }

    private fun requestInsetsSync() {
        val currentRootInsets = window.decorView.rootWindowInsets
        if (currentRootInsets != null) {
            applyResolvedInsets(
                extractTopInsetPx(currentRootInsets),
                extractBottomInsetPx(currentRootInsets)
            )
        } else {
            applyResolvedInsets(resolveStatusBarHeightFallbackPx(), bottomInsetPx)
        }
        if (window.decorView.isAttachedToWindow) {
            window.decorView.requestApplyInsets()
        }
    }

    private fun buildOneUiHierarchyOnce() {
        val density = resources.displayMetrics.density

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(COLOR_BG_ROOT)
            clipChildren = false
            clipToPadding = false
        }

        skylineView = SkylineBPlusView(this)
        rootContainer.addView(
            skylineView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        mainColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
        }

        // Upper single-column One UI Hero section
        heroSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(16), 0, dp(16), dp(76))
        }
        initialHeroLeft = heroSection.paddingLeft
        initialHeroTop = heroSection.paddingTop
        initialHeroRight = heroSection.paddingRight
        initialHeroBottom = heroSection.paddingBottom

        val heroTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }

        statusBadgePill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(14), dp(6))
            background = pillDrawable(density, tintedFill(COLOR_ACCENT_BLUE, 0x24))
        }
        statusDotView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_ACCENT_BLUE)
            }
        }
        statusBadgePill.addView(statusDotView, LinearLayout.LayoutParams(dp(8), dp(8)).apply {
            marginEnd = dp(8)
        })
        statusBadgeText = TextView(this).apply {
            text = "자동 연결 준비"
            textSize = 13f
            setTextColor(COLOR_ACCENT_BLUE)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        statusBadgePill.addView(statusBadgeText)

        heroTopRow.addView(
            statusBadgePill,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        heroTopRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        settingsBtn = FrameLayout(this).apply {
            background = pillDrawable(density, 0x33121A2A, 0x2EFFFFFF)
            isClickable = true
            isFocusable = true
            contentDescription = "설정"
            gearIconDrawable = GearIconDrawable(COLOR_TEXT_PRIMARY)
            val gearView = ImageView(this@V1HomeActivity).apply {
                setImageDrawable(gearIconDrawable)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            addView(gearView, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                toggleGlassSettingsSheet()
            }
        }
        heroTopRow.addView(settingsBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        heroSection.addView(
            heroTopRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        heroTitleView = TextView(this).apply {
            text = "공공 Wi-Fi 준비 중"
            textSize = 28f
            setTextColor(COLOR_TEXT_PRIMARY)
            typeface = fontBold
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        heroSection.addView(
            heroTitleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        )

        telemetryHudPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            background = telemetryHudDrawable(density, isLight = false)
        }
        telemetryDotView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_ACCENT_BLUE)
            }
        }
        telemetryHudPill.addView(
            telemetryDotView,
            LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(8) }
        )
        heroSubView = TextView(this).apply {
            text = "대기 · 공공/개인 · 대기 0곳"
            textSize = 12.5f
            setTextColor(0xFFF4F7FA.toInt())
            typeface = fontMedium
            fontFeatureSettings = "tnum"
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        telemetryHudPill.addView(
            heroSubView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        heroSection.addView(
            telemetryHudPill,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(36)
            ).apply {
                topMargin = dp(8)
                gravity = Gravity.START
            }
        )

        dioramaView = DioramaWorldView(this).apply {
            setPadding(dp(4), 0, dp(4), 0)
            minimumHeight = dp(260)
        }
        heroSection.addView(
            dioramaView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = dp(4) }
        )

        powerDialView = CeramicPowerDialView(this).apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                dioramaView.triggerBounce(1.35f)
                onPrimaryActionTapped()
            }
        }
        heroSection.addView(
            powerDialView,
            LinearLayout.LayoutParams(dp(108), dp(108)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(2)
            }
        )

        dialSubLabelView = TextView(this).apply {
            text = ""
            textSize = 12.5f
            typeface = fontBold
            setTextColor(COLOR_WARN_AMBER)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        heroSection.addView(
            dialSubLabelView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(2)
            }
        )

        primaryActionBtn = TextView(this).apply {
            text = "웹 인증 페이지 열기"
            textSize = 14f
            setTextColor(COLOR_TEXT_PRIMARY)
            typeface = fontBold
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            background = pillDrawable(density, 0x44121A2A, 0x3DFFFFFF)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onPrimaryActionTapped()
            }
        }
        heroSection.addView(
            primaryActionBtn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12)
            }
        )

        secondaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        secondaryLeftBtn = TextView(this).apply {
            textSize = 13f
            setTextColor(COLOR_TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            background = roundedDrawable(density, COLOR_BG_CARD, radiusDp = 22f)
            isClickable = true
            isFocusable = true
        }
        secondaryRightBtn = TextView(this).apply {
            visibility = View.GONE
            textSize = 13f
            setTextColor(COLOR_TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            background = roundedDrawable(density, COLOR_BG_CARD, radiusDp = 22f)
            isClickable = true
            isFocusable = true
        }
        secondaryRow.addView(
            secondaryLeftBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        secondaryRow.addView(
            secondaryRightBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        )
        heroSection.addView(
            secondaryRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        )

        mainColumn.addView(
            heroSection,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        // Spacer kept as zero-height anchor (heroSection reserves bottom bar padding dynamically)
        sheetSpacer = View(this)
        mainColumn.addView(
            sheetSpacer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0
            )
        )

        // Lower translucent dark glass bottom sheet bar
        sheetContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = collapsedGlassSheetDrawable(density)
            setPadding(0, dp(4), 0, 0)
        }
        initialSheetLeft = sheetContainer.paddingLeft
        initialSheetTop = sheetContainer.paddingTop
        initialSheetRight = sheetContainer.paddingRight
        initialSheetBottom = sheetContainer.paddingBottom

        // Tap-to-toggle 64dp glass handle bar
        val sheetHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(18), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                toggleWifiSheet()
            }
        }
        val sheetHeaderTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sheetTitleView = TextView(this).apply {
            text = "공공 Wi-Fi 자동 연결 대기"
            textSize = 16f
            setTextColor(COLOR_TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        sheetMetaView = TextView(this).apply {
            text = "목록을 불러오고 있어요"
            textSize = 13f
            setTextColor(COLOR_TEXT_SECONDARY)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        sheetHeaderTextCol.addView(sheetTitleView)
        sheetHeaderTextCol.addView(
            sheetMetaView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        )
        sheetChevronView = TextView(this).apply {
            text = "▾"
            textSize = 18f
            setTextColor(COLOR_TEXT_SECONDARY)
            gravity = Gravity.CENTER
            minimumWidth = dp(32)
            minimumHeight = dp(32)
        }
        sheetHeader.addView(
            sheetHeaderTextCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        )
        sheetHeader.addView(sheetChevronView)
        sheetContainer.addView(sheetHeader)

        sheetScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            visibility = View.GONE
        }
        val sheetBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(24))
        }

        // Open Wi-Fi inclusion toggle card (#17171A, 22dp)
        val openRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = roundedDrawable(density, COLOR_BG_CARD, radiusDp = 22f)
        }
        val openTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        openTextCol.addView(TextView(this).apply {
            text = "비밀번호 없는 Wi-Fi 포함"
            textSize = 16f
            setTextColor(COLOR_TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
        })
        openTextCol.addView(
            TextView(this).apply {
                text = "끄면 비밀번호·보안 인증 Wi-Fi만 바로 연결해요"
                textSize = 13f
                setTextColor(COLOR_TEXT_SECONDARY)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        )
        openRow.addView(
            openTextCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12)
            }
        )
        sheetOpenSwitch = Switch(this).apply {
            styleOneUiSwitch(this)
            isChecked = !excludeOpenWifi
            setOnCheckedChangeListener { btn, includeOpen ->
                if (suppressSheetSwitchEvent) return@setOnCheckedChangeListener
                btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                excludeOpenWifi = !includeOpen
                persistOptOutState()
                updateSummaries()
                renderProfileCards()
                runBackgroundAutoArm(showToast = true, requestPermissionIfMissing = includeOpen)
            }
        }
        openRow.addView(sheetOpenSwitch)
        sheetBody.addView(
            openRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        )

        // Reset manual exclusions button (visible ONLY when manualExcludedCount > 0)
        sheetResetBtn = TextView(this).apply {
            text = "제외 설정 초기화"
            textSize = 14f
            setTextColor(COLOR_ACCENT_BLUE)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = roundedDrawable(
                density,
                tintedFill(COLOR_ACCENT_BLUE, 0x22),
                radiusDp = 22f
            )
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                resetAllExclusions()
            }
        }
        sheetBody.addView(
            sheetResetBtn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        )

        // Category filter chips
        val filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        filterScroll.addView(filterRow)
        sheetBody.addView(
            filterScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(12)
            }
        )

        // Verified ready profile list
        profileListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sheetBody.addView(
            profileListContainer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        sheetScroll.addView(sheetBody)
        sheetContainer.addView(
            sheetScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        rootContainer.addView(
            mainColumn,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Overlay scrim for 72% public Wi-Fi list bottom sheet
        wifiSheetScrim = View(this).apply {
            setBackgroundColor(0x99050912.toInt())
            visibility = View.GONE
            alpha = 0f
            isClickable = true
            setOnClickListener { collapseWifiSheet(animated = true) }
        }
        rootContainer.addView(
            wifiSheetScrim,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Public Wi-Fi list sheet separated as bottom overlay (64dp collapsed / 72% expanded)
        rootContainer.addView(
            sheetContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        // One-tap 'set as home Wi-Fi' translucent glass capsule just above the 64dp bottom bar
        homeQuickChip = TextView(this).apply {
            text = "이 Wi-Fi를 집으로 지정"
            textSize = 12.5f
            typeface = fontBold
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setSingleLine(true)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = pillDrawable(density, 0xCC162238.toInt(), 0x44FFFFFF)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                val ssid = lastSnapshot?.displaySsid?.trim()?.removeSurrounding("\"") ?: return@setOnClickListener
                if (ssid.isEmpty()) return@setOnClickListener
                val themePrefs = getSharedPreferences(GlassSettingsSheet.PREFS_NAME, Context.MODE_PRIVATE)
                val updated = (themePrefs.getStringSet(GlassSettingsSheet.KEY_HOME_SSIDS, emptySet()) ?: emptySet()).toMutableSet()
                updated.add(ssid)
                themePrefs.edit().putStringSet(GlassSettingsSheet.KEY_HOME_SSIDS, updated).apply()
                dioramaView.setCategory(DioramaWorldView.Category.HOME)
                dioramaView.triggerBounce(1.35f)
                visibility = View.GONE
                lastSnapshot?.let { snap -> applyLiveSnapshot(snap) }
                toast("'$ssid'을(를) 내 Wi-Fi(집)로 지정했어요.")
            }
        }
        rootContainer.addView(
            homeQuickChip,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(74) + bottomInsetPx
            }
        )

        // Compact 136dp live preview control bar (bottom overlay, hidden by default)
        previewBarContainer = buildPreviewBar(density)
        rootContainer.addView(
            previewBarContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        // Deep scrim (#C8050912) for unified S2 GlassSettingsSheet to completely block bleed-through
        glassSheetScrim = View(this).apply {
            setBackgroundColor(0xC8050912.toInt())
            visibility = View.GONE
            alpha = 0f
            isClickable = true
            setOnClickListener { hideGlassSettingsSheet() }
        }
        rootContainer.addView(
            glassSheetScrim,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        glassSettingsSheet = GlassSettingsSheet(
            context = this,
            onThemeChanged = { homeSsids ->
                val snap = lastSnapshot
                if (previewCategory == null) {
                    val category = DioramaWorldView.resolveCategory(snap?.displaySsid, homeSsids)
                    dioramaView.setCategory(category)
                    dioramaView.triggerBounce(1.25f)
                }
                if (snap != null) {
                    applyLiveSnapshot(snap)
                }
            },
            onOpenPreview = {
                hideGlassSettingsSheet()
                showPreviewBar()
            },
            onIncludeOpenChanged = { includeOpen ->
                excludeOpenWifi = !includeOpen
                syncSheetSwitchState()
                persistOptOutState()
                updateSummaries()
                renderProfileCards()
                runBackgroundAutoArm(showToast = true, requestPermissionIfMissing = includeOpen)
            },
            onResetExclusions = {
                resetAllExclusions()
                hideGlassSettingsSheet()
            },
            onRefreshProfiles = {
                loadProfiles(forceRemote = true)
                toast("최신 Wi-Fi 목록을 확인하고 있어요.")
                hideGlassSettingsSheet()
            },
            onCheckPermissions = {
                hideGlassSettingsSheet()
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
            },
            onOpenWifiList = {
                hideGlassSettingsSheet()
                expandWifiSheet(animated = true)
            },
            onCopyDiagnostics = {
                hideGlassSettingsSheet()
                copyQuickSelfDiagnosis()
            },
            onCloseRequested = {
                hideGlassSettingsSheet()
            }
        ).apply {
            visibility = View.GONE
            alpha = 0f
        }
        rootContainer.addView(
            glassSettingsSheet,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        syncNightModeAppearance(skylineView.isNightMode)
        applySheetCollapsedState()
        // Apply safe fallback immediately so frame 0 has 0px status bar overlap.
        applyResolvedInsets(resolveStatusBarHeightFallbackPx(), 0)
        renderDynamicFilterChips()
    }

    private fun buildPreviewBar(density: Float): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            isClickable = true
            isFocusable = true
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                val r = 24f * density
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(0xE0121A2A.toInt())
                setStroke(dp(1).coerceAtLeast(1), 0x38FFFFFF)
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(32)
        }
        val title = TextView(this).apply {
            text = "실시간 미리보기"
            textSize = 13.5f
            typeface = fontBold
            setTextColor(Color.WHITE)
        }
        val resetBtn = TextView(this).apply {
            text = "자동 복귀"
            textSize = 12f
            typeface = fontBold
            setTextColor(0xFF7EC8FF.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pillDrawable(density, 0x263E91FF, 0x553E91FF)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                hidePreviewBarAndRestore()
            }
        }
        topRow.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(resetBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bar.addView(topRow)

        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        previewTabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tabScroll.addView(previewTabRow)
        bar.addView(tabScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        previewChipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipScroll.addView(previewChipRow)
        bar.addView(chipScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        renderPreviewBarControls()
        return bar
    }

    private fun renderPreviewBarControls() {
        if (!::previewTabRow.isInitialized || !::previewChipRow.isInitialized) return
        val density = resources.displayMetrics.density

        previewTabRow.removeAllViews()
        val tabs = listOf("디오라마", "시간대", "계절", "상태")
        tabs.forEachIndexed { idx, label ->
            val selected = idx == activePreviewTab
            val tabView = TextView(this).apply {
                text = label
                textSize = 12f
                typeface = if (selected) fontBold else fontMedium
                setTextColor(if (selected) Color.WHITE else 0xFF9FB0C8.toInt())
                setPadding(dp(12), dp(5), dp(12), dp(5))
                background = pillDrawable(density, if (selected) 0x33FFFFFF else 0x10FFFFFF)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    activePreviewTab = idx
                    renderPreviewBarControls()
                }
            }
            previewTabRow.addView(tabView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) })
        }

        previewChipRow.removeAllViews()
        when (activePreviewTab) {
            0 -> { // 디오라마
                val items = listOf<Pair<String, DioramaWorldView.Category?>>(
                    "자동" to null,
                    "도심" to DioramaWorldView.Category.CITY,
                    "버스" to DioramaWorldView.Category.BUS,
                    "카페" to DioramaWorldView.Category.CAFE,
                    "철도" to DioramaWorldView.Category.RAIL,
                    "공항" to DioramaWorldView.Category.AIRPORT,
                    "집" to DioramaWorldView.Category.HOME
                )
                for ((label, cat) in items) {
                    addPreviewChip(density, label, previewCategory == cat) {
                        previewCategory = cat
                        applyPreviewOverrides()
                        renderPreviewBarControls()
                    }
                }
            }
            1 -> { // 시간대
                val items = listOf<Pair<String, Int?>>(
                    "자동" to null, "아침" to 0, "낮" to 1, "저녁" to 2, "밤" to 3
                )
                for ((label, idx) in items) {
                    addPreviewChip(density, label, previewTimeIdx == idx) {
                        previewTimeIdx = idx
                        applyPreviewOverrides()
                        renderPreviewBarControls()
                    }
                }
            }
            2 -> { // 계절
                val items = listOf<Pair<String, Int?>>(
                    "자동" to null, "봄" to 0, "여름" to 1, "가을" to 2, "겨울" to 3
                )
                for ((label, idx) in items) {
                    addPreviewChip(density, label, previewSeasonIdx == idx) {
                        previewSeasonIdx = idx
                        applyPreviewOverrides()
                        renderPreviewBarControls()
                    }
                }
            }
            else -> { // 상태
                val items = listOf<Pair<String, Int?>>(
                    "실제" to null, "OFF" to 0, "스캔 중" to 1, "ON" to 2, "포털 대기" to 3
                )
                for ((label, mode) in items) {
                    addPreviewChip(density, label, previewStateMode == mode) {
                        previewStateMode = mode
                        applyPreviewOverrides()
                        renderPreviewBarControls()
                    }
                }
            }
        }
    }

    private fun addPreviewChip(density: Float, label: String, selected: Boolean, onClick: () -> Unit) {
        val chip = TextView(this).apply {
            text = label
            textSize = 12.5f
            typeface = fontBold
            setTextColor(if (selected) Color.WHITE else 0xFFC8D5E8.toInt())
            gravity = Gravity.CENTER
            minimumHeight = dp(34)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = pillDrawable(
                density,
                if (selected) 0xFF3E91FF.toInt() else 0x22FFFFFF,
                if (selected) 0x80FFFFFF.toInt() else 0x26FFFFFF
            )
            isClickable = true
            isFocusable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onClick()
            }
        }
        previewChipRow.addView(chip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) })
    }

    private fun showPreviewBar() {
        if (isPreviewBarVisible) return
        collapseWifiSheet(animated = false)
        isPreviewBarVisible = true
        sheetContainer.visibility = View.GONE
        if (::homeQuickChip.isInitialized) homeQuickChip.visibility = View.GONE
        applyResolvedInsets(topInsetPx, bottomInsetPx)
        previewBarContainer.setPadding(dp(14), dp(10), dp(14), dp(12) + bottomInsetPx)
        previewBarContainer.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(136) + bottomInsetPx,
            Gravity.BOTTOM
        )
        previewBarContainer.animate().cancel()
        previewBarContainer.visibility = View.VISIBLE
        previewBarContainer.alpha = 0f
        previewBarContainer.translationY = dp(48).toFloat()
        previewBarContainer.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        renderPreviewBarControls()
    }

    private fun hidePreviewBarAndRestore() {
        previewCategory = null
        previewSeasonIdx = null
        previewTimeIdx = null
        previewStateMode = null

        skylineView.setPreviewOverride(null, null)
        syncNightModeAppearance(skylineView.isNightMode)
        lastSnapshot?.let { applyLiveSnapshot(it) }

        if (!isPreviewBarVisible) return
        isPreviewBarVisible = false
        applyResolvedInsets(topInsetPx, bottomInsetPx)
        previewBarContainer.animate().cancel()
        previewBarContainer.animate()
            .translationY(dp(48).toFloat())
            .alpha(0f)
            .setDuration(180L)
            .withEndAction {
                previewBarContainer.visibility = View.GONE
                previewBarContainer.translationY = 0f
                sheetContainer.visibility = View.VISIBLE
            }
            .start()
    }

    private fun applyPreviewOverrides() {
        skylineView.setPreviewOverride(previewSeasonIdx, previewTimeIdx)
        syncNightModeAppearance(skylineView.isNightMode)
        dioramaView.setTimeSlot(skylineView.currentTimeSlot)

        val snap = lastSnapshot
        val homeSsids = if (::glassSettingsSheet.isInitialized) glassSettingsSheet.getHomeSsids() else emptySet()
        val effectiveCat = previewCategory ?: DioramaWorldView.resolveCategory(snap?.displaySsid, homeSsids)
        dioramaView.setCategory(effectiveCat)

        val previewPortal = previewStateMode == 3
        val dState = when (previewStateMode) {
            0 -> DioramaWorldView.ConnectionState.OFF
            1, 3 -> DioramaWorldView.ConnectionState.CONNECTING
            2 -> DioramaWorldView.ConnectionState.ON
            else -> when {
                snap?.isConnected == true && !snap.isCaptivePortal -> DioramaWorldView.ConnectionState.ON
                (snap?.isConnected == true && snap.isCaptivePortal) ||
                    snap?.visualState == ConnectionVisualState.SCANNING -> DioramaWorldView.ConnectionState.CONNECTING
                else -> DioramaWorldView.ConnectionState.OFF
            }
        }
        dioramaView.setConnectionState(dState)
        dioramaView.setPortalWaiting(previewPortal || (previewStateMode == null && snap?.isConnected == true && snap.isCaptivePortal))

        val effectivePortal = previewPortal || (previewStateMode == null && snap?.isConnected == true && snap.isCaptivePortal)
        powerDialView.isPortalWaiting = effectivePortal
        powerDialView.state = when (previewStateMode) {
            0 -> CeramicPowerDialView.DialState.OFF
            1, 3 -> CeramicPowerDialView.DialState.CONNECTING
            2 -> CeramicPowerDialView.DialState.ON
            else -> when {
                snap?.isConnected == true && !snap.isCaptivePortal -> CeramicPowerDialView.DialState.ON
                (snap?.isConnected == true && snap.isCaptivePortal) ||
                    snap?.visualState == ConnectionVisualState.SCANNING -> CeramicPowerDialView.DialState.CONNECTING
                else -> CeramicPowerDialView.DialState.OFF
            }
        }
        if (::dialSubLabelView.isInitialized) {
            dialSubLabelView.visibility = if (effectivePortal) View.VISIBLE else View.GONE
            if (effectivePortal) dialSubLabelView.text = "인증하고 출발"
        }
        val previewBuckets = computeProfileBuckets()
        val previewReadyCount = if (profiles.isNotEmpty()) previewBuckets.activeReadyCount else (snap?.osSuggestionCount ?: 0)
        heroSubView.text = formatTelemetryHudLine(dState, effectivePortal, snap?.rssiDbm, snap?.securityType, previewReadyCount)
    }

    private fun toggleWifiSheet() {
        if (sheetCollapsed) expandWifiSheet(animated = true) else collapseWifiSheet(animated = true)
    }

    private fun expandWifiSheet(animated: Boolean) {
        if (!sheetCollapsed && wifiSheetScrim.visibility == View.VISIBLE) return
        if (isPreviewBarVisible) hidePreviewBarAndRestore()
        sheetCollapsed = false
        sheetContainer.visibility = View.VISIBLE
        applySheetCollapsedState()
        updateSummaries()

        val targetH = (resources.displayMetrics.heightPixels * 0.72f).toInt().coerceAtLeast(dp(360))
        sheetContainer.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            targetH,
            Gravity.BOTTOM
        )

        if (animated) {
            wifiSheetScrim.animate().cancel()
            wifiSheetScrim.visibility = View.VISIBLE
            wifiSheetScrim.alpha = 0f
            wifiSheetScrim.animate().alpha(1f).setDuration(240L).start()

            sheetContainer.animate().cancel()
            sheetContainer.translationY = targetH * 0.35f
            sheetContainer.animate()
                .translationY(0f)
                .setDuration(240L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            wifiSheetScrim.visibility = View.VISIBLE
            wifiSheetScrim.alpha = 1f
            sheetContainer.translationY = 0f
        }
    }

    private fun collapseWifiSheet(animated: Boolean) {
        if (sheetCollapsed && wifiSheetScrim.visibility == View.GONE) return
        sheetCollapsed = true
        updateSummaries()

        if (animated) {
            val slideDist = dp(180).toFloat()
            wifiSheetScrim.animate().cancel()
            wifiSheetScrim.animate()
                .alpha(0f)
                .setDuration(220L)
                .withEndAction { wifiSheetScrim.visibility = View.GONE }
                .start()

            sheetContainer.animate().cancel()
            sheetContainer.animate()
                .translationY(slideDist)
                .setDuration(220L)
                .withEndAction {
                    sheetContainer.translationY = 0f
                    applySheetCollapsedState()
                }
                .start()
        } else {
            wifiSheetScrim.animate().cancel()
            wifiSheetScrim.visibility = View.GONE
            wifiSheetScrim.alpha = 0f
            sheetContainer.animate().cancel()
            sheetContainer.translationY = 0f
            applySheetCollapsedState()
        }
    }

    private fun toggleGlassSettingsSheet() {
        if (isGlassSheetVisible) {
            hideGlassSettingsSheet()
        } else {
            showGlassSettingsSheet()
        }
    }

    private fun showGlassSettingsSheet() {
        if (!::glassSettingsSheet.isInitialized || isGlassSheetVisible) return
        // Auto-collapse public Wi-Fi list sheet before opening unified settings
        if (!sheetCollapsed) {
            collapseWifiSheet(animated = false)
        }
        isGlassSheetVisible = true
        glassSettingsSheet.setCurrentSsid(lastSnapshot?.displaySsid)
        glassSettingsSheet.setIncludeOpenWifi(!excludeOpenWifi)
        val managedCount = computeProfileBuckets().mainProfiles.size
        val versionInfo = if (dbVersion.isNotBlank()) "버전 $dbVersion ($dbSource) · 총 ${profiles.size}곳" else null
        glassSettingsSheet.setManagedCount(managedCount, versionInfo)
        glassSettingsSheet.setPadding(
            glassSettingsSheet.paddingLeft,
            glassSettingsSheet.paddingTop,
            glassSettingsSheet.paddingRight,
            dp(22) + bottomInsetPx
        )

        glassSheetScrim.animate().cancel()
        glassSheetScrim.visibility = View.VISIBLE
        glassSheetScrim.alpha = 0f
        glassSheetScrim.animate().alpha(1f).setDuration(220L).start()

        glassSettingsSheet.animate().cancel()
        glassSettingsSheet.visibility = View.VISIBLE
        glassSettingsSheet.alpha = 0f
        glassSettingsSheet.translationY = dp(64).toFloat()
        glassSettingsSheet.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun hideGlassSettingsSheet() {
        if (!::glassSettingsSheet.isInitialized || !isGlassSheetVisible) return
        isGlassSheetVisible = false

        glassSheetScrim.animate().cancel()
        glassSheetScrim.animate()
            .alpha(0f)
            .setDuration(200L)
            .withEndAction { glassSheetScrim.visibility = View.GONE }
            .start()

        glassSettingsSheet.animate().cancel()
        glassSettingsSheet.animate()
            .translationY(dp(64).toFloat())
            .alpha(0f)
            .setDuration(200L)
            .withEndAction {
                glassSettingsSheet.visibility = View.GONE
                glassSettingsSheet.translationY = 0f
            }
            .start()
    }

    private fun syncNightModeAppearance(isNight: Boolean) {
        val isLight = if (::skylineView.isInitialized) skylineView.isLightBackground else !isNight
        if (::dioramaView.isInitialized) {
            dioramaView.setNightMode(isNight)
            if (::skylineView.isInitialized) {
                dioramaView.setTimeSlot(skylineView.currentTimeSlot)
            }
        }
        if (::powerDialView.isInitialized) powerDialView.isNightMode = isNight
        if (::glassSettingsSheet.isInitialized) glassSettingsSheet.setNightMode(isNight)
        if (::gearIconDrawable.isInitialized) {
            gearIconDrawable.setColor(if (isLight) Color.rgb(16, 24, 40) else COLOR_TEXT_PRIMARY)
        }
        if (::heroTitleView.isInitialized) {
            heroTitleView.setTextColor(if (isLight) 0xFF101828.toInt() else Color.WHITE)
        }
        if (::heroSubView.isInitialized) {
            heroSubView.setTextColor(if (isLight) 0xFF334155.toInt() else Color.argb(218, 214, 226, 246))
        }
        if (::homeQuickChip.isInitialized) {
            val density = resources.displayMetrics.density
            if (isLight) {
                homeQuickChip.setTextColor(0xFF101828.toInt())
                homeQuickChip.background = pillDrawable(density, 0xCCFFFFFF.toInt(), 0x33101828)
            } else {
                homeQuickChip.setTextColor(Color.WHITE)
                homeQuickChip.background = pillDrawable(density, 0xCC162238.toInt(), 0x44FFFFFF)
            }
        }
    }

    private fun applySheetCollapsedState() {
        val density = resources.displayMetrics.density
        sheetScroll.visibility = if (sheetCollapsed) View.GONE else View.VISIBLE
        sheetMetaView.visibility = if (sheetCollapsed) View.GONE else View.VISIBLE
        sheetChevronView.text = if (sheetCollapsed) "▾" else "▴"
        sheetSpacer.visibility = View.VISIBLE
        sheetContainer.background = if (sheetCollapsed) {
            collapsedGlassSheetDrawable(density)
        } else {
            topRoundedDrawable(density, 0xF0101622.toInt(), topRadiusDp = 24f)
        }
        sheetContainer.layoutParams = if (sheetCollapsed) {
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(64) + bottomInsetPx,
                Gravity.BOTTOM
            )
        } else {
            val targetH = (resources.displayMetrics.heightPixels * 0.72f).toInt().coerceAtLeast(dp(360))
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                targetH,
                Gravity.BOTTOM
            )
        }
    }

    private fun styleOneUiSwitch(sw: Switch) {
        val trackW = dp(48)
        val trackH = dp(28)
        val thumbInner = dp(22)
        val thumbInset = dp(3)

        val trackOn = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = trackH / 2f
            setColor(COLOR_ACCENT_BLUE)
            setSize(trackW, trackH)
        }
        val trackOff = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = trackH / 2f
            setColor(COLOR_DIVIDER_CHIP)
            setSize(trackW, trackH)
        }
        val trackStateList = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), trackOn)
            addState(intArrayOf(), trackOff)
        }

        val thumbOnCircle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(COLOR_TEXT_PRIMARY)
            setSize(thumbInner, thumbInner)
        }
        val thumbOffCircle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(COLOR_TEXT_SECONDARY)
            setSize(thumbInner, thumbInner)
        }
        val thumbStateList = StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_checked),
                InsetDrawable(thumbOnCircle, thumbInset)
            )
            addState(
                intArrayOf(),
                InsetDrawable(thumbOffCircle, thumbInset)
            )
        }

        sw.trackDrawable = trackStateList
        sw.thumbDrawable = thumbStateList
        sw.thumbTintList = null
        sw.trackTintList = null
        sw.showText = false
        sw.minimumHeight = dp(48)
        sw.minWidth = dp(52)
        sw.isSaveEnabled = false
    }

    private fun roundedDrawable(
        density: Float,
        fillColor: Int,
        radiusDp: Float = 22f,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthDp: Float = 0f
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = radiusDp * density
        if (strokeWidthDp > 0f && strokeColor != Color.TRANSPARENT) {
            setStroke((strokeWidthDp * density).toInt().coerceAtLeast(1), strokeColor)
        }
    }

    private fun topRoundedDrawable(
        density: Float,
        fillColor: Int,
        topRadiusDp: Float = 26f
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        val r = topRadiusDp * density
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }

    private fun collapsedGlassSheetDrawable(density: Float): Drawable {
        val r = 24f * density
        val strokePx = (1f * density).toInt().coerceAtLeast(1)
        val fill = GradientDrawable().apply {
            setColor(0x66121A2A)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        val topBorder = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setStroke(strokePx, 0x2EFFFFFF)
        }
        return LayerDrawable(arrayOf(fill, topBorder)).apply {
            setLayerInset(1, -strokePx, 0, -strokePx, -strokePx)
        }
    }

    private fun pillDrawable(
        density: Float,
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = 999f * density
        if (strokeColor != Color.TRANSPARENT) {
            setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
        }
    }

    private fun tintedFill(accent: Int, alpha: Int): Int {
        return (accent and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
    }

    private fun syncSheetSwitchState() {
        suppressSheetSwitchEvent = true
        sheetOpenSwitch.isChecked = !excludeOpenWifi
        suppressSheetSwitchEvent = false
        if (::glassSettingsSheet.isInitialized) {
            glassSettingsSheet.setIncludeOpenWifi(!excludeOpenWifi)
        }
    }

    private fun needsDomainInput(p: Profile, domains: Map<String, String>): Boolean {
        val effectiveDomain = domains[p.id]?.takeIf { it.isNotBlank() } ?: p.domainSuffix
        return p.authType == "EAP_PEAP" && p.tier == 3 && effectiveDomain.isNullOrBlank()
    }

    private fun isUnverifiedDefaultOff(p: Profile): Boolean {
        return p.id == SEVEN_WIFI_PROFILE_ID && excludedIds.contains(p.id)
    }

    /**
     * Single source of truth for all counts and list buckets.
     * Invariant: activeReadyCount + manualExcludedCount + reviewProfiles.size == totalCount.
     */
    private fun computeProfileBuckets(
        domains: Map<String, String> = localDomainsMap()
    ): ProfileBuckets {
        val main = ArrayList<Profile>(profiles.size)
        val review = ArrayList<Profile>()
        var activeReady = 0
        var manualExcluded = 0

        for (p in profiles) {
            if (needsDomainInput(p, domains) || isUnverifiedDefaultOff(p)) {
                review.add(p)
            } else {
                main.add(p)
                val isExcluded = excludedIds.contains(p.id) || (excludeOpenWifi && p.authType == "OPEN")
                if (isExcluded) {
                    manualExcluded++
                } else {
                    activeReady++
                }
            }
        }

        return ProfileBuckets(
            totalCount = profiles.size,
            mainProfiles = main,
            reviewProfiles = review,
            activeReadyCount = activeReady,
            manualExcludedCount = manualExcluded
        )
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
        val keepSevenOff = excludedIds.contains(SEVEN_WIFI_PROFILE_ID)
        excludedIds.clear()
        if (keepSevenOff) {
            excludedIds.add(SEVEN_WIFI_PROFILE_ID)
        }
        excludeOpenWifi = false
        syncSheetSwitchState()
        persistOptOutState()
        updateSummaries()
        renderProfileCards()
        runBackgroundAutoArm(showToast = true, requestPermissionIfMissing = true)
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
                WifiAutoTileService.requestRefresh(this)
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
            WifiAutoTileService.requestRefresh(this)
            updateSummaries()
            if (showToast) {
                when {
                    res.errorMessage != null -> toast("자동 연결 등록 오류: ${res.errorMessage}")
                    res.osLedger.count > 0 -> toast("바로 연결 ${res.osLedger.count}곳이 준비됐어요.")
                    res.skippedEapDomainCount > 0 ->
                        toast("바로 연결 가능한 항목이 없어요. 보안 주소 입력이 필요해요.")
                    else -> toast("켜져 있는 Wi-Fi가 없어요. 목록을 확인해 주세요.")
                }
            }
        }
    }

    private fun onPrimaryActionTapped() {
        val snap = lastSnapshot ?: controller.currentSnapshot()

        if (snap.isConnected && snap.isCaptivePortal) {
            launchCaptivePortalOneTap()
            return
        }

        if (snap.isConnected) {
            performDisconnectFlow()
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
                WifiAutoTileService.requestRefresh(this)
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

    private fun launchCaptivePortalOneTap() {
        controller.resolveCaptivePortalLaunch { plan ->
            when (plan) {
                is WifiConnectionController.PortalLaunchPlan.OpenDirectUrl -> {
                    openUrlInBrowser(plan.url)
                }
                is WifiConnectionController.PortalLaunchPlan.OpenSystemWifiSignIn -> {
                    toast("상단의 '네트워크에 로그인'을 누르면 Wi-Fi 인증 창이 열려요.")
                    runCatching { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                        .onFailure { openInternetDisconnectPanel() }
                }
                is WifiConnectionController.PortalLaunchPlan.NotNeeded -> {
                    controller.refreshNow()
                }
            }
        }
    }

    private fun openUrlInBrowser(url: String) {
        val opened = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        }.getOrDefault(false)
        if (!opened) {
            toast("Wi-Fi 설정에서 '네트워크에 로그인'을 눌러 주세요.")
            runCatching { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
        }
    }

    private fun performDisconnectFlow() {
        controller.disconnectOneTap { result ->
            when (result) {
                is WifiConnectionController.DisconnectResult.Disconnected -> {
                    if (result.disarmedOs) {
                        autoArmEnabled = false
                        persistOptOutState()
                        WifiAutoTileService.requestRefresh(this)
                        updateSummaries()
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
    }

    private fun triggerConnect() {
        val activeIds = effectiveSelectedIds()
        if (activeIds.isEmpty()) {
            toast("켜져 있는 공공 Wi-Fi가 없어요. 아래 목록에서 켜 주세요.")
            return
        }
        controller.connectSelected(profiles, activeIds, localDomainsMap()) { result ->
            when (result) {
                is WifiConnectionController.ConnectResult.Synced -> {
                    toast("바로 연결 ${result.osLedgerCount}곳이 켜졌어요.")
                }
                is WifiConnectionController.ConnectResult.NoSelection -> {
                    toast("켜져 있는 공공 Wi-Fi가 없어요.")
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
            updateSummaries()
            renderProfileCards()
            controller.syncBackgroundAutoArm(profiles, effectiveSelectedIds(), localDomainsMap()) { res ->
                toast("'${matchedProfile.ssid}' 자동 연결을 제외했어요 (나머지 ${res.osLedger.count}곳 유지)")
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

    private fun rssiToSpeedFactor(rssiDbm: Int?): Float {
        if (rssiDbm == null) return 1.0f
        // Map -90 dBm (weak) -> 0.75f, -45 dBm (strong) -> 1.25f
        val norm = ((rssiDbm + 90f) / 45f).coerceIn(0f, 1f)
        return 0.75f + norm * 0.50f
    }

    private fun telemetryHudDrawable(density: Float, isLight: Boolean): LayerDrawable {
        val radius = 18f * density
        val strokePx = (1f * density).toInt().coerceAtLeast(1)
        val bgColor = if (isLight) 0xE0EAF2F5.toInt() else 0xCC1C2B3B.toInt()
        val borderColor = if (isLight) 0x4D0F172A else 0x28FFFFFF
        val highlightColor = if (isLight) 0x66FFFFFF else 0x33FFFFFF

        val outer = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(bgColor)
            setStroke(strokePx, borderColor)
        }
        val topHighlight = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(highlightColor, Color.TRANSPARENT)
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
        return LayerDrawable(arrayOf(outer, topHighlight)).apply {
            setLayerInset(1, strokePx, strokePx, strokePx, (26f * density).toInt())
        }
    }

    private fun formatTelemetryHudLine(
        state: DioramaWorldView.ConnectionState,
        isPortal: Boolean,
        rssiDbm: Int?,
        securityType: Int?,
        readyCount: Int
    ): String {
        val signalText = when {
            isPortal -> "인증"
            state == DioramaWorldView.ConnectionState.OFF -> "대기"
            rssiDbm == null -> if (state == DioramaWorldView.ConnectionState.CONNECTING) "탐색" else "양호"
            rssiDbm >= -55 -> "매우 강함"
            rssiDbm >= -67 -> "강함"
            rssiDbm >= -78 -> "보통"
            else -> "약함"
        }
        val securityText = if (state == DioramaWorldView.ConnectionState.OFF || securityType == null) {
            "공공/개인"
        } else {
            WifiConnectionController.securityLabel(securityType)
                .replace("비밀번호 없음", "OPEN")
                .replace("WPA2 보안", "WPA2")
                .replace("WPA3 보안", "WPA3")
                .replace("기업용 보안", "보안")
                .replace("암호화 연결", "보안")
                .ifBlank { "공공/개인" }
        }
        return "$signalText · $securityText · 대기 ${readyCount}곳"
    }

    private fun formatSceneStatusLine(
        category: DioramaWorldView.Category,
        state: DioramaWorldView.ConnectionState,
        isPortal: Boolean,
        rssiDbm: Int?
    ): String {
        val base = when {
            isPortal -> "웹 인증 대기 · 출발 준비"
            state == DioramaWorldView.ConnectionState.OFF -> when (category) {
                DioramaWorldView.Category.AIRPORT -> "탑승교 대기 중"
                DioramaWorldView.Category.BUS -> "정류장 정차 중"
                DioramaWorldView.Category.RAIL -> "승강장 정차 중"
                DioramaWorldView.Category.CAFE -> "카페 · 마감 대기"
                DioramaWorldView.Category.HOME -> "내 Wi-Fi · 외출 중"
                DioramaWorldView.Category.CITY -> "도심 · 자동 연결 대기"
            }
            state == DioramaWorldView.ConnectionState.CONNECTING -> when (category) {
                DioramaWorldView.Category.AIRPORT -> "활주로 진입 정렬 중"
                DioramaWorldView.Category.BUS -> "정류장 · 출발 준비 중"
                DioramaWorldView.Category.RAIL -> "승강장 · 출발 대기 중"
                else -> "주변 Wi-Fi 연결 중"
            }
            else -> when (category) {
                DioramaWorldView.Category.AIRPORT -> "인천공항 · 이륙 순항 중"
                DioramaWorldView.Category.BUS -> "정류장 · 주행 중"
                DioramaWorldView.Category.RAIL -> "승강장 · 고속 운행 중"
                DioramaWorldView.Category.CAFE -> "카페 · 따뜻한 연결 중"
                DioramaWorldView.Category.HOME -> "내 집 · 편안하게 연결됨"
                DioramaWorldView.Category.CITY -> "도심 · 안정적 연결 중"
            }
        }
        val sig = WifiConnectionController.signalLabel(rssiDbm)
        return if (sig.isNotBlank() && state != DioramaWorldView.ConnectionState.OFF && !isPortal) {
            "$base · $sig"
        } else {
            base
        }
    }

    private fun applyLiveSnapshot(snap: WifiConnectionController.LiveWifiSnapshot) {
        lastSnapshot = snap
        val density = resources.displayMetrics.density
        val pausedVisual = !autoArmEnabled && !snap.isConnected
        val isPortal = snap.isConnected && snap.isCaptivePortal
        val buckets = computeProfileBuckets()

        val homeSsids = if (::glassSettingsSheet.isInitialized) glassSettingsSheet.getHomeSsids() else emptySet()
        val effectiveCat = previewCategory ?: DioramaWorldView.resolveCategory(snap.displaySsid, homeSsids)
        val effectiveDState = when {
            isPortal -> DioramaWorldView.ConnectionState.CONNECTING
            snap.isConnected -> DioramaWorldView.ConnectionState.ON
            snap.visualState == ConnectionVisualState.SCANNING -> DioramaWorldView.ConnectionState.CONNECTING
            else -> DioramaWorldView.ConnectionState.OFF
        }

        if (::glassSettingsSheet.isInitialized) {
            glassSettingsSheet.setCurrentSsid(snap.displaySsid)
        }
        if (::dioramaView.isInitialized) {
            dioramaView.setCategory(effectiveCat)
            dioramaView.setConnectionState(effectiveDState)
            dioramaView.setPortalWaiting(isPortal)
            dioramaView.setSpeedFactor(rssiToSpeedFactor(snap.rssiDbm))
        }
        if (::powerDialView.isInitialized) {
            powerDialView.isPortalWaiting = isPortal
            powerDialView.state = when {
                isPortal || snap.visualState == ConnectionVisualState.SCANNING -> CeramicPowerDialView.DialState.CONNECTING
                snap.isConnected -> CeramicPowerDialView.DialState.ON
                else -> CeramicPowerDialView.DialState.OFF
            }
        }
        if (::dialSubLabelView.isInitialized) {
            dialSubLabelView.visibility = if (isPortal) View.VISIBLE else View.GONE
            if (isPortal) dialSubLabelView.text = "인증하고 출발"
        }
        if (::skylineView.isInitialized) {
            syncNightModeAppearance(skylineView.isNightMode)
        }

        val isLight = if (::skylineView.isInitialized) skylineView.isLightBackground else false
        val badgeAccent = when {
            isPortal -> if (isLight) 0xFFB45309.toInt() else COLOR_WARN_AMBER
            snap.visualState == ConnectionVisualState.SECURE_CONNECTED -> if (isLight) 0xFF0B6E4F.toInt() else COLOR_STATUS_GREEN
            snap.visualState == ConnectionVisualState.OPEN_WARNING -> if (isLight) 0xFFB45309.toInt() else COLOR_WARN_AMBER
            !snap.wifiEnabled || pausedVisual -> if (isLight) 0xFF334155.toInt() else COLOR_TEXT_SECONDARY
            else -> if (isLight) 0xFF1D4ED8.toInt() else COLOR_ACCENT_BLUE
        }
        val dotColor = badgeAccent
        val readyCount = if (profiles.isNotEmpty()) buckets.activeReadyCount else snap.osSuggestionCount

        (statusDotView.background as? GradientDrawable)?.setColor(dotColor)
        statusBadgePill.background = if (isLight) {
            pillDrawable(density, 0xE6FFFFFF.toInt(), 0x260F172A)
        } else {
            pillDrawable(density, tintedFill(badgeAccent, 0x24))
        }
        statusBadgeText.setTextColor(badgeAccent)

        if (::telemetryDotView.isInitialized) {
            (telemetryDotView.background as? GradientDrawable)?.setColor(dotColor)
        }
        if (::telemetryHudPill.isInitialized) {
            telemetryHudPill.background = telemetryHudDrawable(density, isLight)
        }
        heroSubView.setTextColor(if (isLight) 0xFF17212B.toInt() else 0xFFF4F7FA.toInt())

        if (isPortal) {
            val ssidLabel = snap.displaySsid ?: "공공 Wi-Fi"
            statusBadgeText.text = "웹 로그인 필요"
            heroTitleView.text = ssidLabel
            heroSubView.text = formatTelemetryHudLine(effectiveDState, true, snap.rssiDbm, snap.securityType, readyCount)
            primaryActionBtn.visibility = View.VISIBLE
            primaryActionBtn.text = "웹 인증 페이지 열기"
            stylePrimaryButton(density, mode = PRIMARY_PORTAL)
        } else {
            primaryActionBtn.visibility = View.GONE
            when (snap.visualState) {
                ConnectionVisualState.IDLE -> {
                    statusBadgeText.text = when {
                        !snap.wifiEnabled -> "Wi-Fi 꺼짐"
                        !autoArmEnabled -> "자동 연결 일시 중지"
                        snap.osSuggestionCount > 0 || readyCount > 0 -> "바로 연결 대기 중"
                        else -> "자동 연결 준비"
                    }
                    heroTitleView.text = when {
                        !snap.wifiEnabled -> "Wi-Fi가 꺼져 있어요"
                        !autoArmEnabled -> "자동 연결 일시 중지"
                        readyCount > 0 -> "공공 Wi-Fi ${readyCount}곳 대기"
                        else -> "자동 연결을 켜 보세요"
                    }
                    heroSubView.text = formatTelemetryHudLine(effectiveDState, false, snap.rssiDbm, snap.securityType, readyCount)
                }
                ConnectionVisualState.SCANNING -> {
                    statusBadgeText.text = "주변 Wi-Fi 찾는 중"
                    heroTitleView.text = "자동 연결 준비 중"
                    heroSubView.text = formatTelemetryHudLine(effectiveDState, false, snap.rssiDbm, snap.securityType, readyCount)
                }
                ConnectionVisualState.SECURE_CONNECTED -> {
                    val ssidLabel = snap.displaySsid ?: "보안 Wi-Fi"
                    statusBadgeText.text = "연결됨"
                    heroTitleView.text = ssidLabel
                    heroSubView.text = formatTelemetryHudLine(effectiveDState, false, snap.rssiDbm, snap.securityType, readyCount)
                }
                ConnectionVisualState.OPEN_WARNING -> {
                    val ssidLabel = snap.displaySsid ?: "비밀번호 없는 Wi-Fi"
                    statusBadgeText.text = "비밀번호 없음 · 주의"
                    heroTitleView.text = ssidLabel
                    heroSubView.text = formatTelemetryHudLine(effectiveDState, false, snap.rssiDbm, snap.securityType, readyCount)
                }
            }
        }

        // Home one-tap quick chip: show ONLY on real personal Wi-Fi, not yet marked home, preview bar hidden
        if (::homeQuickChip.isInitialized) {
            val cleanSsid = snap.displaySsid?.trim()?.removeSurrounding("\"")
            val isPersonal = snap.isConnected && !snap.isManagedSuggestionActive && !snap.ssidMasked &&
                !cleanSsid.isNullOrEmpty() && findConnectedManagedProfile(snap) == null
            val alreadyHome = cleanSsid != null && homeSsids.contains(cleanSsid)
            homeQuickChip.visibility = if (isPersonal && !alreadyHome && !isPreviewBarVisible) {
                View.VISIBLE
            } else {
                View.GONE
            }
        }

        val connectedManaged = if (snap.isConnected && snap.isManagedSuggestionActive) {
            findConnectedManagedProfile(snap)
        } else null
        val connectedIsTemp = snap.isConnected && snap.isManagedSuggestionActive &&
            snap.displaySsid != null &&
            controller.activeTempTestSsid()?.equals(snap.displaySsid, ignoreCase = true) == true
        val canExcludeCurrent = connectedManaged != null || connectedIsTemp

        when {
            isPortal -> {
                secondaryRow.visibility = View.VISIBLE
                secondaryLeftBtn.visibility = View.VISIBLE
                secondaryLeftBtn.text = "연결 끊기"
                secondaryLeftBtn.setTextColor(COLOR_TEXT_PRIMARY)
                secondaryLeftBtn.background = roundedDrawable(density, COLOR_BG_CARD, 22f)
                secondaryLeftBtn.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    performDisconnectFlow()
                }

                secondaryRightBtn.visibility = View.VISIBLE
                if (canExcludeCurrent) {
                    secondaryRightBtn.text = "자동 연결 제외"
                    secondaryRightBtn.setTextColor(COLOR_WARN_AMBER)
                    secondaryRightBtn.background = roundedDrawable(
                        density, tintedFill(COLOR_WARN_AMBER, 0x24), 22f
                    )
                    secondaryRightBtn.setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        excludeCurrentManagedWifi(snap)
                    }
                } else {
                    secondaryRightBtn.text = "브라우저 직접 열기"
                    secondaryRightBtn.setTextColor(COLOR_ACCENT_BLUE)
                    secondaryRightBtn.background = roundedDrawable(
                        density, tintedFill(COLOR_ACCENT_BLUE, 0x22), 22f
                    )
                    secondaryRightBtn.setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        openUrlInBrowser(WifiConnectionController.PORTAL_TRIGGER_URL)
                    }
                }
            }
            Build.VERSION.SDK_INT >= 33 && !controller.hasNearbyPermission() -> {
                showSingleSecondary(
                    label = "근처 Wi-Fi 권한 허용하기",
                    textColor = COLOR_ACCENT_BLUE,
                    fillColor = tintedFill(COLOR_ACCENT_BLUE, 0x22)
                ) {
                    pendingAutoArmAfterPermission = true
                    requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), REQ_NEARBY_WIFI)
                }
            }
            canExcludeCurrent -> {
                showSingleSecondary(
                    label = "이 Wi-Fi 자동 연결 제외 (${snap.displaySsid})",
                    textColor = COLOR_WARN_AMBER,
                    fillColor = tintedFill(COLOR_WARN_AMBER, 0x24)
                ) {
                    excludeCurrentManagedWifi(snap)
                }
            }
            snap.ssidMasked && !controller.hasLocationPermission() -> {
                showSingleSecondary(
                    label = "위치 권한 허용해 Wi-Fi 이름 표시",
                    textColor = COLOR_TEXT_SECONDARY,
                    fillColor = COLOR_BG_CARD
                ) {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQ_LOCATION)
                }
            }
            else -> {
                secondaryRow.visibility = View.GONE
                secondaryLeftBtn.setOnClickListener(null)
                secondaryRightBtn.setOnClickListener(null)
            }
        }

        updateSummaries()
    }

    private fun showSingleSecondary(label: String, textColor: Int, fillColor: Int, onClick: () -> Unit) {
        val density = resources.displayMetrics.density
        secondaryRow.visibility = View.VISIBLE
        secondaryRightBtn.visibility = View.GONE
        secondaryRightBtn.setOnClickListener(null)

        secondaryLeftBtn.visibility = View.VISIBLE
        secondaryLeftBtn.text = label
        secondaryLeftBtn.setTextColor(textColor)
        secondaryLeftBtn.background = roundedDrawable(density, fillColor, 22f)
        secondaryLeftBtn.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            onClick()
        }
    }

    private fun stylePrimaryButton(density: Float, mode: Int) {
        when (mode) {
            PRIMARY_PORTAL -> {
                primaryActionBtn.setTextColor(Color.WHITE)
                primaryActionBtn.background = pillDrawable(density, 0x55FF9F0A, 0xAAFFCF7A.toInt())
            }
            PRIMARY_BLUE -> {
                primaryActionBtn.setTextColor(COLOR_TEXT_PRIMARY)
                primaryActionBtn.background = pillDrawable(density, 0x553E91FF, 0x80FFFFFF.toInt())
            }
            else -> {
                primaryActionBtn.setTextColor(COLOR_TEXT_PRIMARY)
                primaryActionBtn.background = pillDrawable(density, 0x44121A2A, 0x3DFFFFFF)
            }
        }
    }

    private fun updateSummaries(buckets: ProfileBuckets = computeProfileBuckets()) {
        if (profiles.isEmpty()) {
            sheetTitleView.text = "공공 Wi-Fi 자동 연결 대기"
            sheetMetaView.text = "목록을 불러오고 있어요"
            sheetResetBtn.visibility = View.GONE
            return
        }

        val readyTotal = buckets.mainProfiles.size
        sheetTitleView.text = when {
            !autoArmEnabled && sheetCollapsed -> "자동 연결 일시 정지됨 · 눌러서 다시 켜기"
            !autoArmEnabled -> "자동 연결 일시 정지됨 (${buckets.activeReadyCount}/$readyTotal)"
            sheetCollapsed -> "공공 Wi-Fi ${buckets.activeReadyCount}곳 자동 연결 대기"
            else -> "공공 Wi-Fi (${buckets.activeReadyCount}/$readyTotal)"
        }
        sheetMetaView.text = when {
            !autoArmEnabled && buckets.manualExcludedCount == 0 ->
                "일시 정지 · 대기 ${buckets.activeReadyCount}곳"
            !autoArmEnabled ->
                "일시 정지 · 대기 ${buckets.activeReadyCount}곳 · 제외 ${buckets.manualExcludedCount}곳"
            buckets.manualExcludedCount == 0 ->
                "바로 연결 ${buckets.activeReadyCount}곳"
            else ->
                "바로 연결 ${buckets.activeReadyCount}곳 · 제외 ${buckets.manualExcludedCount}곳"
        }

        sheetResetBtn.visibility = if (buckets.manualExcludedCount > 0) View.VISIBLE else View.GONE
    }

    private fun buildDynamicFilterPairs(): List<Pair<String, String>> {
        val out = mutableListOf(
            FILTER_ALL to "전체",
            FILTER_SECURE to "보안",
            FILTER_OPEN to "개방"
        )
        val seenCats = LinkedHashSet<String>()
        for (p in computeProfileBuckets().mainProfiles) {
            val cat = p.category.trim().lowercase()
            if (cat.isNotEmpty()) seenCats.add(cat)
        }
        for (cat in seenCats) {
            val label = categoryGroupLabel(cat)
            val key = "cat:$label"
            if (out.none { it.first == key }) {
                out.add(key to label)
            }
        }
        return out
    }

    private fun categoryGroupLabel(rawCategory: String): String = when (rawCategory.trim().lowercase()) {
        "transit" -> "교통"
        "public", "municipal" -> "공공"
        "brand", "cafe" -> "매장"
        "airport" -> "공항"
        "medical", "campus" -> "병원 · 학교"
        else -> rawCategory.trim().lowercase()
    }

    private fun matchesActiveFilter(p: Profile): Boolean {
        return when {
            activeFilterKey == FILTER_ALL -> true
            activeFilterKey == FILTER_SECURE -> p.authType != "OPEN"
            activeFilterKey == FILTER_OPEN -> p.authType == "OPEN"
            activeFilterKey.startsWith("cat:") -> {
                val targetLabel = activeFilterKey.removePrefix("cat:")
                categoryGroupLabel(p.category) == targetLabel
            }
            else -> true
        }
    }

    private fun sortProfilesForDisplay(list: List<Profile>, domains: Map<String, String>): List<Profile> {
        return list.sortedWith(
            compareByDescending<Profile> { p ->
                val norm = SkinMatchResolver.normalizeSsid(p.ssid)
                if (norm != null && nearbySignals.containsKey(norm)) 1 else 0
            }.thenBy { p ->
                val isOff = excludedIds.contains(p.id) ||
                    (excludeOpenWifi && p.authType == "OPEN") ||
                    needsDomainInput(p, domains)
                if (isOff) 1 else 0
            }.thenBy { it.tier }
        )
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
                setTextColor(if (active) COLOR_TEXT_PRIMARY else COLOR_TEXT_SECONDARY)
                minimumHeight = dp(48)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = pillDrawable(
                    density = density,
                    fillColor = if (active) COLOR_ACCENT_BLUE else COLOR_DIVIDER_CHIP
                )
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    activeFilterKey = key
                    renderDynamicFilterChips()
                    renderProfileCards()
                }
            }
            filterRow.addView(
                chip,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
            )
        }
    }

    private fun renderProfileCards() {
        val density = resources.displayMetrics.density
        val domains = localDomainsMap()
        val buckets = computeProfileBuckets(domains)
        updateSummaries(buckets)

        profileListContainer.removeAllViews()

        val filteredMain = sortProfilesForDisplay(
            buckets.mainProfiles.filter { matchesActiveFilter(it) },
            domains
        )

        if (filteredMain.isEmpty()) {
            val empty = TextView(this).apply {
                text = "표시할 Wi-Fi가 없어요."
                textSize = 14f
                setTextColor(COLOR_TEXT_CAPTION)
                setPadding(0, dp(28), 0, dp(28))
                gravity = Gravity.CENTER
            }
            profileListContainer.addView(empty)
            requestInsetsSync()
            return
        }

        for (p in filteredMain) {
            profileListContainer.addView(
                buildProfileCard(p, domains, density),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            )
        }

        requestInsetsSync()
    }

    private fun buildProfileCard(
        p: Profile,
        domains: Map<String, String>,
        density: Float
    ): LinearLayout {
        val blockedByOpenToggle = excludeOpenWifi && p.authType == "OPEN"
        val normSsid = SkinMatchResolver.normalizeSsid(p.ssid)
        val rssi = normSsid?.let { nearbySignals[it] }
        val localDomain = domains[p.id] ?: p.domainSuffix
        val needsDomain = needsDomainInput(p, domains)
        val unverifiedOff = isUnverifiedDefaultOff(p)
        val isEnabledNow = !excludedIds.contains(p.id) && !blockedByOpenToggle && !needsDomain

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = roundedDrawable(density, COLOR_BG_CARD, radiusDp = 22f)
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val ssidView = TextView(this).apply {
            text = p.ssid
            textSize = 16f
            setTextColor(if (isEnabledNow) COLOR_TEXT_PRIMARY else COLOR_TEXT_SECONDARY)
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        val subText = if (p.provider.isBlank() ||
            p.displayName.contains(p.provider) ||
            p.provider.contains(p.displayName)
        ) {
            p.displayName
        } else {
            "${p.displayName} · ${p.provider}"
        }
        val subView = TextView(this).apply {
            text = subText
            textSize = 13f
            setTextColor(COLOR_TEXT_SECONDARY)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(ssidView)
        titleCol.addView(
            subView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        )
        topRow.addView(
            titleCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12)
            }
        )

        val sw = Switch(this).apply {
            styleOneUiSwitch(this)
            isChecked = isEnabledNow
            setOnCheckedChangeListener { btn, checked ->
                btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                if (checked && blockedByOpenToggle) {
                    toast("위 '비밀번호 없는 Wi-Fi 포함'을 먼저 켜 주세요.")
                    btn.isChecked = false
                    return@setOnCheckedChangeListener
                }
                if (checked && needsDomain) {
                    btn.isChecked = false
                    toast("보안 주소를 먼저 입력해 주세요.")
                    showDomainInputDialog(p) {
                        updateSummaries()
                        renderProfileCards()
                        lastSnapshot?.let { applyLiveSnapshot(it) }
                    }
                    return@setOnCheckedChangeListener
                }
                if (checked) excludedIds.remove(p.id) else excludedIds.add(p.id)
                persistOptOutState()
                updateSummaries()
                renderProfileCards()
                lastSnapshot?.let { applyLiveSnapshot(it) }
                scheduleBackgroundAutoArm(showToast = false, requestPermissionIfMissing = checked)
            }
        }
        topRow.addView(sw)
        card.addView(topRow)

        // Single calm status badge + optional nearby badge (switch expresses ON/OFF state)
        val badgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val (badgeText, badgeColor) = when {
            needsDomain -> "보안 주소 필요" to COLOR_WARN_AMBER
            unverifiedOff -> "수동 확인" to COLOR_WARN_AMBER
            blockedByOpenToggle || excludedIds.contains(p.id) -> "자동 연결 제외" to COLOR_TEXT_CAPTION
            p.authType == "OPEN" -> "바로 연결 · 비밀번호 없음" to COLOR_TEXT_SECONDARY
            p.authType == "WPA2_PSK" -> "바로 연결 · 비밀번호 보안" to COLOR_STATUS_GREEN
            else -> "바로 연결 · 보안 연결" to COLOR_STATUS_GREEN
        }
        badgeRow.addView(makeCalmBadge(badgeText, badgeColor))

        if (rssi != null) {
            badgeRow.addView(
                makeCalmBadge("근처 있음", COLOR_ACCENT_BLUE),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6) }
            )
        }
        card.addView(
            badgeRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        )

        return card
    }

    private fun makeCalmBadge(label: String, color: Int): TextView {
        val density = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(color)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = pillDrawable(density, tintedFill(color, 0x22))
        }
    }

    private fun openSettingsSheet() {
        val density = resources.displayMetrics.density
        val maxDialogH = (resources.displayMetrics.heightPixels * 0.84f).toInt().coerceAtLeast(dp(420))

        val outerWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(density, COLOR_BG_SHEET, radiusDp = 24f)
        }

        var dialogRef: AlertDialog? = null

        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }
        val titleView = TextView(this).apply {
            text = "설정"
            textSize = 20f
            setTextColor(COLOR_TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
        }
        val closeBtn = TextView(this).apply {
            text = "닫기"
            textSize = 13f
            setTextColor(COLOR_TEXT_SECONDARY)
            setTypeface(null, Typeface.BOLD)
            minimumHeight = dp(48)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = pillDrawable(density, COLOR_DIVIDER_CHIP)
            isClickable = true
            isFocusable = true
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
            setPadding(dp(16), dp(6), dp(16), bottomInsetPx + dp(28))
        }

        body.addView(makeSectionLabel("자동 연결"))
        val basicGroup = makeGroupedCard(density)

        val openRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val openCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        openCol.addView(TextView(this).apply {
            text = "비밀번호 없는 Wi-Fi 포함"
            textSize = 16f
            setTextColor(COLOR_TEXT_PRIMARY)
            setTypeface(null, Typeface.BOLD)
        })
        openCol.addView(
            TextView(this).apply {
                text = "끄면 암호화된 보안 Wi-Fi만 바로 연결해요"
                textSize = 13f
                setTextColor(COLOR_TEXT_SECONDARY)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        )
        openRow.addView(
            openCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        )
        val settingsOpenSwitch = Switch(this).apply {
            styleOneUiSwitch(this)
            isChecked = !excludeOpenWifi
            setOnCheckedChangeListener { btn, includeOpen ->
                btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                excludeOpenWifi = !includeOpen
                syncSheetSwitchState()
                persistOptOutState()
                updateSummaries()
                renderProfileCards()
                runBackgroundAutoArm(showToast = true, requestPermissionIfMissing = includeOpen)
            }
        }
        openRow.addView(settingsOpenSwitch)
        basicGroup.addView(openRow)

        basicGroup.addView(makeDivider())
        basicGroup.addView(makeListRow("제외 설정 초기화", "자동 연결에서 제외한 Wi-Fi를 다시 켭니다") {
            resetAllExclusions()
            dialogRef?.dismiss()
        })
        body.addView(
            basicGroup,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        )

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
        body.addView(
            utilGroup,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        )

        // Moved from home sheet: read-only 3-line Galaxy portal guide card (#17171A)
        body.addView(makeSectionLabel("연결 안내"))
        val galaxyGuideCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = roundedDrawable(density, COLOR_BG_CARD, radiusDp = 22f)
            addView(TextView(this@V1HomeActivity).apply {
                text = "공공 Wi-Fi 로그인 화면이 안 뜰 때 (Galaxy 설정)"
                textSize = 14f
                setTextColor(COLOR_TEXT_PRIMARY)
                setTypeface(null, Typeface.BOLD)
            })
            addView(
                TextView(this@V1HomeActivity).apply {
                    text = "1. 지능형 Wi-Fi > '모바일 데이터로 전환' 끄기\n2. 지능형 Wi-Fi > '더 나은 Wi-Fi로 전환' 끄기\n3. 기타 연결 설정 > '개인 DNS' 자동 유지"
                    textSize = 13f
                    setTextColor(COLOR_TEXT_SECONDARY)
                    setLineSpacing(0f, 1.3f)
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            )
        }
        body.addView(
            galaxyGuideCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        )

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
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            isFocusable = true
        }
        val devTitle = TextView(this).apply {
            text = "진단 및 테스트 도구"
            textSize = 15f
            setTextColor(COLOR_TEXT_SECONDARY)
            setTypeface(null, Typeface.BOLD)
        }
        val devArrow = TextView(this).apply {
            text = "열기 ▸"
            textSize = 13f
            setTextColor(COLOR_TEXT_CAPTION)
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
        devBody.addView(makeListRow("앱 상태 점검", "권한 · 웹 로그인 · 대기 목록을 바로 확인해요") {
            dialogRef?.dismiss()
            runAndShowCodeSelfDiagnosis()
        })
        devBody.addView(makeDivider())
        devBody.addView(makeListRow("1분 연결 테스트", "집 공유기나 핫스팟으로 자동 연결을 시험해요") {
            dialogRef?.dismiss()
            openTempHotspotTestDialog()
        })
        devBody.addView(makeDivider())
        devBody.addView(makeListRow("고급 검증 화면 열기", "상세 연결 상태 및 로그 확인") {
            dialogRef?.dismiss()
            startActivity(Intent(this, MainActivity::class.java))
        })
        devGroup.addView(devBody)

        body.addView(
            devGroup,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        scroll.addView(body)
        outerWrap.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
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
            textSize = 13f
            setTextColor(COLOR_TEXT_CAPTION)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(6), 0, dp(6), dp(8))
        }
    }

    private fun makeGroupedCard(density: Float): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(density, COLOR_BG_CARD, radiusDp = 22f)
        }
    }

    private fun makeDivider(): View {
        return View(this).apply {
            setBackgroundColor(COLOR_DIVIDER_CHIP)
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
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            isFocusable = true
            addView(TextView(this@V1HomeActivity).apply {
                text = title
                textSize = 16f
                setTextColor(COLOR_TEXT_PRIMARY)
                setTypeface(null, Typeface.BOLD)
            })
            addView(
                TextView(this@V1HomeActivity).apply {
                    text = subtitle
                    textSize = 13f
                    setTextColor(COLOR_TEXT_SECONDARY)
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            )
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onClick()
            }
        }
    }

    private fun copyQuickSelfDiagnosis() {
        toast("상태 점검 결과를 복사하고 있어요...")
        controller.runQuickSelfDiagnosis(
            profiles = profiles,
            selectedIds = effectiveSelectedIds(),
            localDomains = localDomainsMap(),
            masterEnabled = autoArmEnabled,
            excludeOpenWifi = excludeOpenWifi,
            excludedCount = computeProfileBuckets().manualExcludedCount
        ) { report ->
            val buckets = computeProfileBuckets()
            val excludedText = if (excludedIds.isEmpty()) "none" else excludedIds.sorted().joinToString(",")
            val portalDetected = lastSnapshot?.isCaptivePortal == true
            val uiSection = buildString {
                appendLine("ui_home_visible=${buckets.mainProfiles.size} ui_hidden_unverified=${buckets.reviewProfiles.size}")
                appendLine("ui_sheet_collapsed=$sheetCollapsed ui_top_inset_px=$topInsetPx ui_galaxy_guide_loc=settings")
                append("ui_auto_arm_enabled=$autoArmEnabled ui_excluded_ids=$excludedText ui_portal_detected=$portalDetected")
            }
            val fullText = report.formattedText.trimEnd() + "\n" + uiSection
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("KRWiFi Status", fullText))
            toast("점검 결과를 복사했어요.")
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
            excludedCount = computeProfileBuckets().manualExcludedCount
        ) { report ->
            val buckets = computeProfileBuckets()
            val excludedText = if (excludedIds.isEmpty()) "none" else excludedIds.sorted().joinToString(",")
            val portalDetected = lastSnapshot?.isCaptivePortal == true
            val uiSection = buildString {
                appendLine("ui_home_visible=${buckets.mainProfiles.size} ui_hidden_unverified=${buckets.reviewProfiles.size}")
                appendLine("ui_sheet_collapsed=$sheetCollapsed ui_top_inset_px=$topInsetPx ui_galaxy_guide_loc=settings")
                append("ui_auto_arm_enabled=$autoArmEnabled ui_excluded_ids=$excludedText ui_portal_detected=$portalDetected")
            }
            val fullText = report.formattedText.trimEnd() + "\n" + uiSection
            val tv = TextView(this).apply {
                text = fullText
                textSize = 13f
                setTextColor(COLOR_TEXT_PRIMARY)
                setPadding(dp(18), dp(14), dp(18), dp(18))
                setBackgroundColor(COLOR_BG_SHEET)
                setLineSpacing(0f, 1.35f)
                setTextIsSelectable(true)
            }
            val scroll = ScrollView(this).apply { addView(tv) }
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("앱 상태 점검")
                .setView(scroll)
                .setPositiveButton("결과 복사") { _, _ ->
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("KRWiFi Status", fullText))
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
            textSize = 13f
            setTextColor(COLOR_TEXT_SECONDARY)
            setLineSpacing(0f, 1.35f)
        }
        val ssidInput = EditText(this).apply {
            setSingleLine(true)
            setTextColor(COLOR_TEXT_PRIMARY)
            setHintTextColor(COLOR_TEXT_CAPTION)
            hint = "시험할 Wi-Fi 이름"
            setText(controller.activeTempTestSsid() ?: "Seven_wifi")
        }
        val pwInput = EditText(this).apply {
            setSingleLine(true)
            setTextColor(COLOR_TEXT_PRIMARY)
            setHintTextColor(COLOR_TEXT_CAPTION)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            hint = "비밀번호 8자 이상 (없으면 비워두기)"
            setText(if (controller.activeTempTestSsid() == null) "2127393302" else "")
        }
        box.addView(guide)
        box.addView(
            ssidInput,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        )
        box.addView(
            pwInput,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        )

        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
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
                    val ledgerVerifyLabel = if (res.verifiedInOsLedger) "정상 등록됨" else "미확인"
                    val msg = buildString {
                        appendLine("대상 Wi-Fi: ${res.ssid}")
                        appendLine("등록 결과: ${res.statusLabel}")
                        appendLine("대기 목록 확인: $ledgerVerifyLabel")
                        appendLine("현재 자동 연결 대기: ${res.osLedger.count}곳")
                        appendLine()
                        if (res.verifiedInOsLedger) {
                            append("앱을 닫고 기존 Wi-Fi를 끊은 뒤 5~15초 기다리면 자동으로 연결돼요.")
                        } else if (res.errorMessage != null) {
                            append("사유: ${res.errorMessage}")
                        }
                    }
                    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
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
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setTextColor(COLOR_TEXT_PRIMARY)
            setHintTextColor(COLOR_TEXT_CAPTION)
            setText(domainPrefs.getString(profile.id, "") ?: "")
            hint = "예: wifisecure.kr"
        }
        box.addView(input)

        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("${profile.ssid} · 보안 주소")
            .setMessage("보안 Wi-Fi 인증서 확인을 위한 보안 주소를 한 번만 입력해 주세요.")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                val d = input.text.toString().trim().lowercase()
                val valid = d.length in 1..253 && d.matches(
                    Regex("(?i)^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$")
                )
                if (valid) {
                    domainPrefs.edit().putString(profile.id, d).apply()
                    excludedIds.remove(profile.id)
                    persistOptOutState()
                    updateSummaries()
                    renderProfileCards()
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
                    renderProfileCards()
                    lastSnapshot?.let { applyLiveSnapshot(it) }

                    if (autoArmEnabled && controller.hasNearbyPermission()) {
                        val expectedEligible = controller.evaluateEligibility(
                            profiles, effectiveSelectedIds(), localDomainsMap()
                        ).eligible.size
                        val ledger = controller.readOsSuggestionLedger()
                        val hasTempTest = !controller.activeTempTestSsid().isNullOrBlank()
                        if (expectedEligible > 0 &&
                            (ledger.count < expectedEligible || (!hasTempTest && ledger.count != expectedEligible))
                        ) {
                            runBackgroundAutoArm(showToast = false, requestPermissionIfMissing = false)
                        }
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    sheetMetaView.text = "목록을 불러오지 못했어요: ${e.message}"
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
                renderProfileCards()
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
        internal const val KEY_AUTO_ARM_ENABLED = "auto_arm_enabled"
        private const val KEY_EXCLUDE_OPEN_WIFI = "exclude_open_wifi"
        private const val KEY_EXCLUDED_IDS = "excluded_profile_ids"
        private const val KEY_MIGRATED_SEVEN_WIFI_DEFAULT_OFF_V1 = "migrated_seven_wifi_default_off_v1"
        private const val SEVEN_WIFI_PROFILE_ID = "seven-wifi"
        private const val FILTER_ALL = "all"
        private const val FILTER_SECURE = "secure"
        private const val FILTER_OPEN = "open"
        private const val PRIMARY_NEUTRAL = 0
        private const val PRIMARY_BLUE = 1
        private const val PRIMARY_PORTAL = 2

        internal data class AutoArmContext(
            val profiles: List<Profile>,
            val selectedIds: Set<String>,
            val localDomains: Map<String, String>
        )

        internal fun loadAutoArmContext(context: Context): AutoArmContext {
            val appCtx = context.applicationContext
            val uiPrefs = appCtx.getSharedPreferences("ui", 0)
            val excludeOpenWifi = uiPrefs.getBoolean(KEY_EXCLUDE_OPEN_WIFI, false)
            val excludedIds = LinkedHashSet<String>()
            if (uiPrefs.contains(KEY_EXCLUDED_IDS)) {
                excludedIds.addAll(uiPrefs.getStringSet(KEY_EXCLUDED_IDS, emptySet()).orEmpty())
            }
            if (!uiPrefs.getBoolean(KEY_MIGRATED_SEVEN_WIFI_DEFAULT_OFF_V1, false)) {
                excludedIds.add(SEVEN_WIFI_PROFILE_ID)
                uiPrefs.edit()
                    .putStringSet(KEY_EXCLUDED_IDS, excludedIds.toSet())
                    .putBoolean(KEY_MIGRATED_SEVEN_WIFI_DEFAULT_OFF_V1, true)
                    .apply()
            }

            val loaded = ProfileRepository(appCtx).load(false)
            val arr = loaded.json.getJSONArray("profiles")
            val profiles = ArrayList<Profile>(arr.length())
            for (i in 0 until arr.length()) {
                profiles.add(Profile.from(arr.getJSONObject(i)))
            }

            val selectedIds = LinkedHashSet<String>()
            for (p in profiles) {
                if (excludedIds.contains(p.id)) continue
                if (excludeOpenWifi && p.authType == "OPEN") continue
                selectedIds.add(p.id)
            }

            val domainPrefs = appCtx.getSharedPreferences("local_domains", 0)
            val localDomains = domainPrefs.all.mapNotNull { (k, v) ->
                (v as? String)?.takeIf { it.isNotBlank() }?.let { k to it }
            }.toMap()

            return AutoArmContext(
                profiles = profiles,
                selectedIds = selectedIds,
                localDomains = localDomains
            )
        }

        // Samsung One UI Dark exact color tokens
        private const val COLOR_BG_ROOT = 0xFF000000.toInt()
        private const val COLOR_BG_SHEET = 0xFF101012.toInt()
        private const val COLOR_BG_CARD = 0xFF17171A.toInt()
        private const val COLOR_DIVIDER_CHIP = 0xFF26262A.toInt()
        private const val COLOR_ACCENT_BLUE = 0xFF3E91FF.toInt()
        private const val COLOR_STATUS_GREEN = 0xFF34C759.toInt()
        private const val COLOR_WARN_AMBER = 0xFFFF9F0A.toInt()
        private const val COLOR_TEXT_PRIMARY = 0xFFFAFAFA.toInt()
        private const val COLOR_TEXT_SECONDARY = 0xFFA1A1AA.toInt()
        private const val COLOR_TEXT_CAPTION = 0xFF6B7280.toInt()
        private const val COLOR_HANDLE = 0xFF3F3F46.toInt()
    }
}

/**
 * Pure Android Canvas vector Drawable rendering an 8-tooth gear with a center ring.
 * Zero unicode glyphs or external icon dependencies.
 */
class GearIconDrawable(initialColor: Int) : Drawable() {

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = initialColor
    }
    private val teethPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = initialColor
    }

    fun setColor(color: Int) {
        if (strokePaint.color != color) {
            strokePaint.color = color
            teethPaint.color = color
            invalidateSelf()
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val size = minOf(b.width(), b.height()).toFloat()
        val strokeW = (size * 0.095f).coerceAtLeast(1.8f)

        strokePaint.strokeWidth = strokeW
        teethPaint.strokeWidth = (size * 0.13f).coerceAtLeast(2.2f)

        val outerR = size * 0.42f
        val innerR = size * 0.30f
        val bodyR = size * 0.29f
        val holeR = size * 0.13f

        // 8 evenly spaced gear teeth
        for (i in 0 until 8) {
            val angleRad = i * (PI / 4.0)
            val cosA = cos(angleRad).toFloat()
            val sinA = sin(angleRad).toFloat()
            canvas.drawLine(
                cx + innerR * cosA,
                cy + innerR * sinA,
                cx + outerR * cosA,
                cy + outerR * sinA,
                teethPaint
            )
        }

        // Gear body ring & center hole
        canvas.drawCircle(cx, cy, bodyR, strokePaint)
        canvas.drawCircle(cx, cy, holeR, strokePaint)
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
        teethPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
        teethPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
