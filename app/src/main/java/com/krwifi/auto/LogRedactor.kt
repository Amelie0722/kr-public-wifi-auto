package com.krwifi.auto
object LogRedactor {
 private val mac=Regex("(?i)(?<![0-9a-f])(?:[0-9a-f]{2}:){5}[0-9a-f]{2}(?![0-9a-f])")
 private val bssid=Regex("(?i)(bssid\\s*[:=]\\s*)(?:\"[^\"]*\"|'[^']*'|[^,;\\s}]+)")
 private val secret=Regex("(?i)((?:password|passwd|passphrase|psk|preSharedKey|credential|identity|anonymousIdentity)\\s*[:=]\\s*)(?:\"[^\"]*\"|'[^']*'|[^,;\\s}]+)")
 private val ssid=Regex("(?i)\\bssid\\s*[:=]\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,;)}]+))")
 private val row=Regex("^\\s*\\d+\\s+(.+?)\\s+(?:WPA2?|WPA3|WEP|OPEN|NONE|OWE|SAE)\\b",RegexOption.IGNORE_CASE)
 private val safe=setOf("KTX_WiFi","PublicWiFi Secure","PublicWiFi Free","Seoul_Secure","SEOUL_Secure","Seoul","KTX")
 private val connected=Regex("""(?i)(Wifi\s+is\s+connected\s+to\s+)["']([^"']*)["']""")
 private val headers=listOf("network id","networkid","ssid security","network id ssid","no networks","no saved networks","saved networks","network suggestions","suggestions:")
 private fun allowed(v:String)=safe.any{it.equals(v.trim().trim('"','\''),true)}
 private fun isHeader(s:String)=headers.any{s.trim().startsWith(it,true)}
 fun clean(input:String):String=input.lineSequence().joinToString("\n"){line->
  if(line.isBlank()||isHeader(line))return@joinToString line
  val sm=ssid.find(line)
  val sv=sm?.let{it.groupValues[1].ifBlank{it.groupValues[2]}.ifBlank{it.groupValues[3]}.trim().trim('"','\'')}
  val rv=row.find(line)?.groupValues?.get(1)?.trim()?.trim('"','\'')
  if((sv!=null&&!allowed(sv))||(rv!=null&&!allowed(rv)))return@joinToString "<MASKED_PRIVATE_NETWORK>"
  val safeLine=connected.replace(line){m->m.groupValues[1]+'"'+(if(allowed(m.groupValues[2]))m.groupValues[2] else "<MASKED_PRIVATE_NETWORK>")+'"'}
  safeLine.replace(mac,"<MASKED>").replace(bssid){it.groupValues[1]+"<MASKED>"}.replace(secret){it.groupValues[1]+"<MASKED>"}
 }
}
