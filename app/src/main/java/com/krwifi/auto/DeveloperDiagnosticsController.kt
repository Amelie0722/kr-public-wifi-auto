package com.krwifi.auto

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowInsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class DeveloperDiagnosticsController(private val activity:Activity) {
 private data class GpsSnapshot(val fixMs:String,val accuracyM:String,val ageMs:String)

 private fun gpsSnapshot(lm:LocationManager,fine:Boolean,coarse:Boolean):GpsSnapshot {
  if((!fine&&!coarse)||Build.VERSION.SDK_INT<Build.VERSION_CODES.R||
   activity.isFinishing||activity.isDestroyed) {
   return GpsSnapshot("TIMEOUT_8S","unavailable","unavailable")
  }
  val providers=runCatching {
   listOf(LocationManager.GPS_PROVIDER,LocationManager.NETWORK_PROVIDER)
    .filter { lm.isProviderEnabled(it) }
  }.getOrDefault(emptyList())
  if(providers.isEmpty()) return GpsSnapshot("TIMEOUT_8S","unavailable","unavailable")

  val started=SystemClock.elapsedRealtime()
  val result=AtomicReference<Location?>(null)
  val responseAt=AtomicLong(-1L)
  val latch=CountDownLatch(1)
  val executor=Executors.newSingleThreadExecutor()
  val signals=providers.map { CancellationSignal() }
  try {
   providers.forEachIndexed { index,provider ->
    runCatching {
     lm.getCurrentLocation(provider,signals[index],executor) { location ->
      if(location!=null&&result.compareAndSet(null,location)) {
       responseAt.set(SystemClock.elapsedRealtime())
       latch.countDown()
      }
     }
    }
   }
   val received=runCatching { latch.await(8,TimeUnit.SECONDS) }.getOrDefault(false)
   if(!received) return GpsSnapshot("TIMEOUT_8S","unavailable","unavailable")
   val location=result.get() ?: return GpsSnapshot("TIMEOUT_8S","unavailable","unavailable")
   val elapsed=(responseAt.get()-started).coerceAtLeast(0L)
   val age=if(location.elapsedRealtimeNanos>0L) {
    (SystemClock.elapsedRealtimeNanos()-location.elapsedRealtimeNanos).coerceAtLeast(0L)/1_000_000L
   } else {
    (System.currentTimeMillis()-location.time).coerceAtLeast(0L)
   }
   return GpsSnapshot(
    elapsed.toString(),
    String.format(Locale.US,"%.1f",location.accuracy),
    age.toString()
   )
  } catch(_:SecurityException) {
   return GpsSnapshot("TIMEOUT_8S","unavailable","unavailable")
  } finally {
   signals.forEach { runCatching { it.cancel() } }
   executor.shutdownNow()
  }
 }

 private fun bssidState(infoBssid:String?,scanResults:List<android.net.wifi.ScanResult>):String {
  val normalized=infoBssid?.trim()?.lowercase(Locale.US)
  val state=when {
   normalized.isNullOrBlank()||normalized=="<unknown>" -> "NONE"
   normalized=="02:00:00:00:00:00" -> "MASKED_02"
   else -> "REAL"
  }
  val match=scanResults.firstOrNull { it.BSSID.equals(infoBssid,true) }
  val capabilities=match?.capabilities.orEmpty().uppercase(Locale.US)
  val secured=capabilities.contains("WEP")||capabilities.contains("WPA")||
   capabilities.contains("RSN")||capabilities.contains("EAP")||
   capabilities.contains("SAE")||capabilities.contains("OWE")
  val security=if(match!=null&&!secured) "OPEN" else "SECURE"
  return "$state/$security"
 }

 private fun scanTop3(wifi:WifiManager):String {
  val now=SystemClock.elapsedRealtime()
  val rows=runCatching { wifi.scanResults }.getOrDefault(emptyList())
   .asSequence()
   .filter { !it.BSSID.isNullOrBlank() && it.level > -127 }
   .sortedByDescending { it.level }
   .take(3)
   .map { scan ->
    val digest=MessageDigest.getInstance("SHA-256")
     .digest(scan.BSSID.lowercase(Locale.US).toByteArray(Charsets.UTF_8))
    val hash=digest.take(2).joinToString("") { "%02x".format(it) }.uppercase(Locale.US)
    val age=(now-scan.timestamp/1_000L).coerceAtLeast(0L)
    "$hash:${scan.level}dBm:${age}ms"
   }.toList()
  return if(rows.isEmpty()) "[]" else rows.joinToString(prefix="[",postfix="]")
 }

 fun createSnapshot(insets:WindowInsets?):String {
  val fine=activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
  val coarse=activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
  val lm=activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager
  val locationPossible=(fine||coarse)&&runCatching{lm.isProviderEnabled(LocationManager.GPS_PROVIDER)||lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)}.getOrDefault(false)
  val wifi=activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
  @Suppress("DEPRECATION") val info=runCatching{wifi.connectionInfo}.getOrNull()
  val scans=runCatching { wifi.scanResults }.getOrDefault(emptyList())
  val gps=gpsSnapshot(lm,fine,coarse)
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
   appendLine("bssid_state=${bssidState(info?.bssid,scans)}")
   appendLine("scan_top3=${scanTop3(wifi)}")
   appendLine("gps_fix_ms=${gps.fixMs}")
   appendLine("gps_quality=accuracy_m:${gps.accuracyM},loc_age_ms:${gps.ageMs}")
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
