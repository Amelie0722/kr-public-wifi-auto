package com.krwifi.auto
import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowInsets
import android.widget.*
class MainActivity:Activity(){
private val prefs by lazy{getSharedPreferences("selection",0)}
private var profiles=listOf<Profile>();private val selected=mutableSetOf<String>();private var source="내장";private var version="";private var filter="전체"
private lateinit var root:LinearLayout;private lateinit var cards:LinearLayout;private lateinit var summary:TextView;private lateinit var console:TextView
private val logText=StringBuilder()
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
private fun render(){
cards.removeAllViews();val categories=mapOf("공공" to "public","교통" to "transit","지자체" to "municipal","카페·매장" to "brand","개방형" to "open")
profiles.filter{filter=="전체"||it.category==categories[filter]}.forEach{p->
val c=card();c.addView(label(p.ssid,16f));c.addView(label("${p.provider} · Tier ${p.tier} · ${p.authType}"))
val color=when(p.tier){1->0xff16a34a.toInt();2->0xff2563eb.toInt();3->0xffd97706.toInt();else->0xff64748b.toInt()}
c.addView(label("TIER ${p.tier} · ${p.verificationStatus}",12f,color))
if(p.tier<=2||p.tier==4){c.addView(CheckBox(this).apply{text=if(p.tier==4)"개방형 · 약관 동의 필요(좀비 주의)" else "자동연결 제안 사용";isChecked=selected.contains(p.id);setOnCheckedChangeListener{_,v->if(v)selected.add(p.id)else selected.remove(p.id);persist();updateCount()}})}
else{c.addView(label("ID: ${p.identity?:"미확인"}  PW: ${p.effectivePassword()?:"현장 확인 필요"}"))
c.addView(btn("ID/비번 복사"){val s="SSID: ${p.ssid}\nID: ${p.identity?:""}\nPW: ${p.effectivePassword()?:""}";(getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Wi-Fi",s))})
c.addView(btn("Wi-Fi 설정 열기"){startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))})}
cards.addView(c,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
}
}
private fun updateCount(){root.findViewWithTag<Button>("sync")?.text="선택 항목 자동연결 동기화 (${selected.size}개)"}
private fun requestSync(){if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES)!=PackageManager.PERMISSION_GRANTED){requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES),77);return}
persist();Thread{val n=WifiEngine(this,::log).sync(profiles,selected);log("sync result=$n")}.start()}
override fun onRequestPermissionsResult(r:Int,p:Array<out String>,g:IntArray){super.onRequestPermissionsResult(r,p,g);if(r==77&&g.firstOrNull()==PackageManager.PERMISSION_GRANTED)requestSync()else log("NEARBY_WIFI_DEVICES denied")}
private fun clearSuggestions(){try{val wm=getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager;val result=wm.removeNetworkSuggestions(emptyList());log("remove app suggestions status=$result")}catch(e:Throwable){log("remove failed: ${e.message}")}}
}
