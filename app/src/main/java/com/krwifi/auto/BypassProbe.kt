package com.krwifi.auto
import android.content.Context
import android.net.wifi.WifiEnterpriseConfig
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
class DomainProbe(context:Context,private val log:(String)->Unit) {
 private val app=context.applicationContext
 private val wifi=app.getSystemService(Context.WIFI_SERVICE) as WifiManager
 private var tracked:WifiNetworkSuggestion?=null
 fun add(raw:String):Int? {
  val domain=raw.trim().lowercase()
  if(domain.isBlank()){log("1B SKIP: 도메인 미입력");return null}
  if(domain.length>253 || !domain.matches(Regex("(?i)^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$"))){log("1B ERROR: 도메인 형식 오류");return null}
  return try {
   val engine=WifiEngine(app){}
   val loader=engine.javaClass.declaredMethods.firstOrNull{it.name=="roots"}?:throw NoSuchMethodException("WifiEngine.roots")
   loader.isAccessible=true
   @Suppress("UNCHECKED_CAST") val roots=loader.invoke(engine) as List<java.security.cert.X509Certificate>
   if(roots.isEmpty()){log("1B SKIP: 기존 CA 로더에서 CA를 찾지 못함");return null}
   val e=WifiEnterpriseConfig().apply{eapMethod=WifiEnterpriseConfig.Eap.PEAP;phase2Method=WifiEnterpriseConfig.Phase2.MSCHAPV2;identity="wifi";password="wifi";setDomainSuffixMatch(domain);setCaCertificates(roots.toTypedArray())}
   val s=WifiNetworkSuggestion.Builder().setSsid("PublicWiFi Secure").setWpa2EnterpriseConfig(e).build()
   tracked=s; val result=wifi.addNetworkSuggestions(listOf(s));log("1B addNetworkSuggestions=$result requested=1 domain=$domain CA=${roots.size}");result
  }catch(x:Throwable){log("1B ERROR: ${x.javaClass.name}: ${x.message}");null}
 }
 fun cleanup(){val s=tracked?:run{log("1B cleanup SKIP: session suggestion 없음");return};try{log("1B removeNetworkSuggestions=${wifi.removeNetworkSuggestions(listOf(s))}");tracked=null}catch(e:Throwable){log("1B cleanup ERROR: ${e.javaClass.name}: ${e.message}")}}
}