package com.krwifi.auto

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowInsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class DeveloperDiagnosticsController(private val activity: Activity) {
    private data class SnapshotData(
        val fine: Boolean,
        val coarse: Boolean,
        val locationPossible: Boolean = false,
        val wifiEnabled: Boolean = false,
        val ssid: String = "unavailable",
        val bssid: String = "unavailable",
        val bssidState: String = "NONE/SECURE",
        val scanTop3: String = "[]",
        val shizukuAvailable: Boolean = false,
        val shizukuPermission: Boolean = false
    )

    private fun bssidState(infoBssid: String?, scans: List<android.net.wifi.ScanResult>): String {
        val normalized = infoBssid?.trim()?.lowercase(Locale.US)
        val state = when {
            normalized.isNullOrBlank() || normalized == "<unknown>" -> "NONE"
            normalized == "02:00:00:00:00:00" -> "MASKED_02"
            else -> "REAL"
        }
        val match = scans.firstOrNull { it.BSSID.equals(infoBssid, true) }
        val capabilities = match?.capabilities.orEmpty().uppercase(Locale.US)
        val secured = capabilities.contains("WEP") || capabilities.contains("WPA") ||
            capabilities.contains("RSN") || capabilities.contains("EAP") ||
            capabilities.contains("SAE") || capabilities.contains("OWE")
        return "$state/${if (match != null && !secured) "OPEN" else "SECURE"}"
    }

    private fun scanTop3(wifi: WifiManager): String {
        val now = SystemClock.elapsedRealtime()
        val rows = runCatching { wifi.scanResults }.getOrDefault(emptyList())
            .asSequence()
            .filter { !it.BSSID.isNullOrBlank() && it.level > -127 }
            .sortedByDescending { it.level }
            .take(3)
            .map { scan ->
                val digest = MessageDigest.getInstance("SHA-256")
                    .digest(scan.BSSID.lowercase(Locale.US).toByteArray(Charsets.UTF_8))
                val hash = digest.take(2).joinToString("") { "%02x".format(it) }.uppercase(Locale.US)
                val age = (now - scan.timestamp / 1_000L).coerceAtLeast(0L)
                "$hash:${scan.level}dBm:${age}ms"
            }.toList()
        return if (rows.isEmpty()) "[]" else rows.joinToString(prefix = "[", postfix = "]")
    }

    private fun snapshotText(data: SnapshotData, insets: WindowInsets?, gpsFixMs: String, accuracyM: String, ageMs: String): String {
        val bars = insets?.getInsets(WindowInsets.Type.systemBars())
        val density = activity.resources.displayMetrics.density
        return buildString {
            appendLine("READ-ONLY DEVICE SNAPSHOT")
            appendLine("SDK=${Build.VERSION.SDK_INT}")
            appendLine("SHIZUKU_AVAILABLE=${data.shizukuAvailable}")
            appendLine("SHIZUKU_PERMISSION=${data.shizukuPermission}")
            appendLine("LOCATION_PERMISSION_FINE=${data.fine}")
            appendLine("LOCATION_PERMISSION_COARSE=${data.coarse}")
            appendLine("FOREGROUND_LOCATION_POSSIBLE=${data.locationPossible}")
            appendLine("WIFI_ENABLED=${data.wifiEnabled}")
            appendLine("SSID=${data.ssid}")
            appendLine("BSSID=${data.bssid}")
            appendLine("bssid_state=${data.bssidState}")
            appendLine("scan_top3=${data.scanTop3}")
            appendLine("gps_fix_ms=$gpsFixMs")
            appendLine("gps_quality=accuracy_m:$accuracyM,loc_age_ms:$ageMs")
            appendLine("SYSTEM_BARS_TOP_PX=${bars?.top ?: -1}")
            appendLine("SYSTEM_BARS_BOTTOM_PX=${bars?.bottom ?: -1}")
            appendLine("SYSTEM_BARS_TOP_DP=${if (bars != null) String.format(Locale.US, "%.1f", bars.top / density) else "unknown"}")
            appendLine("SYSTEM_BARS_BOTTOM_DP=${if (bars != null) String.format(Locale.US, "%.1f", bars.bottom / density) else "unknown"}")
        }
    }

    fun collectSnapshotAsync(insets: WindowInsets?, callback: (String) -> Unit): CancellationSignal {
        val cancellation = CancellationSignal()
        val mainHandler = Handler(Looper.getMainLooper())
        val executor = Executors.newSingleThreadExecutor()
        val completed = AtomicBoolean(false)
        val fine = activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val dataRef = AtomicReference(SnapshotData(fine = fine, coarse = coarse))

        fun deliver(gpsFix: String, accuracy: String, age: String, allowCanceled: Boolean = false) {
            val safe = LogRedactor.clean(snapshotText(dataRef.get(), insets, gpsFix, accuracy, age))
            mainHandler.post {
                if ((allowCanceled || !cancellation.isCanceled) && !activity.isFinishing && !activity.isDestroyed) callback(safe)
            }
        }

        val timeout = Runnable {
            if (completed.compareAndSet(false, true)) {
                cancellation.cancel()
                executor.shutdownNow()
                deliver("TIMEOUT_8S", "unavailable", "unavailable", allowCanceled = true)
            }
        }

        cancellation.setOnCancelListener {
            if (completed.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(timeout)
                executor.shutdownNow()
            }
        }
        mainHandler.postDelayed(timeout, 8_000L)

        executor.execute {
            if (cancellation.isCanceled) return@execute
            val context = activity.applicationContext
            val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val wifi = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val info = runCatching { wifi.connectionInfo }.getOrNull()
            val scans = runCatching { wifi.scanResults }.getOrDefault(emptyList())
            val providers = runCatching {
                listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { locationManager.isProviderEnabled(it) }
            }.getOrDefault(emptyList())
            val bridge = ShizukuBridge { }
            dataRef.set(
                SnapshotData(
                    fine = fine,
                    coarse = coarse,
                    locationPossible = (fine || coarse) && providers.isNotEmpty(),
                    wifiEnabled = runCatching { wifi.isWifiEnabled }.getOrDefault(false),
                    ssid = info?.ssid ?: "unavailable",
                    bssid = info?.bssid ?: "unavailable",
                    bssidState = bssidState(info?.bssid, scans),
                    scanTop3 = scanTop3(wifi),
                    shizukuAvailable = runCatching { bridge.alive() }.getOrDefault(false),
                    shizukuPermission = runCatching { bridge.permitted() }.getOrDefault(false)
                )
            )
            if (cancellation.isCanceled) return@execute
            if ((!fine && !coarse) || Build.VERSION.SDK_INT < Build.VERSION_CODES.R || providers.isEmpty()) {
                if (completed.compareAndSet(false, true)) {
                    mainHandler.removeCallbacks(timeout)
                    executor.shutdown()
                    deliver("TIMEOUT_8S", "unavailable", "unavailable")
                }
                return@execute
            }

            val provider = if (providers.contains(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
            val requestStarted = SystemClock.elapsedRealtime()
            try {
                locationManager.getCurrentLocation(provider, cancellation, executor) { location: Location? ->
                    if (!completed.compareAndSet(false, true)) return@getCurrentLocation
                    mainHandler.removeCallbacks(timeout)
                    executor.shutdown()
                    if (location == null) {
                        deliver("TIMEOUT_8S", "unavailable", "unavailable")
                    } else {
                        val fixMs = (SystemClock.elapsedRealtime() - requestStarted).coerceAtLeast(0L)
                        val age = if (location.elapsedRealtimeNanos > 0L) {
                            (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos).coerceAtLeast(0L) / 1_000_000L
                        } else {
                            (System.currentTimeMillis() - location.time).coerceAtLeast(0L)
                        }
                        deliver(fixMs.toString(), String.format(Locale.US, "%.1f", location.accuracy), age.toString())
                    }
                }
            } catch (_: SecurityException) {
                if (completed.compareAndSet(false, true)) {
                    mainHandler.removeCallbacks(timeout)
                    executor.shutdown()
                    deliver("TIMEOUT_8S", "unavailable", "unavailable")
                }
            } catch (_: RuntimeException) {
                if (completed.compareAndSet(false, true)) {
                    mainHandler.removeCallbacks(timeout)
                    executor.shutdown()
                    deliver("TIMEOUT_8S", "unavailable", "unavailable")
                }
            }
        }
        return cancellation
    }
}
