package com.krwifi.auto
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.WindowInsets
import android.widget.*
class MainActivity:Activity(){
 private val prefs by lazy{getSharedPreferences("selection",0)}
 private val domainPrefs by lazy{getSharedPreferences("local_domains",0)}
 private var profiles=listOf<Profile>();private val selected=mutableSetOf<String>();private var source="내장";private var version="";private var filter="전체"
 private lateinit var root:LinearLayout;private lateinit var cards:LinearLayout;private lateinit var summary:TextView;private lateinit var console:TextView
 private val logText=StringBuilder()
 private val domainProbe by lazy{DomainProbe(this,::log)}
 private val shizuku by lazy{ShizukuBridge(::log)}
 private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
 private fun log(s:String){runOnUiThread{logText.append(s).append('\n');if(::console.isInitialized)console.text=logText.toString();android.util.Log.i("WifiAuto",s)}}
 private fun label(s:String,size:Float=14f,color:Int=0xff0f172a.toInt())=TextView(this).apply{text=s;textSize=size;setTextColor(color)}
 private fun card()=LinearLayout(this).apply{orientation=1;setPadding(dp(14),dp(12),dp(14),dp(12));background=GradientDrawable().apply{setColor(Color.WHITE);setStroke(dp(1),0xffe2e8f0.toInt());cornerRadius=dp(14).toFloat()}}
 private fun btn(s:String,fn:()->Unit)=Button(this).apply{text=s;setOnClickListener{try{fn()}catch(e:Throwable){log("UI error: ${e.message}")}}}
 override fun onCreate(b:Bundle?){super.onCreate(b);selected.addAll(prefs.getStringSet("selected",emptySet())?:emptySet());buildUi();load(false);Scheduler.schedule(this)}
 private fun buildUi(){
  root=LinearLayout(this).apply{orientation=1;setBackgroundColor(0xfff8fafc.toInt());setPadding(dp(12),dp(8),dp(12),dp(8))}
  root.setOnApplyWindowInsetsListener{v,ins->val bars=ins.getInsets(WindowInsets.Type.systemBars());v.setPadding(dp(12),bars.top+dp(8),dp(12),bars.bottom+dp(8));ins}
  val scroll=ScrollView(this);val body=LinearLayout(this).apply{orientation=1}
  summary=label("DB 로딩 중");body.addView(card().apply{addView(label("공공 Wi-Fi 자동연결",20f));addView(summary);addView(btn("원격 DB 새로고침"){load(true)})})
  val chips=LinearLayout(this);listOf("전체","공공","교통","지자체","카페·매장","개방형").forEach{x->chips.addView(btn(x){filter=x;render()})};body.addView(chips)
  cards=LinearLayout(this).apply{orientation=1};body.addView(cards)
  val logCard=card().apply{setBackgroundColor(0xff0f172a.toInt());addView(label("실시간 판독 로그",13f,Color.WHITE));console=label("",11f,Color.WHITE);addView(console);addView(btn("로그 복사"){val cm=getSystemService(CLIPBOARD_SERVICE) as ClipboardManager;cm.setPrimaryClip(ClipData.newPlainText("Wi-Fi log",logText.toString()))})};body.addView(logCard)
  body.addView(card().apply{addView(label("비루팅 우회 통합 검증",16f));addView(btn("원클릭 일괄 실행"){runBatch()});addView(btn("1A 도메인 채집"){collectDomain()});addView(btn("1B 도메인 Tier 1 등록"){registerDomain()});addView(btn("2A 접근성 Dry-Run"){AccessibilityProbe.arm("dry","KTX_WiFi","wifi","",::log);startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))});addView(btn("2B 실전: KTX_WiFi"){armAccessibility("KTX_WiFi")});addView(btn("2B 실전: PublicWiFi Secure"){armAccessibility("PublicWiFi Secure")});addView(btn("3 Shizuku 권한/재실행"){if(shizuku.permitted())runBatch() else shizuku.request()});addView(btn("3 백업 명령 복사"){copyBackup()});addView(btn("접근성 설정 열기"){startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))});addView(btn("전체 정리 + 로그 복사"){cleanupAll()})})
  scroll.addView(body);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
  root.addView(LinearLayout(this).apply{orientation=1;addView(btn("선택 항목 자동연결 동기화 (0개)"){requestSync()}.apply{tag="sync"});addView(btn("전체 제안 해제"){clearSuggestions()})})
  setContentView(root)
 }
 private fun load(force:Boolean){Thread{try{
  val r=ProfileRepository(this).load(force);val a=r.json.getJSONArray("profiles");val all=ArrayList<Profile>();for(i in 0 until a.length())all.add(Profile.from(a.getJSONObject(i)))
  runOnUiThread{profiles=all;source=r.source;version=r.json.optString("version");all.filter{it.defaultEnabled&&it.tier<=2}.forEach{selected.add(it.id)};persist();render()
   val month=java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Seoul")).monthValue.toString().padStart(2,'0')
   summary.text="DB $version · $source · 선택 ${selected.size}개 · KTX wifi$month";log("DB source=$source; profiles=${all.size}")}
 }catch(e:Throwable){log("DB load failed: ${e.message}")}}.start()}
 private fun persist(){prefs.edit().putStringSet("selected",selected.toSet()).apply()}
 private fun localDomains():Map<String,String>{val all=domainPrefs.all;return all.mapNotNull{(k,v)->(v as? String)?.takeIf{it.isNotBlank()}?.let{k to it}}.toMap()}
 private fun editDomain(p:Profile){
  val input=EditText(this).apply{inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI;setSingleLine(true);setText(domainPrefs.getString(p.id,"")?:"");hint="예: wifisecure.kr"}
  AlertDialog.Builder(this).setTitle("${p.ssid} · 서버 도메인").setMessage("현장 AP의 인증서 SAN/CN과 일치하는 도메인만 입력하세요. 임의 도메인은 접속 실패 또는 보안 위험을 일으킬 수 있습니다.").setView(input)
   .setPositiveButton("저장"){_,_->val d=input.text.toString().trim().lowercase()
    val valid=d.length in 1..253&&d.matches(Regex("(?i)^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$"))
    if(valid){domainPrefs.edit().putString(p.id,d).apply();log("${p.ssid}: local domain saved=$d");render()}else{log("invalid domain input");Toast.makeText(this,"유효한 도메인 형식이 아닙니다.",Toast.LENGTH_LONG).show()}
   }.setNegativeButton("취소",null).show()
 }
 private fun render(){
  cards.removeAllViews();val categories=mapOf("공공" to "public","교통" to "transit","지자체" to "municipal","카페·매장" to "brand","개방형" to "open")
  profiles.filter{filter=="전체"||it.category==categories[filter]}.forEach{p->
   val c=card();c.addView(label(p.ssid,16f));c.addView(label("${p.provider} · Tier ${p.tier} · ${p.authType}"))
   val color=when(p.tier){1->0xff16a34a.toInt();2->0xff2563eb.toInt();3->0xffd97706.toInt();else->0xff64748b.toInt()}
   c.addView(label("TIER ${p.tier} · ${p.verificationStatus}",12f,color))
   if(p.tier<=2||p.tier==4){c.addView(CheckBox(this).apply{text=if(p.tier==4)"개방형 · 약관 동의 필요(좀비 주의)" else "자동연결 제안 사용";isChecked=selected.contains(p.id);setOnCheckedChangeListener{_,v->if(v)selected.add(p.id)else selected.remove(p.id);persist();updateCount()}})}
   else{
    c.addView(CheckBox(this).apply{text="로컬 도메인 기반 EAP 실험 등록";isChecked=selected.contains(p.id);setOnCheckedChangeListener{_,v->if(v)selected.add(p.id)else selected.remove(p.id);persist();updateCount()}})
    val domain=domainPrefs.getString(p.id,null)?:p.domainSuffix?: "미입력"
    c.addView(label("ID: ${p.identity?:"미확인"}  PW: ${p.effectivePassword()?:"현장 확인 필요"}  도메인: $domain",12f))
    c.addView(btn("도메인 직접 입력"){editDomain(p)})
    c.addView(btn("ID/비번 복사"){val s="SSID: ${p.ssid}\\nID: ${p.identity?:""}\\nPW: ${p.effectivePassword()?:""}";(getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Wi-Fi",s))})
    c.addView(btn("Wi-Fi 설정 열기"){startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))})
   }
   cards.addView(c,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
  }
  updateCount()
 }
 private fun updateCount(){root.findViewWithTag<Button>("sync")?.text="선택 항목 자동연결 동기화 (${selected.size}개)"}
 private fun requestSync(){if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES)!=PackageManager.PERMISSION_GRANTED){requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES),77);return}
  persist();val domains=localDomains();Thread{val n=WifiEngine(this,::log).sync(profiles,selected,domains);log("sync result=$n")}.start()}
 override fun onRequestPermissionsResult(r:Int,p:Array<out String>,g:IntArray){super.onRequestPermissionsResult(r,p,g);if(r==77&&g.firstOrNull()==PackageManager.PERMISSION_GRANTED)requestSync()}
 private fun collectDomain(){(getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Wi-Fi","ID: wifi\\nPW: wifi"));startActivity(Intent(Settings.ACTION_WIFI_SETTINGS));Toast.makeText(this,"TOFU 팝업에서 도메인을 확인하세요.",Toast.LENGTH_LONG).show()}
 private fun registerDomain(){val e=EditText(this).apply{hint="현장 TOFU 팝업에서 본 도메인 입력"};AlertDialog.Builder(this).setTitle("서버 도메인").setView(e).setPositiveButton("등록"){_,_->domainProbe.add(e.text.toString())}.setNegativeButton("취소",null).show()}
 private fun armAccessibility(target:String){
  val p=profiles.firstOrNull{it.ssid.equals(target,true)}
  val id=if(target=="PublicWiFi Secure")p?.identity?: "wifi" else "wifi"
  val pw=p?.effectivePassword()?:if(target=="PublicWiFi Secure")"wifi" else ""
  if(pw.isBlank()){log("2B 무장 거부: "+target+" effectivePassword 미확인");return}
  AccessibilityProbe.arm("live",target,id,pw,::log)
  startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
 }
 private fun copyBackup(){val v="cmd wifi help; cmd wifi status; cmd wifi list-networks; cmd wifi list-suggestions; dumpsys wifi";(getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("cmd wifi",v))}
 private fun runBatch(){
  log("ENV model="+Build.MODEL+" release="+Build.VERSION.RELEASE+" sdk="+Build.VERSION.SDK_INT+" shizuku="+shizuku.status())
  if(!shizuku.alive()||!shizuku.permitted()){log("Shizuku 연결/권한 필요");shizuku.request();return}
  if(shizuku.connect())Thread{
   Thread.sleep(1000)
   val help=shizuku.exec("cmd","wifi","help")
   log("3A cmd wifi help: "+LogRedactor.clean(help))
   log("3B status: "+shizuku.exec("cmd","wifi","status"))
   val networks=shizuku.exec("cmd","wifi","list-networks")
   log("3B networks: "+LogRedactor.clean(networks))
   log("3B suggestions: "+shizuku.exec("cmd","wifi","list-suggestions"))
   if(shizuku.containsSsid(networks,"KTX_WiFi"))log("3C SKIP: 기존 KTX_WiFi 저장본 존재(추가/삭제 모두 SKIP)")
   else{
    val ktx=profiles.firstOrNull{it.ssid.equals("KTX_WiFi",true)}
    val pw=ktx?.effectivePassword()
    if(pw.isNullOrBlank())log("3C SKIP: KTX_WiFi Profile/effectivePassword 미확인")
    else log(shizuku.addKtxNetwork(help,pw))
   }
   if(shizuku.containsSsid(networks,"PublicWiFi Secure"))log("3D SKIP: 기존 PublicWiFi Secure 저장본 존재(추가/삭제 모두 SKIP)")
   else log("3D reflection: "+shizuku.tofu())
   shizuku.exec("dumpsys","wifi").lineSequence().filter{(it.contains("PublicWiFi Secure",true)||it.contains("Seoul_Secure",true))&&listOf("Domain","AltSubjectMatch","EapMethod","Phase2").any{k->it.contains(k,true)}}.take(30).forEach{log("1C "+LogRedactor.clean(it))}
  }.start()
 }
 private fun cleanupAll(){AccessibilityProbe.disarm("cleanup");domainProbe.cleanup();shizuku.cleanup();val receipt=LogRedactor.clean(logText.toString());(getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Bypass receipt",receipt));Toast.makeText(this,"마스킹 로그 복사 완료",Toast.LENGTH_LONG).show()}
 private fun clearSuggestions(){try{val wm=getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager;val result=wm.removeNetworkSuggestions(emptyList());log("remove app suggestions status=$result")}catch(e:Throwable){log("remove failed: ${e.message}")}}
}
