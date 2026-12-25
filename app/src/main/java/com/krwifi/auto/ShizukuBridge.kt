package com.krwifi.auto
import android.content.ComponentName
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
  val grammar=Regex("""add-network\s+<ssid>\s+(?:open\|owe\|wpa2\|wpa3|wpa2)\s+\[?<passphrase>\]?""",RegexOption.IGNORE_CASE)
  if(!grammar.containsMatchIn(line))return "3C SKIP: add-network 인자 형식 미검증: "+LogRedactor.clean(line)
  val before=exec("cmd","wifi","list-networks")
  if(containsSsid(before,"KTX_WiFi"))return "3C SKIP: 기존 KTX_WiFi 저장본 존재(추가/삭제 모두 제외)"
  val add=exec("cmd","wifi","add-network","KTX_WiFi","wpa2",password)
  val after=exec("cmd","wifi","list-networks")
  val id=parseId(after,"KTX_WiFi")?.takeIf{candidate->before.lineSequence().none{networkId(it)==candidate}}
      ?:Regex("(?i)(?:network(?:\\s+id)?|id)\\s*[:=#]?\\s*(\\d+)").find(add)?.groupValues?.get(1)?.toIntOrNull()
  if(id!=null&&id>=0){track(id,"3C");return "3C add-network 결과="+add.take(240)+"; networkId="+id}
  return "3C ERROR: 추가 명령 후 networkId 차분 추출 실패; add="+add.take(240)+"; after="+LogRedactor.clean(after)
 }
 fun tofu():String {
  val result=try{runner?.probeTofu()?:"SKIP: UserService 미연결"}catch(e:Throwable){"TOFU REFLECTION ERROR: "+e.javaClass.name+": "+e.message}
  val id=Regex("TOFU REFLECTION RESULT:\\s*(-?\\d+)").find(result)?.groupValues?.get(1)?.toIntOrNull()
  if(id!=null&&id>=0)track(id,"3D") else if(result.contains("ERROR",true))log("3D 추적 제외: "+result) else log("3D networkId 음수/판독 불가: "+result)
  return LogRedactor.clean(result)
 }
 fun cleanup(){
  val ids=synchronized(this){createdNetworkIds.toList().also{createdNetworkIds.clear()}}
  if(ids.isEmpty()){log("Shizuku cleanup SKIP: 세션 생성 networkId 없음");return}
  ids.forEach{id->val result=exec("cmd","wifi","forget-network",id.toString());log("Shizuku cleanup networkId="+id+" result="+LogRedactor.clean(result))}
 }
 fun status():String=when{!alive()->"미감지";!permitted()->"권한필요";else->"연결"}
}
