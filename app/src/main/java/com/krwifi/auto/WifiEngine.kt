package com.krwifi.auto
import android.content.Context
import android.net.wifi.WifiEnterpriseConfig
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import java.security.KeyStore
import java.security.cert.X509Certificate
class WifiEngine(private val c:Context,private val log:(String)->Unit){
private fun roots():List<X509Certificate>{
 val names=listOf("DigiCert","GlobalSign","Sectigo","ISRG","GeoTrust","Entrust","Comodo","UserTrust","Google Trust","Starfield","Go Daddy","KISA","SignKorea","CrossCert")
 val out=mutableListOf<X509Certificate>()
 try{val ks=KeyStore.getInstance("AndroidCAStore");ks.load(null);val a=ks.aliases()
  while(a.hasMoreElements()&&out.size<15){val cert=ks.getCertificate(a.nextElement()) as? X509Certificate?:continue
   if(names.any{cert.subjectX500Principal.name.contains(it,true)}&&cert.notAfter.time>System.currentTimeMillis())out.add(cert)}
 }catch(e:Throwable){log("CA store error: ${e.javaClass.simpleName}: ${e.message}")}
 return out.distinctBy{it.subjectX500Principal.name}
}
fun sync(items:List<Profile>,selected:Set<String>,localDomains:Map<String,String> = emptyMap()):Int{
 try{
  val wm=c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
  val rm=try{wm.removeNetworkSuggestions(emptyList())}catch(e:Throwable){log("remove emptyList threw: ${e.message}");-1}
  log("removeNetworkSuggestions(emptyList)=$rm")
  if(rm!=WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS&&rm!=5)log("remove status not in accepted empty-list codes")
  val suggestions=ArrayList<WifiNetworkSuggestion>()
  items.filter{selected.contains(it.id)}.forEach{p->try{
   val b=WifiNetworkSuggestion.Builder().setSsid(p.ssid)
   when(p.authType){
    "WPA2_PSK"->{val pw=p.effectivePassword();if(p.tier!=2||pw.isNullOrBlank()){log("${p.ssid}: PSK absent; skipped");return@forEach};b.setWpa2Passphrase(pw)}
    "EAP_PEAP"->{
     val domain=localDomains[p.id]?.takeIf{it.isNotBlank()}?:p.domainSuffix
     val tierAllowed=p.tier==1||(p.tier==3&&!domain.isNullOrBlank())
     if(!tierAllowed||domain.isNullOrBlank()||p.identity.isNullOrBlank()||p.effectivePassword().isNullOrBlank()){
      log("${p.ssid}: EAP needs credentials and Tier1 verified domain or Tier3 local domain; skipped");return@forEach}
     val cfg=WifiEnterpriseConfig()
     cfg.setEapMethod(WifiEnterpriseConfig.Eap.PEAP);cfg.setPhase2Method(WifiEnterpriseConfig.Phase2.MSCHAPV2)
     cfg.setIdentity(p.identity);cfg.setPassword(p.effectivePassword());cfg.setDomainSuffixMatch(domain)
     val ca=roots();var fallback=false
     try{if(ca.isEmpty())throw IllegalArgumentException("no matching trusted CA");cfg.setCaCertificates(ca.toTypedArray())}
     catch(e:Throwable){fallback=true;val one=ca.firstOrNull();if(one==null){log("no CA found; EAP suggestion skipped");return@forEach}
      try{cfg.setCaCertificate(one)}catch(x:Throwable){log("single CA fallback failed: ${x.message}");return@forEach}}
     log("EAP ${p.ssid}: domain=$domain CA count=${ca.size} single fallback=$fallback")
     b.setWpa2EnterpriseConfig(cfg)
    }
    "OPEN"->{if(p.tier!=4)return@forEach}
   }
   suggestions.add(b.build())
  }catch(e:Throwable){log("${p.ssid} suggestion error: ${e.javaClass.simpleName}: ${e.message}")}}
  if(suggestions.isEmpty()){log("no eligible suggestions");return 0}
  val result=wm.addNetworkSuggestions(suggestions);log("addNetworkSuggestions=$result requested=${suggestions.size}")
  return if(result==WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS)suggestions.size else 0
 }catch(e:Throwable){log("Wi-Fi API failure: ${e.javaClass.simpleName}: ${e.message}");return 0}
}
}
