package com.krwifi.auto

import android.content.ComponentName
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Quick Settings TileService with strict 3-state fail-closed synchronization.
 * Pure Android framework only (zero AndroidX dependencies).
 */
class WifiAutoTileService : TileService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val inFlight = AtomicBoolean(false)

    @Volatile
    private var controller: WifiConnectionController? = null

    private fun ensureController(): WifiConnectionController {
        controller?.let { return it }
        return synchronized(this) {
            controller ?: WifiConnectionController(applicationContext) { msg ->
                android.util.Log.i("KRWiFiTile", msg)
            }.also { controller = it }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTileStateAsync()
    }

    override fun onClick() {
        super.onClick()
        if (!inFlight.compareAndSet(false, true)) return

        if (isLocked) {
            unlockAndRun { handleToggle() }
        } else {
            handleToggle()
        }
    }

    override fun onDestroy() {
        controller?.shutdown()
        controller = null
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun refreshTileStateAsync() {
        worker.execute {
            val ctrl = ensureController()
            val uiPrefs = applicationContext.getSharedPreferences("ui", 0)
            val autoArmEnabled = uiPrefs.getBoolean(V1HomeActivity.KEY_AUTO_ARM_ENABLED, true)
            val (state, subtitle) = evaluateTileState(ctrl, autoArmEnabled)
            applyTileOnMain(state, subtitle)
        }
    }

    private fun handleToggle() {
        worker.execute {
            try {
                val ctrl = ensureController()
                val uiPrefs = applicationContext.getSharedPreferences("ui", 0)
                val currentlyEnabled = uiPrefs.getBoolean(V1HomeActivity.KEY_AUTO_ARM_ENABLED, true)

                if (currentlyEnabled) {
                    uiPrefs.edit()
                        .putBoolean(V1HomeActivity.KEY_AUTO_ARM_ENABLED, false)
                        .apply()
                    ctrl.disarmAllSuggestions {
                        applyTileOnMain(Tile.STATE_INACTIVE, SUBTITLE_PAUSED)
                        inFlight.set(false)
                    }
                    return@execute
                }

                // OFF -> ON transition (fail-closed)
                if (!isWifiEnabled() || !hasNearbyWifiPermission(ctrl)) {
                    uiPrefs.edit()
                        .putBoolean(V1HomeActivity.KEY_AUTO_ARM_ENABLED, false)
                        .apply()
                    applyTileOnMain(Tile.STATE_INACTIVE, SUBTITLE_CHECK_APP)
                    inFlight.set(false)
                    return@execute
                }

                val ctx = V1HomeActivity.loadAutoArmContext(applicationContext)
                ctrl.syncBackgroundAutoArm(
                    profiles = ctx.profiles,
                    selectedIds = ctx.selectedIds,
                    localDomains = ctx.localDomains
                ) { res ->
                    val ledger = ctrl.readOsSuggestionLedger()
                    if (res.errorMessage == null && ledger.readSuccess && ledger.count > 0) {
                        uiPrefs.edit()
                            .putBoolean(V1HomeActivity.KEY_AUTO_ARM_ENABLED, true)
                            .apply()
                        applicationContext.getSharedPreferences("selection", 0).edit()
                            .putStringSet("selected", ctx.selectedIds)
                            .apply()
                        applyTileOnMain(Tile.STATE_ACTIVE, activeSubtitle(ledger.count))
                    } else {
                        uiPrefs.edit()
                            .putBoolean(V1HomeActivity.KEY_AUTO_ARM_ENABLED, false)
                            .apply()
                        applyTileOnMain(Tile.STATE_INACTIVE, SUBTITLE_CHECK_APP)
                    }
                    inFlight.set(false)
                }
            } catch (t: Throwable) {
                android.util.Log.w("KRWiFiTile", "handleToggle failed: ${t.message}")
                applicationContext.getSharedPreferences("ui", 0).edit()
                    .putBoolean(V1HomeActivity.KEY_AUTO_ARM_ENABLED, false)
                    .apply()
                applyTileOnMain(Tile.STATE_INACTIVE, SUBTITLE_CHECK_APP)
                inFlight.set(false)
            }
        }
    }

    private fun evaluateTileState(
        ctrl: WifiConnectionController,
        autoArmEnabled: Boolean
    ): Pair<Int, String> {
        if (!autoArmEnabled) {
            return Tile.STATE_INACTIVE to SUBTITLE_PAUSED
        }
        val wifiOn = isWifiEnabled()
        val nearbyOk = hasNearbyWifiPermission(ctrl)
        val ledger = ctrl.readOsSuggestionLedger()
        return if (wifiOn && nearbyOk && ledger.readSuccess && ledger.count > 0) {
            Tile.STATE_ACTIVE to activeSubtitle(ledger.count)
        } else {
            Tile.STATE_INACTIVE to SUBTITLE_CHECK_APP
        }
    }

    private fun isWifiEnabled(): Boolean {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return false
        return runCatching { wm.isWifiEnabled }.getOrDefault(false)
    }

    private fun hasNearbyWifiPermission(ctrl: WifiConnectionController): Boolean {
        return Build.VERSION.SDK_INT < 33 || ctrl.hasNearbyPermission()
    }

    private fun applyTileOnMain(state: Int, subtitle: String) {
        mainHandler.post {
            qsTile?.let { tile ->
                tile.label = TILE_LABEL
                tile.state = state
                tile.subtitle = subtitle
                tile.updateTile()
            }
        }
    }

    companion object {
        private const val TILE_LABEL = "공공 Wi-Fi"
        private const val SUBTITLE_PAUSED = "일시 중지"
        private const val SUBTITLE_CHECK_APP = "앱에서 확인"

        private fun activeSubtitle(count: Int): String = "켜짐 ($count)"

        fun requestRefresh(context: Context) {
            runCatching {
                val appCtx = context.applicationContext
                TileService.requestListeningState(
                    appCtx,
                    ComponentName(appCtx, WifiAutoTileService::class.java)
                )
            }
        }
    }
}
