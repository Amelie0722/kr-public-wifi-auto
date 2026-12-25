package com.krwifi.auto
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiEnterpriseConfig
import android.os.IBinder
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
class ShellRunnerService:IShellRunner.Stub() {
 override fun exec(argv:Array<out String>,timeoutMs:Long):String {
  if(argv.isEmpty()||argv[0] !in setOf("cmd","dumpsys"))return "DENIED"
  val p=try{ProcessBuilder(argv.toList()).start()}catch(e:Throwable){return "EXEC ERROR: "+e.javaClass.name+": "+e.message}
  val out=ByteArrayOutputStream();val err=ByteArrayOutputStream()
  val a=Thread{p.inputStream.use{it.copyTo(out)}}.apply{start()}
  val b=Thread{p.errorStream.use{it.copyTo(err)}}.apply{start()}
  val done=try{p.waitFor(timeoutMs.coerceIn(250,8000),TimeUnit.MILLISECONDS)}catch(_:InterruptedException){false}
  if(!done){p.destroyForcibly();return "TIMEOUT after 8000ms"}
  a.join(500);b.join(500)
  return "EXIT="+p.exitValue()+"\nSTDOUT:\n"+out.toString("UTF-8")+"\nSTDERR:\n"+err.toString("UTF-8")
 }
 override fun probeTofu():String {
  var signatures="unavailable"
  return try {
   val binder=Class.forName("android.os.ServiceManager").getDeclaredMethod("getService",String::class.java).invoke(null,"wifi") as? IBinder?:throw IllegalStateException("wifi binder null")
   val stub=Class.forName("android.net.wifi.IWifiManager\$Stub")
   val wifi=stub.getMethod("asInterface",IBinder::class.java).invoke(null,binder)
   val config=WifiConfiguration().apply {
    SSID="\"PublicWiFi Secure\"";allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_EAP);allowedKeyManagement.set(WifiConfiguration.KeyMgmt.IEEE8021X)
    enterpriseConfig=WifiEnterpriseConfig().apply{eapMethod=WifiEnterpriseConfig.Eap.PEAP;phase2Method=WifiEnterpriseConfig.Phase2.MSCHAPV2;identity="wifi";password="wifi";enableTrustOnFirstUse(true)}
   }
   val methods=wifi.javaClass.declaredMethods.filter{it.name=="addOrUpdateNetwork"}
   signatures=methods.joinToString(" || "){it.toGenericString()}
   val m=methods.firstOrNull{it.parameterTypes.firstOrNull()==WifiConfiguration::class.java&&it.parameterTypes.any{t->t==String::class.java}}?:throw NoSuchMethodException("addOrUpdateNetwork overload missing")
   val args=m.parameterTypes.mapIndexed{i,t->when{i==0->config;t==String::class.java->"com.android.shell";t==Int::class.javaPrimitiveType->0;t==Long::class.javaPrimitiveType->0L;t==Boolean::class.javaPrimitiveType->false;t==Float::class.javaPrimitiveType->0f;t==Double::class.javaPrimitiveType->0.0;t==Short::class.javaPrimitiveType->0.toShort();t==Byte::class.javaPrimitiveType->0.toByte();t==Char::class.javaPrimitiveType->0.toChar();else->null}}.toTypedArray()
   val result=m.invoke(wifi,*args) as? Int?:throw IllegalStateException("addOrUpdateNetwork returned non-Int")
   "TOFU REFLECTION RESULT: "+result+"; signatures="+signatures
  }catch(e:Throwable){val x=(e as? java.lang.reflect.InvocationTargetException)?.targetException?:e;"TOFU REFLECTION ERROR: "+x.javaClass.name+": "+x.message+"; signatures="+signatures}
 }
}
