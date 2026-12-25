package com.krwifi.auto

import android.content.Context
import android.net.wifi.WifiEnterpriseConfig
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build

/** Isolated TOFU probes; cleanup is restricted to this session's Probe C suggestion. */
class TofuProbe(context: Context, private val log: (String) -> Unit) {
    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var probeCSuggestion: WifiNetworkSuggestion? = null

    private fun exception(prefix: String, error: Throwable) {
        log("$prefix: ${error.javaClass.simpleName}: ${error.message}")
    }

    fun logEnvironment() {
        try {
            log("TOFU ENV model=${Build.MODEL}; android=${Build.VERSION.RELEASE}; sdk=${Build.VERSION.SDK_INT}; isTrustOnFirstUseSupported=${wifiManager.isTrustOnFirstUseSupported}")
        } catch (error: Throwable) {
            exception("TOFU environment check failed", error)
        }
    }

    fun createKtxSuggestion(ktxPassword: String): WifiNetworkSuggestion? {
        return try {
            logEnvironment()
            WifiNetworkSuggestion.Builder()
                .setSsid("KTX_WiFi")
                .setWpa2Passphrase(ktxPassword)
                .build()
                .also { log("Probe A suggestion built: KTX_WiFi; password sourced from Profile.effectivePassword()") }
        } catch (error: Throwable) {
            exception("Probe A build failed", error)
            null
        }
    }

    fun createTofuSuggestion(): WifiNetworkSuggestion? {
        return try {
            logEnvironment()
            val config = WifiEnterpriseConfig().apply {
                eapMethod = WifiEnterpriseConfig.Eap.PEAP
                phase2Method = WifiEnterpriseConfig.Phase2.MSCHAPV2
                identity = "wifi"
                password = "wifi"
                enableTrustOnFirstUse(true)
            }
            WifiNetworkSuggestion.Builder()
                .setSsid("PublicWiFi Secure")
                .setWpa2EnterpriseConfig(config)
                .build()
                .also { log("TOFU suggestion built: PublicWiFi Secure; PEAP/MSCHAPV2; CA/domain omitted") }
        } catch (error: Throwable) {
            exception("TOFU suggestion build failed", error)
            null
        }
    }

    fun addTofuSuggestionDirectly(): Int? {
        return try {
            val suggestion = createTofuSuggestion() ?: return null
            probeCSuggestion = suggestion
            val result = wifiManager.addNetworkSuggestions(listOf(suggestion))
            log("Probe C addNetworkSuggestions=$result (${statusName(result)}); requested=1")
            result
        } catch (error: Throwable) {
            exception("Probe C addNetworkSuggestions failed", error)
            null
        }
    }

    fun removeProbeCOnly(): Int? {
        return try {
            val suggestion = probeCSuggestion
            if (suggestion == null) {
                log("Probe C cleanup skipped: no Probe C suggestion tracked in this session")
                return null
            }
            val result = wifiManager.removeNetworkSuggestions(listOf(suggestion))
            log("Probe C removeNetworkSuggestions=$result (${statusName(result)}); removed=1")
            if (result == WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS) probeCSuggestion = null
            result
        } catch (error: Throwable) {
            exception("Probe C cleanup failed", error)
            null
        }
    }

    private fun statusName(code: Int): String = when (code) {
        WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS -> "STATUS_NETWORK_SUGGESTIONS_SUCCESS"
        WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_APP_DISALLOWED -> "STATUS_NETWORK_SUGGESTIONS_ERROR_APP_DISALLOWED"
        WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE -> "STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE"
        WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_EXCEEDS_MAX_PER_APP -> "STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_EXCEEDS_MAX_PER_APP"
        WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_REMOVE_INVALID -> "STATUS_NETWORK_SUGGESTIONS_ERROR_REMOVE_INVALID"
        WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_INTERNAL -> "STATUS_NETWORK_SUGGESTIONS_ERROR_INTERNAL"
        else -> "UNKNOWN_STATUS"
    }
}
