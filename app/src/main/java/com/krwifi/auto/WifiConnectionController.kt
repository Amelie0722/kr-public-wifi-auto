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
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Core Wi-Fi Controller (Phase 2 Auto-Arm + Live OS Suggestion Ledger + Self-Test).
 * - Real-time ConnectivityManager.NetworkCallback observer (FLAG_INCLUDE_LOCATION_INFO, minSdk 33).
 * - Background auto-arm via protected WifiEngine.sync() (zero modifications to WifiEngine.kt).
 * - Live readback of Android OS suggestion ledger via WifiManager.getNetworkSuggestions().
 * - Built-in code-level self-diagnosis + 1-minute temporary hotspot self-test.
 */
class WifiConnectionController(
    private val context: Context,
    private val onLog: (String) -> Unit = {}
) {
    data class OsLedgerSnapshot(
        val count: Int,
        val ssids: List<String>,
        val readSuccess: Boolean,
        val errorMessage: String? = null
    )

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
        val osSuggestionCount: Int = 0,
        val osSuggestedSsids: List<String> = emptyList(),
        val isManagedSuggestionActive: Boolean = false,
        val statusHint: String? = null
    )

    sealed class ConnectResult {
        data class Synced(
            val count: Int,
            val osLedgerCount: Int,
            val skippedEapDomainCount: Int
        ) : ConnectResult()
        object NoSelection : ConnectResult()
        data class NeedsEapDomain(val profile: Profile) : ConnectResult()
        data class Error(val message: String) : ConnectResult()
    }

    sealed class DisconnectResult {
        object Disconnected : DisconnectResult()
        data class RequiresSystemPanel(val removeCode: Int) : DisconnectResult()
        data class Error(val message: String) : DisconnectResult()
    }

    data class AutoArmResult(
        val requestedSelectedCount: Int,
        val eligibleCount: Int,
        val syncedCount: Int,
        val skippedEapDomainCount: Int,
        val osLedger: OsLedgerSnapshot,
        val errorMessage: String? = null
    )

    data class SelfDiagnosisReport(
        val nearbyPermGranted: Boolean,
        val locationPermGranted: Boolean,
        val wifiEnabled: Boolean,
        val currentConnectedSsid: String?,
        val selectedCount: Int,
        val eligibleSsids: List<String>,
        val missingDomainEapSsids: List<String>,
        val ledgerBefore: OsLedgerSnapshot,
        val syncedReturnCount: Int,
        val ledgerAfter: OsLedgerSnapshot,
        val summaryVerdict: String,
        val formattedText: String
    )

    data class TempTestResult(
        val ssid: String,
        val statusCode: Int,
        val statusLabel: String,
        val verifiedInOsLedger: Boolean,
        val osLedger: OsLedgerSnapshot,
        val errorMessage: String? = null
    )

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
    @Volatile private var activeTempTestSuggestion: WifiNetworkSuggestion? = null
    @Volatile private var activeTempTestSsid: String? = null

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

    fun readOsSuggestionLedger(): OsLedgerSnapshot {
        return try {
            val list = wifiManager.networkSuggestions.orEmpty()
            val ssids = LinkedHashSet<String>()
            for (s in list) {
                val raw = readSuggestionSsid(s)
                val cleaned = cleanSsid(raw)
                if (!cleaned.isNullOrBlank()) {
                    ssids.add(cleaned)
                }
            }
            OsLedgerSnapshot(
                count = list.size,
                ssids = ssids.toList(),
                readSuccess = true
            )
        } catch (e: Throwable) {
            onLog("readOsSuggestionLedger error: ${e.javaClass.simpleName}: ${e.message}")
            OsLedgerSnapshot(
                count = 0,
                ssids = emptyList(),
                readSuccess = false,
                errorMessage = e.message ?: e.javaClass.simpleName
            )
        }
    }

    private fun readSuggestionSsid(suggestion: WifiNetworkSuggestion): String? {
        return runCatching { suggestion.ssid }.getOrNull()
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

        val ledger = readOsSuggestionLedger()
        val managedActive = connected && cleaned != null &&
            ledger.ssids.any { it.equals(cleaned, ignoreCase = true) }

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
            osSuggestionCount = ledger.count,
            osSuggestedSsids = ledger.ssids,
            isManagedSuggestionActive = managedActive,
            statusHint = transientHint
        )
    }

    /**
     * Background Auto-Arm: keeps Android OS suggestion ledger synced even while connected to home Wi-Fi.
     * Whenever the user walks into range of any armed SSID, Android OS connects automatically without opening the app.
     */
    fun syncBackgroundAutoArm(
        profiles: List<Profile>,
        selectedIds: Set<String>,
        localDomains: Map<String, String>,
        onComplete: (AutoArmResult) -> Unit = {}
    ) {
        val chosen = profiles.filter { selectedIds.contains(it.id) }
        val (eligible, missingEap) = partitionEligibility(chosen, localDomains)

        worker.execute {
            try {
                if (selectedIds.isEmpty() || eligible.isEmpty()) {
                    // Cleanly disarm OS suggestions when user unchecks all eligible profiles
                    runCatching { wifiManager.removeNetworkSuggestions(emptyList()) }
                    val after = readOsSuggestionLedger()
                    emitSnapshot()
                    mainHandler.post {
                        onComplete(
                            AutoArmResult(
                                requestedSelectedCount = selectedIds.size,
                                eligibleCount = eligible.size,
                                syncedCount = 0,
                                skippedEapDomainCount = missingEap.size,
                                osLedger = after
                            )
                        )
                    }
                    return@execute
                }

                val synced = WifiEngine(appContext, onLog).sync(profiles, selectedIds, localDomains)
                // Re-apply temporary test suggestion if one is currently active
                activeTempTestSuggestion?.let { testS ->
                    runCatching { wifiManager.addNetworkSuggestions(listOf(testS)) }
                }
                val after = readOsSuggestionLedger()
                onLog("auto-arm sync=$synced osLedger=${after.count} (${after.ssids.joinToString()})")
                emitSnapshot()
                mainHandler.post {
                    onComplete(
                        AutoArmResult(
                            requestedSelectedCount = selectedIds.size,
                            eligibleCount = eligible.size,
                            syncedCount = synced,
                            skippedEapDomainCount = missingEap.size,
                            osLedger = after
                        )
                    )
                }
            } catch (e: Throwable) {
                val after = readOsSuggestionLedger()
                emitSnapshot()
                mainHandler.post {
                    onComplete(
                        AutoArmResult(
                            requestedSelectedCount = selectedIds.size,
                            eligibleCount = eligible.size,
                            syncedCount = 0,
                            skippedEapDomainCount = missingEap.size,
                            osLedger = after,
                            errorMessage = e.message ?: e.javaClass.simpleName
                        )
                    )
                }
            }
        }
    }

    /**
     * Pure code-level 1-tap self-diagnosis: syncs selected profiles, reads back WifiManager.getNetworkSuggestions(),
     * and proves whether Android OS physically holds the auto-connect rules right now.
     */
    fun runQuickSelfDiagnosis(
        profiles: List<Profile>,
        selectedIds: Set<String>,
        localDomains: Map<String, String>,
        onReport: (SelfDiagnosisReport) -> Unit
    ) {
        val chosen = profiles.filter { selectedIds.contains(it.id) }
        val (eligible, missingEap) = partitionEligibility(chosen, localDomains)

        worker.execute {
            val nearbyOk = hasNearbyPermission()
            val locationOk = hasLocationPermission()
            val wifiOn = runCatching { wifiManager.isWifiEnabled }.getOrDefault(false)
            val snapBefore = currentSnapshot()
            val beforeLedger = readOsSuggestionLedger()

            var syncedCount = 0
            var syncError: String? = null
            if (nearbyOk && eligible.isNotEmpty()) {
                try {
                    syncedCount = WifiEngine(appContext, onLog).sync(profiles, selectedIds, localDomains)
                    activeTempTestSuggestion?.let { testS ->
                        runCatching { wifiManager.addNetworkSuggestions(listOf(testS)) }
                    }
                } catch (e: Throwable) {
                    syncError = "${e.javaClass.simpleName}: ${e.message}"
                }
            }

            val afterLedger = readOsSuggestionLedger()
            emitSnapshot()

            val verdict = when {
                !nearbyOk -> "[차단] 근처 Wi-Fi 기기 권한이 없어 OS 등록이 막혀 있습니다."
                !wifiOn -> "[주의] 기기 Wi-Fi가 꺼져 있습니다."
                selectedIds.isEmpty() -> "[대기] 선택된 프로필이 0개입니다. 하단에서 공공 Wi-Fi를 선택하세요."
                eligible.isEmpty() && missingEap.isNotEmpty() ->
                    "[주의] 선택한 항목이 모두 도메인 미입력 EAP 보안망이라 OS 등록이 0개입니다."
                syncError != null -> "[실패] 동기화 예외 발생: $syncError"
                afterLedger.count > 0 ->
                    "[합격] Android OS 장부에 ${afterLedger.count}개 자동연결 대기 확인됨. 앱을 꺼도 전파 범위 진입 시 자동 연결됩니다."
                else ->
                    "[주의] OS 장부 등록이 0개입니다. 시스템 설정에서 이 앱의 'Wi-Fi 제어/네트워크 제안 허용' 상태를 확인하세요."
            }

            val formatted = buildString {
                appendLine("=== KRWiFi 자동연결 코드 자가진단 ===")
                appendLine("기기: ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT})")
                appendLine("Wi-Fi 전원: ${if (wifiOn) "ON" else "OFF"}")
                appendLine("현재 연결망: ${snapBefore.displaySsid ?: if (snapBefore.isConnected) "연결됨(SSID 숨김)" else "미연결"}")
                appendLine("근처 Wi-Fi 권한: ${if (nearbyOk) "허용 (PASS)" else "미허용 (FAIL)"}")
                appendLine("위치 권한(SSID 감지): ${if (locationOk) "허용 (PASS)" else "미허용 (WARN)"}")
                appendLine("--------------------------------")
                appendLine("선택 프로필: ${selectedIds.size}개 (즉시 등록 가능: ${eligible.size}개)")
                if (missingEap.isNotEmpty()) {
                    appendLine("도메인 미입력 EAP 제외: ${missingEap.size}개 (${missingEap.joinToString { it.ssid }})")
                }
                appendLine("OS 장부 (동기화 전): ${beforeLedger.count}개")
                appendLine("WifiEngine.sync 반환: ${syncedCount}개")
                appendLine("OS 장부 (동기화 후 실측): ${afterLedger.count}개")
                appendLine("OS 보유 SSID: ${if (afterLedger.ssids.isEmpty()) "없음" else afterLedger.ssids.joinToString(", ")}")
                if (activeTempTestSsid != null) {
                    appendLine("임시 테스트망 활성: $activeTempTestSsid")
                }
                appendLine("--------------------------------")
                appendLine("최종 판정: $verdict")
                appendLine()
                appendLine("[실전 확인 팁]")
                appendLine("1. 최초 1회 상단 알림 '네트워크 제안 허용'을 반드시 수락해야 합니다.")
                appendLine("2. Android OS는 기존에 수동 저장된 Wi-Fi(예: 집 공유기)가 잡혀 있으면 제안망보다 기존 저장망을 우선합니다.")
            }

            val report = SelfDiagnosisReport(
                nearbyPermGranted = nearbyOk,
                locationPermGranted = locationOk,
                wifiEnabled = wifiOn,
                currentConnectedSsid = snapBefore.displaySsid,
                selectedCount = selectedIds.size,
                eligibleSsids = eligible.map { it.ssid },
                missingDomainEapSsids = missingEap.map { it.ssid },
                ledgerBefore = beforeLedger,
                syncedReturnCount = syncedCount,
                ledgerAfter = afterLedger,
                summaryVerdict = verdict,
                formattedText = formatted
            )
            mainHandler.post { onReport(report) }
        }
    }

    /**
     * Registers 1 temporary WPA2 or OPEN hotspot/test Wi-Fi suggestion directly into Android OS
     * and reads back WifiManager.getNetworkSuggestions() for immediate proof.
     */
    fun registerTempTestSuggestion(
        rawSsid: String,
        passphrase: String?,
        onResult: (TempTestResult) -> Unit
    ) {
        val ssid = rawSsid.trim().removePrefix("\"").removeSuffix("\"")
        if (ssid.isBlank()) {
            mainHandler.post {
                onResult(
                    TempTestResult(
                        ssid = "",
                        statusCode = -1,
                        statusLabel = "SSID가 비어 있습니다",
                        verifiedInOsLedger = false,
                        osLedger = readOsSuggestionLedger(),
                        errorMessage = "테스트할 Wi-Fi 이름(SSID)을 입력하세요."
                    )
                )
            }
            return
        }
        val pw = passphrase?.trim().orEmpty()
        if (pw.isNotEmpty() && pw.length !in 8..63) {
            mainHandler.post {
                onResult(
                    TempTestResult(
                        ssid = ssid,
                        statusCode = -1,
                        statusLabel = "비밀번호 길이 오류",
                        verifiedInOsLedger = false,
                        osLedger = readOsSuggestionLedger(),
                        errorMessage = "WPA2 비밀번호는 8~63자여야 합니다 (개방형 테스트는 비워두세요)."
                    )
                )
            }
            return
        }

        worker.execute {
            try {
                // Remove previous temporary test suggestion if any
                activeTempTestSuggestion?.let { prev ->
                    runCatching { wifiManager.removeNetworkSuggestions(listOf(prev)) }
                }

                val builder = WifiNetworkSuggestion.Builder().setSsid(ssid)
                if (pw.isNotEmpty()) {
                    builder.setWpa2Passphrase(pw)
                }
                val suggestion = builder.build()
                val code = wifiManager.addNetworkSuggestions(listOf(suggestion))
                onLog("temp test addNetworkSuggestions(ssid=$ssid) code=$code")

                val ok = code == WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS ||
                    code == WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE
                if (ok) {
                    activeTempTestSuggestion = suggestion
                    activeTempTestSsid = ssid
                }

                val ledger = readOsSuggestionLedger()
                val verified = ledger.ssids.any { it.equals(ssid, ignoreCase = true) }
                emitSnapshot()

                mainHandler.post {
                    onResult(
                        TempTestResult(
                            ssid = ssid,
                            statusCode = code,
                            statusLabel = suggestionStatusLabel(code),
                            verifiedInOsLedger = verified,
                            osLedger = ledger,
                            errorMessage = if (ok) null else suggestionStatusLabel(code)
                        )
                    )
                }
            } catch (e: Throwable) {
                val ledger = readOsSuggestionLedger()
                mainHandler.post {
                    onResult(
                        TempTestResult(
                            ssid = ssid,
                            statusCode = -1,
                            statusLabel = "예외 발생",
                            verifiedInOsLedger = false,
                            osLedger = ledger,
                            errorMessage = e.message ?: e.javaClass.simpleName
                        )
                    )
                }
            }
        }
    }

    fun removeTempTestSuggestion(
        profiles: List<Profile>,
        selectedIds: Set<String>,
        localDomains: Map<String, String>,
        onDone: (OsLedgerSnapshot) -> Unit
    ) {
        worker.execute {
            activeTempTestSuggestion?.let { prev ->
                runCatching { wifiManager.removeNetworkSuggestions(listOf(prev)) }
            }
            activeTempTestSuggestion = null
            activeTempTestSsid = null
            // Re-sync normal selected profiles so user's main selections stay intact
            if (hasNearbyPermission() && selectedIds.isNotEmpty()) {
                runCatching { WifiEngine(appContext, onLog).sync(profiles, selectedIds, localDomains) }
            }
            val ledger = readOsSuggestionLedger()
            emitSnapshot()
            mainHandler.post { onDone(ledger) }
        }
    }

    fun activeTempTestSsid(): String? = activeTempTestSsid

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

        val (eligible, missingDomainEap) = partitionEligibility(chosen, localDomains)
        if (eligible.isEmpty() && missingDomainEap.isNotEmpty()) {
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
                activeTempTestSuggestion?.let { testS ->
                    runCatching { wifiManager.addNetworkSuggestions(listOf(testS)) }
                }
                val ledger = readOsSuggestionLedger()
                if (synced > 0) {
                    transientHint = "OS 자동연결 ${ledger.count}개 대기 · 전파 감지 시 자동 연결"
                    emitSnapshot()
                    mainHandler.post {
                        onResult(ConnectResult.Synced(synced, ledger.count, missingDomainEap.size))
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

        val snap = currentSnapshot()
        if (snap.isConnected && !snap.ssidMasked && !snap.isManagedSuggestionActive) {
            // Connected to a user-saved system Wi-Fi (e.g. home router): preserve armed public Wi-Fi suggestions
            transientHint = "시스템 저장망은 하단 패널에서 1탭 해제하세요 (자동연결 대기 유지)"
            emitSnapshot()
            mainHandler.post { onResult(DisconnectResult.RequiresSystemPanel(0)) }
            return
        }

        transientHint = "연결 해제 요청 중..."
        emitSnapshot()

        worker.execute {
            try {
                val code = wifiManager.removeNetworkSuggestions(emptyList())
                activeTempTestSuggestion = null
                activeTempTestSsid = null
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

    private fun partitionEligibility(
        chosen: List<Profile>,
        localDomains: Map<String, String>
    ): Pair<List<Profile>, List<Profile>> {
        val eligible = ArrayList<Profile>()
        val missingEap = ArrayList<Profile>()
        for (p in chosen) {
            when (p.authType) {
                "OPEN" -> if (p.tier == 4) eligible.add(p)
                "WPA2_PSK" -> if (p.tier == 2 && !p.effectivePassword().isNullOrBlank()) eligible.add(p)
                "EAP_PEAP" -> {
                    val domain = localDomains[p.id]?.takeIf { it.isNotBlank() } ?: p.domainSuffix
                    val tierOk = p.tier == 1 || (p.tier == 3 && !domain.isNullOrBlank())
                    if (tierOk && !domain.isNullOrBlank() && !p.identity.isNullOrBlank() && !p.effectivePassword().isNullOrBlank()) {
                        eligible.add(p)
                    } else if (p.tier == 3 && domain.isNullOrBlank()) {
                        missingEap.add(p)
                    }
                }
            }
        }
        return eligible to missingEap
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
        fun suggestionStatusLabel(code: Int): String = when (code) {
            WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS -> "OS 등록 성공 (자동연결 대기 활성)"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE -> "이미 OS 장부에 등록됨"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_APP_DISALLOWED -> "OS에서 이 앱의 Wi-Fi 제안이 거부됨 (시스템 설정에서 허용 필요)"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_EXCEEDS_MAX_PER_APP -> "앱당 최대 등록 개수 초과"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_NOT_ALLOWED -> "OS 정책상 이 네트워크 제안 불가"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_INVALID -> "SSID 또는 비밀번호 규격 오류"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_INTERNAL -> "Android OS 내부 오류"
            else -> "OS 응답 코드: $code"
        }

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
