package com.krwifi.auto
object LogRedactor {
 private val mac = Regex("(?i)(?<![0-9a-f])(?:[0-9a-f]{2}:){5}[0-9a-f]{2}(?![0-9a-f])")
 private val secret = Regex("(?i)(password|passwd|psk|preSharedKey|credential|identity)\\s*([:=])\\s*([^,;\\s]+)")
 private val ssid = Regex("(?i)(ssid\\s*[:=]\\s*)(?:\\\"([^\\\"]*)\\\"|([^,;\\s]+))")
 private val safe = setOf("KTX_WiFi","PublicWiFi Secure","Seoul_Secure","SEOUL_Secure")
 fun clean(input:String):String = input.lineSequence().joinToString("\\n") { line ->
  var s=line.replace(mac,"<MASKED>").replace(secret) { m -> m.groupValues[1]+m.groupValues[2]+"<MASKED>" }
  s=ssid.replace(s) { m -> val v=m.groupValues[2].ifBlank { m.groupValues[3] }; m.groupValues[1]+if(v in safe)v else "<MASKED>" }
  s
 }
}