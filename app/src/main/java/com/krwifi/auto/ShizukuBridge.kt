package com.krwifi.auto
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
class ShizukuBridge(private val log:(String)->Unit) {
 @Volatile private var runner:IShellRunner?=null
 @Volatile private var bound=false
 val createdNetworkIds=linkedSetOf<Int>()
 private val connection=object:ServiceConnection {
  override fun onServiceConnected(n:ComponentName?,b:IBinder?){runner=IShellRunner.Stub.asInterface(b);log("Shizuku UserService 연결")}
  override fun onServiceDisconnected(n:ComponentName?){runner=null;bound=false;log("Shizuku UserService 해제")}
 }
 private val args by lazy { Shizuku.UserServiceArgs(ComponentName("com.krwifi.auto",ShellRunnerService::class.java.name)).daemon(false).processNameSuffix("shellrunner").debuggable(false).version(1) }
 fun alive():Boolean=try{Shizuku.pingBinder()}catch(_:Throwable){false}
 fun permitted():Boolean=try{alive()&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED}catch(_:Throwable){false}
 fun request(){if(alive())Shizuku.requestPermission(4301) else log("Shizuku 미감지: Shizuku를 먼저 시작하세요")}
 fun connect():Boolean {if(!permitted())return false;if(!bound)try{bound=true;Shizuku.bindUserService(args,connection)}catch(e:Throwable){bound=false;log("bind ERROR: "+e.javaClass.simpleName+": "+e.message)};return bound}
 fun exec(vararg argv:String):String {return try{LogRedactor.clean(runner?.exec(argv,8000L)?: "SKIP: UserService 미연결")}catch(e:Throwable){"SHELL ERROR: "+e.javaClass.name+": "+e.message}}
 fun tofu():String {return try{LogRedactor.clean(runner?.probeTofu()?: "SKIP: UserService 미연결")}catch(e:Throwable){"TOFU ERROR: "+e.javaClass.name+": "+e.message}}
 fun cleanup(){createdNetworkIds.toList().forEach{id->log("remove networkId="+id+": "+exec("cmd","wifi","remove-network",id.toString()))};createdNetworkIds.clear()}
 fun status():String=when{!alive()->"미감지";!permitted()->"권한필요";else->"연결"}
}