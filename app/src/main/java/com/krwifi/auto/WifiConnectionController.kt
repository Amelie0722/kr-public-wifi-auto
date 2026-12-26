package com.krwifi.auto

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Phase 1 Core Wi-Fi Controller.
 * - Real-time ConnectivityManager.NetworkCallback observer (FLAG_INCLUDE_LOCATION_INFO, minSdk 33).
 * - One-tap connect via protected WifiEngine.sync() (zero modifications to WifiEngine.kt).
 * - One-tap disconnect via WifiManager.removeNetworkSuggestions(emptyList()) with OS fallback signal.
 */
class WifiConnectionController(
    private val context: Context,
    private val onLog: (String) -> Unit = {}
) {
    data class LiveWifiSnapshot(
        val wifiEnabled: Boolean,
        val isConnected: Boolean,
        val rawSsid: String?,
        val displaySsid: String?,
        val ssidMasked: Boolean,
        val securityType: Int?,
        val rssiDbm: Int?,
        val isScanning: Boolean,
        val visualState: ConnectionVisualState,
        val statusHint: String? = null
    )

    sealed class ConnectResult {
        data class Synced(val count: Int, val skippedEapDomainCount: Int) : ConnectResult()
        object NoSelection : ConnectResult()
        data class NeedsEapDomain(val profile: Profile) : ConnectResult()
        data class Error(val message: String) : ConnectResult()
    }

    sealed class DisconnectResult {
        object Disconnected : DisconnectResult()
        data class RequiresSystemPanel(val removeCode: Int) : DisconnectResult()
        data class Error(val message: String) : DisconnectResult()
    }

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var listener: ((LiveWifiSnapshot) -> Unit)? = null
    private var registered = false

    @Volatile private var isScanning = false
    @Volatile private var transientHint: String? = null
    @Volatile private var activeWifiNetwork: Network? = null
    @Volatile private var latestWifiInfo: WifiInfo? = null

    private var scanTimeoutRunnable: Runnable? = null
    private var disconnectVerifyRunnable: Runnable? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback(
        ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO
    ) {
        override fun onAvailable(network: Network) {
            activeWifiNetwork = network
            val caps = runCatching { connectivityManager.getNetworkCapabilities(network) }.getOrNull()
            latestWifiInfo = caps?.transportInfo as? WifiInfo ?: latestWifiInfo
            if (isScanning) {
                isScanning = false
                cancelScanTimeout()
                transientHint = null
            }
            emitSnapshot()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (!networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return
            activeWifiNetwork = network
            (networkCapabilities.transportInfo as? WifiInfo)?.let { latestWifiInfo = it }
            if (isScanning) {
                isScanning = false
                cancelScanTimeout()
                transientHint = null
            }
            emitSnapshot()
        }

        override fun onLost(network: Network) {
            if (activeWifiNetwork == network) {
                activeWifiNetwork = null
                latestWifiInfo = null
            }
            emitSnapshot()
        }
    }

    fun startObserving(onSnapshot: (LiveWifiSnapshot) -> Unit) {
        listener = onSnapshot
        refreshActiveState()
        if (!registered) {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            runCatching {
                connectivityManager.registerNetworkCallback(request, networkCallback)
                registered = true
            }.onFailure {
                onLog("NetworkCallback register failed: ${it.message}")
            }
        }
        emitSnapshot()
    }

    fun stopObserving() {
        listener = null
        cancelScanTimeout()
        disconnectVerifyRunnable?.let { mainHandler.removeCallbacks(it) }
        disconnectVerifyRunnable = null
        if (registered) {
            runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
            registered = false
        }
    }

    fun shutdown() {
        stopObserving()
        worker.shutdownNow()
    }

    fun refreshNow() {
        refreshActiveState()
        emitSnapshot()
    }

    fun hasNearbyPermission(): Boolean {
        return appContext.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun hasLocationPermission(): Boolean {
        return appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun currentSnapshot(): LiveWifiSnapshot {
        val enabled = runCatching { wifiManager.isWifiEnabled }.getOrDefault(false)
        val info = latestWifiInfo ?: readFallbackWifiInfo()
        val connected = activeWifiNetwork != null || isActiveNetworkWifi()
        val rawSsid = if (connected) readRawSsid(info) else null
        val cleaned = cleanSsid(rawSsid)
        val masked = connected && cleaned == null
        val security = if (connected) runCatching { info?.currentSecurityType }.getOrNull() else null
        val rssi = if (connected) runCatching { info?.rssi }.getOrNull()?.takeIf { it > -127 } else null

        val visual = SkinMatchResolver.resolveVisualState(
            isScanning = isScanning,
            isConnected = connected,
            liveSecurityType = security
        )

        return LiveWifiSnapshot(
            wifiEnabled = enabled,
            isConnected = connected,
            rawSsid = rawSsid,
            displaySsid = cleaned,
            ssidMasked = masked,
            securityType = security,
            rssiDbm = rssi,
            isScanning = isScanning,
            visualState = visual,
            statusHint = transientHint
        )
    }

    fun connectSelected(
        profiles: List<Profile>,
        selectedIds: Set<String>,
        localDomains: Map<String, String>,
        onResult: (ConnectResult) -> Unit
    ) {
        if (selectedIds.isEmpty()) {
            mainHandler.post { onResult(ConnectResult.NoSelection) }
            return
        }

        val chosen = profiles.filter { selectedIds.contains(it.id) }
        if (chosen.isEmpty()) {
            mainHandler.post { onResult(ConnectResult.NoSelection) }
            return
        }

        val missingDomainEap = chosen.filter { p ->
            p.authType == "EAP_PEAP" &&
                p.tier == 3 &&
                (localDomains[p.id].isNullOrBlank() && p.domainSuffix.isNullOrBlank())
        }
        val eligibleCount = chosen.count { p ->
            when (p.authType) {
                "OPEN" -> p.tier == 4
                "WPA2_PSK" -> p.tier == 2 && !p.effectivePassword().isNullOrBlank()
                "EAP_PEAP" -> {
                    val domain = localDomains[p.id]?.takeIf { it.isNotBlank() } ?: p.domainSuffix
                    val tierOk = p.tier == 1 || (p.tier == 3 && !domain.isNullOrBlank())
                    tierOk && !domain.isNullOrBlank() && !p.identity.isNullOrBlank() && !p.effectivePassword().isNullOrBlank()
                }
                else -> false
            }
        }

        if (eligibleCount == 0 && missingDomainEap.isNotEmpty()) {
            mainHandler.post { onResult(ConnectResult.NeedsEapDomain(missingDomainEap.first())) }
            return
        }

        isScanning = true
        transientHint = "공공 Wi-Fi 자동연결 제안 등록 중..."
        emitSnapshot()
        scheduleScanTimeout()

        worker.execute {
            try {
                val synced = WifiEngine(appContext, onLog).sync(profiles, selectedIds, localDomains)
                if (synced > 0) {
                    transientHint = "자동연결 제안 ${synced}개 활성 · 주변 AP 감지 시 즉시 연결"
                    emitSnapshot()
                    mainHandler.post {
                        onResult(ConnectResult.Synced(synced, missingDomainEap.size))
                    }
                } else {
                    isScanning = false
                    cancelScanTimeout()
                    transientHint = "등록 가능한 Wi-Fi 제안이 없습니다"
                    emitSnapshot()
                    mainHandler.post {
                        onResult(ConnectResult.Error("제안 등록 실패 (권한 또는 프로필 조건 확인)"))
                    }
                }
            } catch (e: Throwable) {
                isScanning = false
                cancelScanTimeout()
                transientHint = null
                emitSnapshot()
                mainHandler.post {
                    onResult(ConnectResult.Error(e.message ?: e.javaClass.simpleName))
                }
            }
        }
    }

    fun disconnectOneTap(onResult: (DisconnectResult) -> Unit) {
        isScanning = false
        cancelScanTimeout()
        disconnectVerifyRunnable?.let { mainHandler.removeCallbacks(it) }
        transientHint = "연결 해제 요청 중..."
        emitSnapshot()

        worker.execute {
            try {
                val code = wifiManager.removeNetworkSuggestions(emptyList())
                onLog("v2 one-tap disconnect removeNetworkSuggestions(emptyList())=$code")

                val verify = Runnable {
                    refreshActiveState()
                    val stillConnected = activeWifiNetwork != null || isActiveNetworkWifi()
                    if (!stillConnected) {
                        transientHint = "Wi-Fi 연결이 해제되었습니다"
                        emitSnapshot()
                        onResult(DisconnectResult.Disconnected)
                    } else {
                        transientHint = "시스템 저장망은 하단 패널에서 1탭 해제하세요"
                        emitSnapshot()
                        onResult(DisconnectResult.RequiresSystemPanel(code))
                    }
                }
                disconnectVerifyRunnable = verify
                mainHandler.postDelayed(verify, 1600L)
            } catch (e: Throwable) {
                transientHint = null
                emitSnapshot()
                mainHandler.post {
                    onResult(DisconnectResult.Error(e.message ?: e.javaClass.simpleName))
                }
            }
        }
    }

    fun clearTransientHint() {
        transientHint = null
        emitSnapshot()
    }

    fun scanNearbySsidSignals(): Map<String, Int> {
        if (!hasLocationPermission()) return emptyMap()
        return runCatching {
            @Suppress("DEPRECATION")
            val results = wifiManager.scanResults.orEmpty()
            val out = LinkedHashMap<String, Int>()
            for (r in results) {
                val norm = SkinMatchResolver.normalizeSsid(readScanSsid(r)) ?: continue
                if (norm.isBlank()) continue
                val prev = out[norm]
                if (prev == null || r.level > prev) {
                    out[norm] = r.level
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    @Suppress("DEPRECATION")
    private fun readScanSsid(result: android.net.wifi.ScanResult): String? {
        val modern = runCatching { result.wifiSsid?.toString() }.getOrNull()
        return modern?.takeIf { it.isNotBlank() } ?: result.SSID
    }

    private fun refreshActiveState() {
        val active = runCatching { connectivityManager.activeNetwork }.getOrNull()
        val caps = active?.let { runCatching { connectivityManager.getNetworkCapabilities(it) }.getOrNull() }
        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            activeWifiNetwork = active
            latestWifiInfo = (caps.transportInfo as? WifiInfo) ?: readFallbackWifiInfo()
        } else {
            activeWifiNetwork = null
            latestWifiInfo = null
        }
    }

    private fun isActiveNetworkWifi(): Boolean {
        val active = runCatching { connectivityManager.activeNetwork }.getOrNull() ?: return false
        val caps = runCatching { connectivityManager.getNetworkCapabilities(active) }.getOrNull() ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    @Suppress("DEPRECATION")
    private fun readFallbackWifiInfo(): WifiInfo? {
        return runCatching { wifiManager.connectionInfo }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun readRawSsid(info: WifiInfo?): String? {
        return runCatching { info?.ssid }.getOrNull()
    }

    private fun cleanSsid(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim().removePrefix("\"").removeSuffix("\"")
        if (trimmed.isBlank()) return null
        if (trimmed.equals("<unknown ssid>", ignoreCase = true)) return null
        if (trimmed.equals("0x", ignoreCase = true)) return null
        return trimmed
    }

    private fun scheduleScanTimeout() {
        cancelScanTimeout()
        val task = Runnable {
            if (isScanning) {
                isScanning = false
                emitSnapshot()
            }
        }
        scanTimeoutRunnable = task
        mainHandler.postDelayed(task, 8500L)
    }

    private fun cancelScanTimeout() {
        scanTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        scanTimeoutRunnable = null
    }

    private fun emitSnapshot() {
        val snap = currentSnapshot()
        mainHandler.post { listener?.invoke(snap) }
    }

    companion object {
        fun isEncryptedSecurity(securityType: Int?): Boolean {
            return securityType in setOf(
                WifiInfo.SECURITY_TYPE_PSK,
                WifiInfo.SECURITY_TYPE_EAP,
                WifiInfo.SECURITY_TYPE_SAE,
                WifiInfo.SECURITY_TYPE_OWE,
                WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE,
                WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT
            )
        }

        fun securityLabel(securityType: Int?): String = when (securityType) {
            WifiInfo.SECURITY_TYPE_EAP,
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE,
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT -> "EAP 보안"
            WifiInfo.SECURITY_TYPE_SAE -> "WPA3 보안"
            WifiInfo.SECURITY_TYPE_PSK -> "WPA2 보안"
            WifiInfo.SECURITY_TYPE_OWE -> "OWE 암호화"
            WifiInfo.SECURITY_TYPE_OPEN -> "개방형 (비암호화)"
            else -> "보안 확인 중"
        }

        fun signalLabel(rssiDbm: Int?): String = when {
            rssiDbm == null -> ""
            rssiDbm >= -55 -> "신호 매우 강함"
            rssiDbm >= -67 -> "신호 양호"
            rssiDbm >= -78 -> "신호 보통"
            else -> "신호 약함"
        }
    }
}
