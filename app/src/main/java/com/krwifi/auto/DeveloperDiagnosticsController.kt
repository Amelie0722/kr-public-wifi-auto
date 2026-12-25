package com.krwifi.auto

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.view.WindowInsets
import java.util.Locale

class DeveloperDiagnosticsController(private val activity:Activity) {
 fun createSnapshot(insets:WindowInsets?):String {
  val fine=activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
  val coarse=activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
  val lm=activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager
  val locationPossible=(fine||coarse)&&runCatching{lm.isProviderEnabled(LocationManager.GPS_PROVIDER)||lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)}.getOrDefault(false)
  val wifi=activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
  @Suppress("DEPRECATION") val info=runCatching{wifi.connectionInfo}.getOrNull()
  val bars=insets?.getInsets(WindowInsets.Type.systemBars())
  val density=activity.resources.displayMetrics.density
  val raw=buildString {
   appendLine("READ-ONLY DEVICE SNAPSHOT")
   appendLine("SDK=${Build.VERSION.SDK_INT}")
   val bridge=ShizukuBridge { }
   appendLine("SHIZUKU_AVAILABLE=${runCatching{bridge.alive()}.getOrDefault(false)}")
   appendLine("SHIZUKU_PERMISSION=${runCatching{bridge.permitted()}.getOrDefault(false)}")
   appendLine("LOCATION_PERMISSION_FINE=$fine")
   appendLine("LOCATION_PERMISSION_COARSE=$coarse")
   appendLine("FOREGROUND_LOCATION_POSSIBLE=$locationPossible")
   appendLine("WIFI_ENABLED=${runCatching{wifi.isWifiEnabled}.getOrDefault(false)}")
   appendLine("SSID=${info?.ssid ?: "unavailable"}")
   appendLine("BSSID=${info?.bssid ?: "unavailable"}")
   appendLine("SYSTEM_BARS_TOP_PX=${bars?.top ?: -1}")
   appendLine("SYSTEM_BARS_BOTTOM_PX=${bars?.bottom ?: -1}")
   appendLine("SYSTEM_BARS_TOP_DP=${if(bars!=null)String.format(Locale.US,"%.1f",bars.top/density) else "unknown"}")
   appendLine("SYSTEM_BARS_BOTTOM_DP=${if(bars!=null)String.format(Locale.US,"%.1f",bars.bottom/density) else "unknown"}")
  }
  return LogRedactor.clean(raw).also { safe ->
   (activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Masked diagnostics",safe))
  }
 }
}
