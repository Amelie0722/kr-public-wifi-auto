package com.krwifi.auto
import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.net.*
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class V1HomeActivity:Activity(){
 private val prefs by lazy{getSharedPreferences("selection",0)}
 private val selected=mutableSetOf<String>()
 private var profiles=listOf<Profile>()
 private var openExpanded=false
 private var skin=VenueSkinPresets.all.last()
 private lateinit var root:LinearLayout
 private lateinit var body:LinearLayout
 private lateinit var output:TextView
 private val log=StringBuilder()
 private val shizuku by lazy{ShizukuBridge{append(it)}}
 private fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
 private fun dark()=(resources.configuration.uiMode and 0x30)==0x20
 private fun txt(s:String,size:Float=14f,color:Int=if(dark())0xfff3f4f6.toInt() else 0xff111827.toInt())=TextView(this).apply{text=s;textSize=size;setTextColor(color)}
 private fun button(s:String,fn:()->Unit)=Button(this).apply{text=s;isAllCaps=false;setOnClickListener{fn()}}
 private fun card()=LinearLayout(this).apply{orientation=1;setPadding(dp(16),dp(14),dp(16),dp(14));background=GradientDrawable().apply{cornerRadius=dp(20).toFloat();setColor(if(dark())0xff1c222d.toInt() else Color.WHITE)}}
 override fun onCreate(b:Bundle?){super.onCreate(b);selected.addAll(prefs.getStringSet("selected",emptySet())?:emptySet());profiles=runCatching{val r=ProfileRepository(this).load(false).json.getJSONArray("profiles");(0 until r.length()).map{Profile.from(r.getJSONObject(it))}}.getOrDefault(emptyList());home()}
 private fun shell(title:String,sub:String?=null){
  root=LinearLayout(this).apply{orientation=1;setPadding(dp(20),dp(16),dp(20),0);setBackgroundColor(if(dark())0xff12161e.toInt() else 0xfff7f9fc.toInt())}
  root.addView(txt(title,24f).apply{setPadding(0,0,0,dp(4))});sub?.let{root.addView(txt(it,12f,0xff6b7280.toInt()))}
  body=LinearLayout(this).apply{orientation=1};val sc=ScrollView(this);sc.addView(body);root.addView(sc,LinearLayout.LayoutParams(-1,0,1f))
  val dock=GlassDockView(this);listOf("홈" to {home()},"목록" to {listing()},"설정" to {settings()}).forEach{(label,fn)->dock.addView(button(label,fn),LinearLayout.LayoutParams(0,dp(54),1f))}
  val bottom=LinearLayout(this).apply{setPadding(0,0,0,dp(16));addView(dock,LinearLayout.LayoutParams(-1,dp(60)))}
  root.addView(bottom);setContentView(root)
 }
 private fun home(){
  val at=HomeAtmosphereResolver.resolve(this);shell("공공와이파이","주변 공공 Wi-Fi 연결 상태")
  root.background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(at.top,at.bottom))
  body.addView(card().apply{addView(txt("자동연결 대기",14f,0xff2563eb.toInt()));addView(txt("확인된 네트워크만 기존 엔진으로 연결합니다.",12f,0xff64748b.toInt()))})
  val connect=button("연결 확인"){Toast.makeText(this,"목록에서 선택한 네트워크를 기존 엔진으로 동기화합니다.",Toast.LENGTH_LONG).show();listing()}
  body.addView(connect,LinearLayout.LayoutParams(-1,dp(58)))
  body.addView(txt("장소 분위기",12f,0xff64748b.toInt()))
  listOf("KTX","지하철","카페","공항").forEach{v->body.addView(button(v){skin=VenueSkinPresets.all.firstOrNull{it.label==v}?:VenueSkinPresets.all.last();home()})}
  body.addView(HorizonSkinView(this).apply{atmosphere=at;preset=skin},LinearLayout.LayoutParams(-1,dp(240)))
 }
 private fun listing(){
  shell("와이파이 목록","전국 공공장소와 열차에서 안심하고 쓸 수 있어요")
  fun group(title:String,items:List<Profile>,mode:Int){if(items.isEmpty())return;body.addView(txt(title,17f));items.forEach{p->body.addView(card().apply{addView(txt(p.displayName.ifBlank{p.ssid},15f));addView(txt(p.provider,12f,0xff6b7280.toInt()));addView(button(when(mode){0->"자동연결";1->"복사하기";else->"개방형 · 보안 주의"}){if(mode==0){selected.add(p.id);prefs.edit().putStringSet("selected",selected).apply();Toast.makeText(this@V1HomeActivity,"선택 저장 완료. 기존 동기화 화면에서 실행하세요.",Toast.LENGTH_SHORT).show()}else if(mode==1){val v="SSID: ${p.ssid}\nID: ${p.identity.orEmpty()}\nPW: ${p.effectivePassword().orEmpty()}";(getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Wi-Fi",v));Toast.makeText(this@V1HomeActivity,"복사했습니다.",Toast.LENGTH_SHORT).show()}else Toast.makeText(this@V1HomeActivity,"개방형 네트워크는 자동 연결하지 마세요.",Toast.LENGTH_LONG).show()})})}}
  group("바로 자동연결되는 곳",profiles.filter{it.tier<=2},0);group("비밀번호 복사해서 쓰는 곳",profiles.filter{it.tier==3},1)
  body.addView(button("비밀번호 없는 열린 와이파이 · 목록 보기"){openExpanded=!openExpanded;listing()})
  if(openExpanded)group("보안에 주의가 필요해요 · 기본 꺼짐",profiles.filter{it.tier==4},2)
 }
 private fun settings(){
  shell("설정")
  listOf("자동연결 활성화","절전 호흡 모션 (A+C)","시간대·위치 동적 스킨","상표 안전 모드 (배포용, 기본 ON)").forEach{t->body.addView(card().apply{addView(txt(t));addView(Switch(this@V1HomeActivity).apply{isChecked=getSharedPreferences("ui",0).getBoolean(t,true);setOnCheckedChangeListener{_,v->getSharedPreferences("ui",0).edit().putBoolean(t,v).apply()}})})}
  body.addView(card().apply{addView(txt("스킨 11종 · 주야간 미리보기",16f));VenueSkinPresets.all.forEach{p->addView(button(p.title){skin=p;home()})}})
  body.addView(button("개발자 · 고급 옵션"){startActivity(Intent(this@V1HomeActivity,MainActivity::class.java))})
  body.addView(button("권한·BSSID·GPS 1회 스냅샷 복사"){snapshot()})
  body.addView(txt("앱 버전 1.0",12f,0xff6b7280.toInt()))
 }
 private fun append(s:String){runOnUiThread{log.append(s).append('\n');if(::output.isInitialized)output.text=LogRedactor.clean(log.toString())}}
 private fun snapshot(){
  val fine=checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
  val coarse=checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
  if(!fine&&!coarse){requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION),812);return}
  Thread{
   val b=StringBuilder("READ ONLY SNAPSHOT\n");val lm=getSystemService(LOCATION_SERVICE) as LocationManager
   b.append("LOCATION_PERMISSION=").append(if(fine)"정밀" else "대략적").append(" SERVICE=").append(runCatching{lm.isProviderEnabled(LocationManager.GPS_PROVIDER)||lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)}.getOrDefault(false)).append('\n')
   try{val cm=getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager;val latch=CountDownLatch(1);var info="unavailable";val cb=object:ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO){override fun onCapabilitiesChanged(n:Network,c:NetworkCapabilities){val w=c.transportInfo as? android.net.wifi.WifiInfo;info=w?.let{"SSID=${it.ssid} BSSID=${it.bssid}"}?:"unavailable";latch.countDown()}};cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),cb);latch.await(1,TimeUnit.SECONDS);runCatching{cm.unregisterNetworkCallback(cb)};b.append("NETWORK_CALLBACK=").append(info).append('\n')}catch(e:Throwable){b.append("NETWORK_CALLBACK_ERROR=").append(e.javaClass.simpleName).append('\n')}
   try{(getSystemService(WIFI_SERVICE) as WifiManager).scanResults.take(10).forEachIndexed{i,r->b.append("AP").append(i+1).append(" SSID=").append(r.SSID).append(" BSSID=").append(r.BSSID?.take(10)).append(" RSSI=").append(r.level).append(" SECURITY=").append(r.capabilities).append('\n')}}catch(e:Throwable){b.append("SCAN_ERROR=").append(e.javaClass.simpleName).append('\n')}
   b.append("SHIZUKU=").append(if(shizuku.permitted())shizuku.exec("cmd","wifi","status") else "inactive").append('\n')
   val loc=runCatching{listOf(LocationManager.GPS_PROVIDER,LocationManager.NETWORK_PROVIDER).firstNotNullOfOrNull{lm.getLastKnownLocation(it)}}.getOrNull()
   if(loc!=null)b.append("LOCATION lat=").append("%.4f".format(java.util.Locale.US,loc.latitude)).append(" lon=").append("%.4f".format(java.util.Locale.US,loc.longitude)).append(" accuracy_m=").append(loc.accuracy).append(" delay_ms=").append((System.currentTimeMillis()-loc.time).coerceAtLeast(0))
   val safe=LogRedactor.clean(b.toString())
   runOnUiThread{(getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Masked snapshot",safe));Toast.makeText(this,"마스킹된 스냅샷을 복사했습니다.",Toast.LENGTH_LONG).show();append(safe)}
  }.start()
 }
}