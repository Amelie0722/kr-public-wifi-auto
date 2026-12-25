package com.krwifi.auto
import android.content.ComponentName
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiEnterpriseConfig
import android.os.IBinder
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
class ShizukuBridge(private val log:(String)->Unit) {
 @Volatile private var runner:IShellRunner?=null
 @Volatile private var bound=false
 private val createdNetworkIds=linkedSetOf<Int>()
 private val connection=object:ServiceConnection {
  override fun onServiceConnected(n:ComponentName?,b:IBinder?){runner=IShellRunner.Stub.asInterface(b);log("Shizuku UserService 연결")}
  override fun onServiceDisconnected(n:ComponentName?){runner=null;bound=false;log("Shizuku UserService 해제")}
 }
 private val args by lazy { Shizuku.UserServiceArgs(ComponentName("com.krwifi.auto",ShellRunnerService::class.java.name)).daemon(false).processNameSuffix("shellrunner").debuggable(false).version(2) }
 fun alive():Boolean=try{Shizuku.pingBinder()}catch(_:Throwable){false}
 fun permitted():Boolean=try{alive()&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED}catch(_:Throwable){false}
 fun request(){if(alive())Shizuku.requestPermission(4301) else log("Shizuku 미감지: Shizuku를 먼저 시작하세요")}
 fun connect():Boolean {if(!permitted())return false;if(!bound)try{bound=true;Shizuku.bindUserService(args,connection)}catch(e:Throwable){bound=false;log("bind ERROR: "+e.javaClass.name+": "+e.message)};return bound}
 fun exec(vararg argv:String):String=try{LogRedactor.clean(runner?.exec(argv,8000L)?:"SKIP: UserService 미연결")}catch(e:Throwable){"SHELL ERROR: "+e.javaClass.name+": "+e.message}
 private fun networkId(line:String):Int?=Regex("^\\s*(\\d+)\\b").find(line)?.groupValues?.get(1)?.toIntOrNull()
 fun containsSsid(output:String,ssid:String):Boolean=output.lineSequence().any{networkId(it)!=null&&it.contains(ssid,true)}
 private fun parseId(output:String,ssid:String):Int?=output.lineSequence().firstNotNullOfOrNull{if(it.contains(ssid,true))networkId(it) else null}
 @Synchronized private fun track(id:Int,source:String){if(id>=0){createdNetworkIds.add(id);log(source+" session networkId tracked="+id)}else log(source+" networkId invalid="+id+"; not tracked")}
 fun addKtxNetwork(help:String,password:String):String {
  if(password.isBlank())return "3C SKIP: effectivePassword 비어 있음"
  val line=help.lineSequence().firstOrNull{it.contains("add-network",true)}?:return "3C SKIP: cmd wifi help에 add-network 없음"
  if(!Regex("""\bwpa2\b""",RegexOption.IGNORE_CASE).containsMatchIn(line))return "3C SKIP: add-network 도움말에 wpa2 미확인: "+LogRedactor.clean(line)
  val before=exec("cmd","wifi","list-networks")
  if(containsSsid(before,"KTX_WiFi"))return "3C SKIP: 기존 KTX_WiFi 저장본 존재(추가/삭제 모두 제외)"
  val add=exec("cmd","wifi","add-network","KTX_WiFi","wpa2",password)
  val after=exec("cmd","wifi","list-networks")
  val beforeIds=before.lineSequence().mapNotNull(::networkId).toSet()
  val id=parseId(after,"KTX_WiFi")?.takeIf{candidate->candidate !in beforeIds}
  if(id!=null&&id>=0){track(id,"3C");return "3C add-network 결과="+add.take(240)+"; networkId="+id}
  return "3C ERROR: 추가 명령 후 networkId 차분 추출 실패; add="+add.take(240)+"; after="+LogRedactor.clean(after)
 }
 fun ready():Boolean=runner!=null
 fun tofu():String {
  val remote=try{runner?.probeTofu()?:"SKIP: UserService 미연결"}catch(e:Throwable){"TOFU REMOTE ERROR: "+e.javaClass.name+": "+e.message}
  val remoteId=Regex("TOFU REFLECTION RESULT:\\s*(-?\\d+)").find(remote)?.groupValues?.get(1)?.toIntOrNull()
  if(remoteId!=null&&remoteId>=0){track(remoteId,"3D-remote");return LogRedactor.clean(remote)}
  val fallback=if(alive())probeTofuInApp() else "TOFU APP FALLBACK SKIP: Shizuku binder unavailable"
  val appId=Regex("TOFU APP RESULT:\\s*(-?\\d+)").find(fallback)?.groupValues?.get(1)?.toIntOrNull()
  if(appId!=null&&appId>=0)track(appId,"3D-app") else log("3D 추적 제외: remote="+remote+"; app="+fallback)
  return LogRedactor.clean(remote+"\n"+fallback)
 }
 private fun probeTofuInApp():String {
  var signatures="unavailable"
  return try{
   val binder=Class.forName("android.os.ServiceManager").getDeclaredMethod("getService",String::class.java).invoke(null,"wifi") as? IBinder?:throw IllegalStateException("wifi binder null")
   val wrapper=Class.forName("rikka.shizuku.ShizukuBinderWrapper").getConstructor(IBinder::class.java).newInstance(binder) as IBinder
   val stub=Class.forName("android.net.wifi.IWifiManager\$Stub")
   val wifi=stub.getMethod("asInterface",IBinder::class.java).invoke(null,wrapper)
   val config=WifiConfiguration().apply{SSID="\"PublicWiFi Secure\"";allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_EAP);allowedKeyManagement.set(WifiConfiguration.KeyMgmt.IEEE8021X);enterpriseConfig=WifiEnterpriseConfig().apply{eapMethod=WifiEnterpriseConfig.Eap.PEAP;phase2Method=WifiEnterpriseConfig.Phase2.MSCHAPV2;identity="wifi";password="wifi";enableTrustOnFirstUse(true)}}
   val methods=wifi.javaClass.declaredMethods.filter{it.name=="addOrUpdateNetwork"}
   signatures=methods.joinToString(" || "){it.toGenericString()}
   val m=methods.firstOrNull{it.parameterTypes.firstOrNull()==WifiConfiguration::class.java&&it.parameterTypes.any{t->t==String::class.java}}?:throw NoSuchMethodException("addOrUpdateNetwork overload missing")
   val args=m.parameterTypes.mapIndexed{i,t->when{i==0->config;t==String::class.java->"com.android.shell";t==Int::class.javaPrimitiveType->0;t==Long::class.javaPrimitiveType->0L;t==Boolean::class.javaPrimitiveType->false;t==Float::class.javaPrimitiveType->0f;t==Double::class.javaPrimitiveType->0.0;t==Short::class.javaPrimitiveType->0.toShort();t==Byte::class.javaPrimitiveType->0.toByte();t==Char::class.javaPrimitiveType->'\\u0000';else->null}}.toTypedArray()
   val result=m.invoke(wifi,*args) as? Int?:throw IllegalStateException("non-Int result")
   "TOFU APP RESULT: "+result+"; signatures="+signatures
  }catch(e:Throwable){val x=(e as? java.lang.reflect.InvocationTargetException)?.targetException?:e;"TOFU APP ERROR: "+x.javaClass.name+": "+x.message+"; signatures="+signatures}
 }
 fun domainClues():String {
  val raw=exec("dumpsys","wifi")
  val targets=setOf("SEOUL_Secure","PublicWiFi Secure")
  val keys=listOf("SSID","EapMethod","Phase2","DomainSuffixMatch","AltSubjectMatch","CaPath","CaCertificate","TrustOnFirstUse","ServerCertificate")
  var active=false
  val lines=raw.lineSequence().filter{line->
   if(Regex("""(?i)WifiConfiguration|Network\s*\{""").containsMatchIn(line))active=false
   val match=Regex("""(?i)SSID\s*[:=]\s*["']?([^"',}]+)""").find(line)
   if(match!=null)active=targets.any{it.equals(match.groupValues[1].trim(),true)}
   active&&keys.any{line.contains(it,true)}&&!Regex("""(?i)(password|identity|anonymousIdentity|mac|bssid|preSharedKey)""").containsMatchIn(line)
  }.map{LogRedactor.clean(it)}.take(60).toList()
  return "1C domain clues:\n"+lines.joinToString("\n")
 }
 fun cleanup(){
  val ids=synchronized(this){createdNetworkIds.toList().also{createdNetworkIds.clear()}}
  if(ids.isEmpty()){log("Shizuku cleanup SKIP: 세션 생성 networkId 없음");return}
  ids.forEach{id->val result=exec("cmd","wifi","forget-network",id.toString());log("Shizuku cleanup networkId="+id+" result="+LogRedactor.clean(result))}
 }
 fun status():String=when{!alive()->"미감지";!permitted()->"권한필요";else->"연결"}
}
