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
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Core Wi-Fi Controller (Track 1A: Captive Portal 1-Tap Detection & Resolution + Opt-out Auto-Arm).
 * - Tracks Wi-Fi NetworkCallback independently from cellular default route so unvalidated Captive Portal Wi-Fi
 *   is reliably detected even when 5G/LTE is active on Galaxy S24+.
 * - Resolves Captive Portal launch cleanly using public Android SDK only (zero @SystemApi, zero extra perms):
 *   1) Nudges OS NetworkMonitor via reportNetworkConnectivity(wifiNet, false) to re-surface login prompt.
 *   2) Checks RFC 8908 HTTPS captivePortalApiUrl -> user-portal-url over Wi-Fi interface.
 *   3) Opens portal check URL in browser when Wi-Fi is default route, or routes directly to system Wi-Fi screen
 *      (where One UI's privileged CaptivePortalLogin binds to Wi-Fi bypassing 5G).
 * - Zero modifications to protected WifiEngine.kt or SyncWorkers.kt.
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

    data class EligibilitySummary(
        val eligible: List<Profile>,
        val missingDomainEap: List<Profile>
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
        val isCaptivePortal: Boolean = false,
        val isValidated: Boolean = false,
        val isWifiDefaultRoute: Boolean = false,
        val portalApiUrl: String? = null,
        val osSuggestionCount: Int = 0,
        val osSuggestedSsids: List<String> = emptyList(),
        val isManagedSuggestionActive: Boolean = false,
        val statusHint: String? = null
    )

    sealed class PortalLaunchPlan {
        data class OpenDirectUrl(val url: String, val fromRfc8908: Boolean) : PortalLaunchPlan()
        object OpenSystemWifiSignIn : PortalLaunchPlan()
        object NotNeeded : PortalLaunchPlan()
    }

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
        data class Disconnected(val disarmedOs: Boolean) : DisconnectResult()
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
    @Volatile private var callbackWifiNetwork: Network? = null
    @Volatile private var activeWifiNetwork: Network? = null
    @Volatile private var latestWifiInfo: WifiInfo? = null
    @Volatile private var captivePortalFlag: Boolean = false
    @Volatile private var validatedFlag: Boolean = false
    @Volatile private var latestPortalApiUrl: String? = null
    @Volatile private var activeTempTestSuggestion: WifiNetworkSuggestion? = null
    @Volatile private var activeTempTestSsid: String? = null

    private var scanTimeoutRunnable: Runnable? = null
    private var disconnectVerifyRunnable: Runnable? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback(
        ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO
    ) {
        override fun onAvailable(network: Network) {
            callbackWifiNetwork = network
            activeWifiNetwork = network
            val caps = runCatching { connectivityManager.getNetworkCapabilities(network) }.getOrNull()
            updateWifiCaps(network, caps)
            if (isScanning) {
                isScanning = false
                cancelScanTimeout()
                transientHint = null
            }
            emitSnapshot()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (!networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return
            val wasPortal = captivePortalFlag
            callbackWifiNetwork = network
            activeWifiNetwork = network
            updateWifiCaps(network, networkCapabilities)
            if (isScanning) {
                isScanning = false
                cancelScanTimeout()
                transientHint = null
            }
            if (wasPortal && !captivePortalFlag && validatedFlag) {
                transientHint = null
            }
            emitSnapshot()
        }

        override fun onLost(network: Network) {
            if (callbackWifiNetwork == network || activeWifiNetwork == network) {
                callbackWifiNetwork = null
                activeWifiNetwork = null
                latestWifiInfo = null
                captivePortalFlag = false
                validatedFlag = false
                latestPortalApiUrl = null
            }
            emitSnapshot()
        }
    }

    private fun updateWifiCaps(network: Network, caps: NetworkCapabilities?) {
        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            (caps.transportInfo as? WifiInfo)?.let { latestWifiInfo = it }
            captivePortalFlag = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
            validatedFlag = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            latestPortalApiUrl = readCaptivePortalApiUrl(network)
        }
    }

    private fun readCaptivePortalApiUrl(network: Network): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        return runCatching {
            val lp = connectivityManager.getLinkProperties(network) ?: return@runCatching null
            lp.javaClass.getMethod("getCaptivePortalApiUrl").invoke(lp)?.toString()
        }.getOrNull()?.takeIf { it.isNotBlank() }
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

    fun evaluateEligibility(
        profiles: List<Profile>,
        selectedIds: Set<String>,
        localDomains: Map<String, String>
    ): EligibilitySummary {
        val chosen = profiles.filter { selectedIds.contains(it.id) }
        val (eligible, missingEap) = partitionEligibility(chosen, localDomains)
        return EligibilitySummary(eligible = eligible, missingDomainEap = missingEap)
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
        val wifiNet = callbackWifiNetwork ?: activeWifiNetwork
        val defaultNet = runCatching { connectivityManager.activeNetwork }.getOrNull()
        val wifiIsDefault = wifiNet != null && defaultNet != null && wifiNet == defaultNet
        val connected = wifiNet != null || isActiveNetworkWifi()
        val info = latestWifiInfo ?: readFallbackWifiInfo()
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
            isCaptivePortal = connected && captivePortalFlag,
            isValidated = connected && validatedFlag,
            isWifiDefaultRoute = wifiIsDefault,
            portalApiUrl = if (connected) latestPortalApiUrl else null,
            osSuggestionCount = ledger.count,
            osSuggestedSsids = ledger.ssids,
            isManagedSuggestionActive = managedActive,
            statusHint = transientHint
        )
    }

    fun resolveCaptivePortalLaunch(onPlan: (PortalLaunchPlan) -> Unit) {
        val wifiNet = callbackWifiNetwork ?: activeWifiNetwork
        if (wifiNet == null) {
            mainHandler.post { onPlan(PortalLaunchPlan.NotNeeded) }
            return
        }

        val defaultNet = runCatching { connectivityManager.activeNetwork }.getOrNull()
        val wifiIsDefault = defaultNet != null && defaultNet == wifiNet
        val apiUrl = latestPortalApiUrl

        worker.execute {
            runCatching { connectivityManager.reportNetworkConnectivity(wifiNet, false) }

            if (!apiUrl.isNullOrBlank() && apiUrl.startsWith("https://", ignoreCase = true)) {
                val userUrl = fetchRfc8908UserPortalUrl(wifiNet, apiUrl)
                if (!userUrl.isNullOrBlank()) {
                    mainHandler.post {
                        onPlan(PortalLaunchPlan.OpenDirectUrl(userUrl, fromRfc8908 = true))
                    }
                    return@execute
                }
            }

            if (wifiIsDefault) {
                mainHandler.post {
                    onPlan(PortalLaunchPlan.OpenDirectUrl(PORTAL_TRIGGER_URL, fromRfc8908 = false))
                }
                return@execute
            }

            mainHandler.post { onPlan(PortalLaunchPlan.OpenSystemWifiSignIn) }
        }
    }

    private fun fetchRfc8908UserPortalUrl(wifiNet: Network, apiUrl: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (wifiNet.openConnection(URL(apiUrl)) as? HttpURLConnection) ?: return null
            conn.requestMethod = "GET"
            conn.connectTimeout = 2200
            conn.readTimeout = 2200
            conn.setRequestProperty("Accept", "application/captive+json, application/json")
            if (conn.responseCode !in 200..299) return null
            val sb = StringBuilder()
            BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
                val buf = CharArray(1024)
                var total = 0
                while (total < 16384) {
                    val n = reader.read(buf)
                    if (n <= 0) break
                    sb.append(buf, 0, n)
                    total += n
                }
            }
            val json = JSONObject(sb.toString())
            val candidate = json.optString("user-portal-url", "").trim()
            val valid = candidate.length in 8..512 &&
                (candidate.startsWith("https://", ignoreCase = true) ||
                    candidate.startsWith("http://", ignoreCase = true))
            if (valid) candidate else null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    fun disarmAllSuggestions(onDone: (OsLedgerSnapshot) -> Unit = {}) {
        isScanning = false
        cancelScanTimeout()
        disconnectVerifyRunnable?.let { mainHandler.removeCallbacks(it) }
        transientHint = null

        worker.execute {
            runCatching { wifiManager.removeNetworkSuggestions(emptyList()) }
            activeTempTestSuggestion = null
            activeTempTestSsid = null
            val after = readOsSuggestionLedger()
            onLog("disarmAllSuggestions -> count=${after.count}")
            emitSnapshot()
            mainHandler.post { onDone(after) }
        }
    }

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
                    runCatching { wifiManager.removeNetworkSuggestions(emptyList()) }
                    activeTempTestSuggestion?.let { testS ->
                        runCatching { wifiManager.addNetworkSuggestions(listOf(testS)) }
                    }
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
                activeTempTestSuggestion?.let { testS ->
                    runCatching { wifiManager.addNetworkSuggestions(listOf(testS)) }
                }
                val after = readOsSuggestionLedger()
                onLog("auto-arm sync=$synced active=${after.count}")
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

    fun runQuickSelfDiagnosis(
        profiles: List<Profile>,
        selectedIds: Set<String>,
        localDomains: Map<String, String>,
        masterEnabled: Boolean,
        excludeOpenWifi: Boolean,
        excludedCount: Int,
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
            if (masterEnabled && nearbyOk && eligible.isNotEmpty()) {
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
                !masterEnabled -> "[일시 중지] 자동 연결이 꺼져 있습니다. 홈 화면에서 다시 켜세요."
                !nearbyOk -> "[권한 필요] 근처 Wi-Fi 기기 권한을 허용해야 자동 연결이 작동합니다."
                !wifiOn -> "[확인 필요] 휴대폰 Wi-Fi가 꺼져 있습니다."
                snapBefore.isCaptivePortal -> "[웹 인증 대기] 현재 Wi-Fi는 웹 로그인 버튼을 눌러야 인터넷이 열립니다."
                selectedIds.isEmpty() -> "[대기] 켜져 있는 공공 Wi-Fi가 없습니다. 목록에서 제외 항목을 확인하세요."
                eligible.isEmpty() && missingEap.isNotEmpty() ->
                    "[설정 필요] 켜진 항목이 모두 보안 주소 입력이 필요한 보안 Wi-Fi입니다."
                syncError != null -> "[오류] 동기화 실패: $syncError"
                afterLedger.count > 0 ->
                    "[정상] 자동 연결 대기 목록에 ${afterLedger.count}곳이 등록되어 있습니다. 앱을 닫아도 근처에 가면 자동으로 연결됩니다."
                else ->
                    "[확인 필요] 대기 목록이 비어 있습니다. 휴대폰 알림에서 이 앱의 Wi-Fi 제안을 허용했는지 확인하세요."
            }

            val masterLabel = if (masterEnabled) "켜짐" else "일시 중지"
            val openLabel = if (excludeOpenWifi) "제외 중 (보안망만 사용)" else "포함 (기본)"
            val wifiPowerLabel = if (wifiOn) "켜짐" else "꺼짐"
            val connLabel = snapBefore.displaySsid ?: if (snapBefore.isConnected) "연결됨 (이름 숨김)" else "미연결"
            val portalLabel = if (snapBefore.isCaptivePortal) "필요 (감지됨)" else "해당 없음"
            val validatedLabel = when {
                snapBefore.isValidated -> "정상 소통"
                snapBefore.isConnected -> "검증 전"
                else -> "미연결"
            }
            val nearbyLabel = if (nearbyOk) "허용됨" else "필요"
            val locLabel = if (locationOk) "허용됨" else "미허용"
            val missingEapNames = if (missingEap.isNotEmpty()) {
                " (" + missingEap.joinToString { it.ssid } + ")"
            } else {
                ""
            }
            val ledgerNames = if (afterLedger.ssids.isEmpty()) "없음" else afterLedger.ssids.joinToString(", ")

            val formatted = buildString {
                appendLine("=== 앱 상태 점검 결과 ===")
                appendLine("기기: ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                appendLine("자동 연결 상태: $masterLabel")
                appendLine("비밀번호 없는 Wi-Fi: $openLabel")
                appendLine("직접 끈 Wi-Fi: ${excludedCount}곳")
                appendLine("Wi-Fi 전원: $wifiPowerLabel")
                appendLine("현재 연결: $connLabel")
                appendLine("웹 인증 필요(포털): $portalLabel")
                appendLine("인터넷 검증(Validated): $validatedLabel")
                appendLine("근처 기기 권한: $nearbyLabel")
                appendLine("위치 권한(이름 표시): $locLabel")
                appendLine("--------------------------------")
                appendLine("바로 연결 가능: ${eligible.size}곳")
                appendLine("보안 주소 입력 필요: ${missingEap.size}곳$missingEapNames")
                appendLine("대기 목록 (점검 전 -> 후): ${beforeLedger.count}곳 -> ${afterLedger.count}곳")
                appendLine("대기 중인 이름: $ledgerNames")
                if (activeTempTestSsid != null) {
                    appendLine("임시 시험 Wi-Fi: $activeTempTestSsid")
                }
                appendLine("--------------------------------")
                appendLine("판정: $verdict")
                appendLine()
                appendLine("[참고 사항]")
                appendLine("1. 처음 1회 상단 알림의 '네트워크 제안 허용'을 수락해야 자동 연결이 동작합니다.")
                appendLine("2. 웹 인증이 필요한 공공 Wi-Fi에 붙으면 홈 버튼이 자동으로 '웹 인증 페이지 열기'로 바뀝니다.")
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
                        statusLabel = "Wi-Fi 이름이 비어 있습니다",
                        verifiedInOsLedger = false,
                        osLedger = readOsSuggestionLedger(),
                        errorMessage = "시험할 Wi-Fi 이름을 입력하세요."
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
                        errorMessage = "비밀번호는 8~63자여야 합니다 (비밀번호가 없다면 비워두세요)."
                    )
                )
            }
            return
        }

        worker.execute {
            try {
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
                            statusLabel = "오류 발생",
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
        masterEnabled: Boolean,
        onDone: (OsLedgerSnapshot) -> Unit
    ) {
        worker.execute {
            activeTempTestSuggestion?.let { prev ->
                runCatching { wifiManager.removeNetworkSuggestions(listOf(prev)) }
            }
            activeTempTestSuggestion = null
            activeTempTestSsid = null
            if (masterEnabled && hasNearbyPermission() && selectedIds.isNotEmpty()) {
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
        transientHint = "자동 연결 대기 목록을 준비하고 있어요"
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
                    transientHint = "자동 연결 대기 ${ledger.count}곳 · 근처에 가면 자동 연결돼요"
                    emitSnapshot()
                    mainHandler.post {
                        onResult(ConnectResult.Synced(synced, ledger.count, missingDomainEap.size))
                    }
                } else {
                    isScanning = false
                    cancelScanTimeout()
                    transientHint = "등록할 수 있는 Wi-Fi가 없어요"
                    emitSnapshot()
                    mainHandler.post {
                        onResult(ConnectResult.Error("등록에 실패했어요. 권한과 목록을 확인해 주세요."))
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
        if (snap.isConnected && (!snap.isManagedSuggestionActive || snap.ssidMasked)) {
            transientHint = "저장된 Wi-Fi는 아래 인터넷 패널에서 끊어 주세요"
            emitSnapshot()
            mainHandler.post { onResult(DisconnectResult.RequiresSystemPanel(0)) }
            return
        }

        transientHint = "연결을 끊고 있어요..."
        emitSnapshot()

        worker.execute {
            try {
                val code = wifiManager.removeNetworkSuggestions(emptyList())
                activeTempTestSuggestion = null
                activeTempTestSsid = null
                onLog("v2 one-tap disconnect removeNetworkSuggestions(emptyList())=$code")

                val verify = Runnable {
                    refreshActiveState()
                    val stillConnected = callbackWifiNetwork != null || activeWifiNetwork != null || isActiveNetworkWifi()
                    if (!stillConnected) {
                        transientHint = null
                        emitSnapshot()
                        onResult(DisconnectResult.Disconnected(disarmedOs = true))
                    } else {
                        transientHint = "인터넷 패널에서 연결을 끊어 주세요"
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
        val cbNet = callbackWifiNetwork
        if (cbNet != null) {
            val cbCaps = runCatching { connectivityManager.getNetworkCapabilities(cbNet) }.getOrNull()
            if (cbCaps != null && cbCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                activeWifiNetwork = cbNet
                updateWifiCaps(cbNet, cbCaps)
                if (latestWifiInfo == null) {
                    latestWifiInfo = readFallbackWifiInfo()
                }
                return
            } else {
                callbackWifiNetwork = null
            }
        }

        val active = runCatching { connectivityManager.activeNetwork }.getOrNull()
        val caps = active?.let { runCatching { connectivityManager.getNetworkCapabilities(it) }.getOrNull() }
        if (active != null && caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            activeWifiNetwork = active
            updateWifiCaps(active, caps)
            if (latestWifiInfo == null) {
                latestWifiInfo = readFallbackWifiInfo()
            }
        } else {
            activeWifiNetwork = null
            latestWifiInfo = null
            captivePortalFlag = false
            validatedFlag = false
            latestPortalApiUrl = null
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
        const val PORTAL_TRIGGER_URL = "http://connectivitycheck.gstatic.com/generate_204"

        fun suggestionStatusLabel(code: Int): String = when (code) {
            WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS -> "대기 목록 등록 완료"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE -> "이미 대기 목록에 있음"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_APP_DISALLOWED -> "휴대폰 설정에서 Wi-Fi 제안이 거부되어 있음"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_EXCEEDS_MAX_PER_APP -> "등록 가능한 최대 개수 초과"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_NOT_ALLOWED -> "등록할 수 없는 Wi-Fi 정책"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_INVALID -> "이름 또는 비밀번호 형식 오류"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_INTERNAL -> "안드로이드 시스템 일시 오류"
            else -> "응답 코드: $code"
        }

        fun securityLabel(securityType: Int?): String = when (securityType) {
            WifiInfo.SECURITY_TYPE_EAP,
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE,
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT -> "기업용 보안"
            WifiInfo.SECURITY_TYPE_SAE -> "WPA3 보안"
            WifiInfo.SECURITY_TYPE_PSK -> "WPA2 보안"
            WifiInfo.SECURITY_TYPE_OWE -> "암호화 연결"
            WifiInfo.SECURITY_TYPE_OPEN -> "비밀번호 없음"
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
