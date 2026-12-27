package com.krwifi.auto

import android.net.wifi.WifiInfo
import java.util.Locale

/** Resolves venue appearance from live SSID, independently of Wi-Fi security. */
object SkinMatchResolver {
    @Volatile
    var trademarkSafeMode: Boolean = true

    @Volatile
    var selectedSubwayLineId: String = "line2"

    private const val DEFAULT_SKIN_ID = "open"
    private var lastObservedSsid: String? = null
    private var manualOverrideId: String? = null
    private var manualOverrideSsid: String? = null
    private val presetsById by lazy { VenueSkinPresets.all.associateBy { it.id } }

    private val exactMatches: Map<String, String> = buildMap {
        listOf("ktx_wifi", "ktx-wifi-secure", "srt").forEach { put(it, "rail") }
        put("wifi_secure_metro", "subway")
        listOf("publicwifi@bus_secure", "publicwifi@bus_free", "ex-freewifi").forEach { put(it, "bus") }
        listOf("airportwifi", "kac_free_wifi").forEach { put(it, "airport") }
        listOf(
            "public wifi secure", "public wifi free", "seoul_secure", "seoul_secure_(3)",
            "seoul", "publicwifi_busan", "incheon_free_wifi", "daejeon_free_wifi",
            "daegu_free_wifi", "gwangju_free_wifi", "ulsan_free_wifi", "sejong_free_wifi"
        ).forEach { put(it, "public") }
        put("kt_starbucks_secure", "cafe")
        listOf("seven_wifi", "emart24").forEach { put(it, "store") }
    }

    private val keywordFallbacks = listOf(
        listOf("ktx", "srt") to "rail",
        listOf("subway", "metro") to "subway",
        listOf("bus") to "bus",
        listOf("airport") to "airport",
        listOf("public wifi", "seoul") to "public",
        listOf("eduroam") to "campus"
    )

    @Synchronized
    fun setManualChipOverride(chipId: String, currentSsid: String?) {
        if (presetsById.containsKey(chipId)) {
            manualOverrideId = chipId
            manualOverrideSsid = normalizeSsid(currentSsid)
            lastObservedSsid = normalizeSsid(currentSsid)
        }
    }

    @Synchronized
    fun clearManualChipOverride() {
        manualOverrideId = null
        manualOverrideSsid = null
    }

    @Synchronized
    fun resolveSkin(rawSsid: String?, manualChipOverride: String? = null): VenueSkinPreset {
        val normalized = normalizeSsid(rawSsid)
        if (normalized != lastObservedSsid) {
            manualOverrideId = null
            manualOverrideSsid = null
        }
        lastObservedSsid = normalized

        val overrideId = manualChipOverride ?: manualOverrideId
        val overrideIsCurrent = overrideId != null &&
            (manualChipOverride != null || manualOverrideSsid == normalized)
        if (overrideIsCurrent) presetsById[overrideId]?.let { return it }

        if (normalized.isNullOrBlank() || normalized == "<unknown ssid>") {
            return presetsById.getValue(DEFAULT_SKIN_ID)
        }
        exactMatches[normalized]?.let { return presetsById.getValue(it) }
        val fallback = keywordFallbacks.firstOrNull { (keywords, _) ->
            keywords.any { normalized.contains(it) }
        }?.second
        return presetsById[fallback ?: DEFAULT_SKIN_ID] ?: presetsById.getValue(DEFAULT_SKIN_ID)
    }

    fun resolveSubwayLine(rawSsid: String? = null): SubwayLineSpec {
        val norm = normalizeSsid(rawSsid)
        if (!norm.isNullOrBlank()) {
            when {
                norm.contains("gtx") -> return SubwayLinePalette.byId("gtxa")
                norm.contains("arex") -> return SubwayLinePalette.byId("arex")
                norm.contains("shinbundang") || norm.contains("dxline") -> return SubwayLinePalette.byId("shinbundang")
            }
        }
        return SubwayLinePalette.byId(selectedSubwayLineId)
    }

    fun resolveVisualState(
        isScanning: Boolean,
        isConnected: Boolean,
        liveSecurityType: Int?
    ): ConnectionVisualState {
        if (isScanning) return ConnectionVisualState.SCANNING
        if (!isConnected) return ConnectionVisualState.IDLE
        val encrypted = liveSecurityType in setOf(
            WifiInfo.SECURITY_TYPE_PSK,
            WifiInfo.SECURITY_TYPE_EAP,
            WifiInfo.SECURITY_TYPE_SAE,
            WifiInfo.SECURITY_TYPE_OWE,
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE,
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT
        )
        return if (encrypted) ConnectionVisualState.SECURE_CONNECTED
        else ConnectionVisualState.OPEN_WARNING
    }

    fun safeLabel(preset: VenueSkinPreset): String = when (preset.id) {
        "rail" -> "고속철도"
        "subway" -> "지하철 승강장"
        "groundrail" -> "지상철 · 철교"
        "bus" -> "시내·고속버스"
        "airport" -> "공항·터미널"
        "public" -> "공공 공간"
        "cafe" -> "프랜차이즈 카페"
        "mall" -> "쇼핑몰 · 복합시설"
        "store" -> "편의점 · 영화관"
        "campus" -> "병원 · 캠퍼스"
        else -> "주변 공간 대기 중"
    }

    fun normalizeSsid(rawSsid: String?): String? = rawSsid
        ?.trim()
        ?.removePrefix("\"")
        ?.removeSuffix("\"")
        ?.lowercase(Locale.ROOT)
}
