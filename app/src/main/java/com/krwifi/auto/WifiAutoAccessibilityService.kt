package com.krwifi.auto
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
object AccessibilityProbe {
 @Volatile var armed=false
 @Volatile var mode="dry"
 @Volatile var target="KTX_WiFi"
 @Volatile var identity="wifi"
 @Volatile var password=""
 @Volatile var sink:((String)->Unit)?=null
 @Volatile var stage=0
 private val h=Handler(Looper.getMainLooper())
 fun arm(m:String,t:String,id:String,pw:String,log:(String)->Unit){
  disarm("re-arm");mode=m;target=t;identity=id;password=pw;sink=log;stage=0;armed=true
  h.postDelayed({disarm("45초 TTL 만료")},45000)
  log("접근성 무장 mode="+m+" target="+t+" TTL=45s")
 }
 fun disarm(reason:String){
  val old=sink
  armed=false;stage=0;password="";identity="";h.removeCallbacksAndMessages(null)
  old?.invoke("접근성 disarm: "+reason);sink=null
 }
 fun log(s:String){sink?.invoke(LogRedactor.clean(s))}
}
class WifiAutoAccessibilityService:AccessibilityService() {
 override fun onServiceConnected(){
  serviceInfo=AccessibilityServiceInfo().apply{
   eventTypes=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
   feedbackType=AccessibilityServiceInfo.FEEDBACK_GENERIC;packageNames=arrayOf("com.android.settings")
   flags=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;notificationTimeout=150
  }
  AccessibilityProbe.log("접근성 연결: Settings 전용")
 }
 override fun onAccessibilityEvent(event:AccessibilityEvent?){
  if(!AccessibilityProbe.armed||event?.packageName?.toString()!="com.android.settings")return
  val root=rootInActiveWindow?:return
  if(AccessibilityProbe.mode=="dry"){dump(root,"2A Dry-Run");AccessibilityProbe.disarm("dump 완료");return}
  try{step(root)}catch(e:Throwable){
   AccessibilityProbe.log("2B ERROR: "+e.javaClass.name+": "+e.message)
   dump(root,"오류");AccessibilityProbe.disarm("예외")
  }
 }
 private fun nodes(root:AccessibilityNodeInfo):List<AccessibilityNodeInfo>{
  val out=mutableListOf<AccessibilityNodeInfo>()
  fun walk(n:AccessibilityNodeInfo){if(out.size>=500)return;out.add(n);for(i in 0 until n.childCount)n.getChild(i)?.let(::walk)}
  walk(root);return out
 }
 private fun dump(root:AccessibilityNodeInfo,title:String){
  val rows=mutableListOf<String>()
  fun walk(n:AccessibilityNodeInfo,d:Int){
   if(rows.size>=40)return
   val edit=n.isEditable
   rows.add(" ".repeat(d.coerceAtMost(6))+"text="+(if(edit)"<MASKED>" else n.text)+" desc="+(if(edit)"<MASKED>" else n.contentDescription)+" id="+n.viewIdResourceName+" class="+n.className+" clickable="+n.isClickable+" editable="+edit)
   for(i in 0 until n.childCount)if(rows.size<40)n.getChild(i)?.let{walk(it,d+1)}
  }
  walk(root,0);AccessibilityProbe.log(title+" nodes="+rows.size+"\n"+rows.joinToString("\n"))
 }
 private fun label(n:AccessibilityNodeInfo)=(n.text?.toString().orEmpty()+" "+n.contentDescription?.toString().orEmpty()).trim()
 private fun exactSsid(n:AccessibilityNodeInfo):Boolean=listOf(n.text?.toString(),n.contentDescription?.toString()).filterNotNull().any{it.trim().trim('"','\'').equals(AccessibilityProbe.target,true)}
 private fun clickTarget(node:AccessibilityNodeInfo):Boolean{
  var current:AccessibilityNodeInfo?=node
  repeat(5){if(current?.isClickable==true)return current!!.performAction(AccessibilityNodeInfo.ACTION_CLICK);current=current?.parent}
  return false
 }
 private fun clickOne(matches:List<AccessibilityNodeInfo>):Boolean{
  val unique=matches.distinctBy{n->val r=Rect();n.getBoundsInScreen(r);(n.viewIdResourceName?:n.className.toString())+":"+r.flattenToString()}
  return unique.size==1&&clickTarget(unique[0])
 }
 private fun step(root:AccessibilityNodeInfo){
  val all=nodes(root)
  when(AccessibilityProbe.stage){
   0->{
    val hits=all.filter(::exactSsid)
    if(hits.size==1&&clickOne(hits)){
     AccessibilityProbe.stage=1;AccessibilityProbe.log("2B 단계① 성공: "+AccessibilityProbe.target+" 노드 클릭")
    }else{
     AccessibilityProbe.log("2B 단계① 실패: SSID 노드 식별/클릭 count="+hits.size)
     dump(root,"SSID 노드 실패");AccessibilityProbe.disarm("SSID 미발견/모호")
    }
   }
   1->{
    val edits=all.filter{it.isEditable}.sortedBy{n->val r=Rect();n.getBoundsInScreen(r);r.top}
    val expected=if(AccessibilityProbe.target=="PublicWiFi Secure")2 else 1
    if(edits.size<expected)return
    if(edits.size!=expected){
     AccessibilityProbe.log("2B 단계② 실패: editable count="+edits.size+" expected="+expected)
     dump(root,"입력필드 모호");AccessibilityProbe.disarm("입력필드 모호");return
    }
    val values=if(expected==1)listOf(AccessibilityProbe.password)else listOf(AccessibilityProbe.identity,AccessibilityProbe.password)
    var ok=true
    edits.forEachIndexed{i,n->
     val success=n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,values[i])})
     ok=ok&&success
    }
    if(ok){AccessibilityProbe.stage=2;AccessibilityProbe.log("2B 단계② 성공: "+edits.size+"개 editable 필드 주입(ACTION_SET_TEXT, 값 마스킹)")}
    else{AccessibilityProbe.log("2B 단계② 실패: ACTION_SET_TEXT 반환 false");dump(root,"텍스트 주입 실패");AccessibilityProbe.disarm("텍스트 주입 실패")}
   }
   2->{
    if(AccessibilityProbe.target!="PublicWiFi Secure"){AccessibilityProbe.stage=4;return}
    val ca=all.filter{label(it).contains("CA 인증서",true)||label(it).contains("CA certificate",true)}
    if(ca.isNotEmpty()){
     if(ca.size==1&&clickOne(ca)){AccessibilityProbe.stage=3;AccessibilityProbe.log("2B 단계③a 성공: CA 인증서 옵션 클릭")}
     else{AccessibilityProbe.log("2B 단계③a 실패: CA 인증서 옵션 count="+ca.size);dump(root,"CA 옵션 모호");AccessibilityProbe.disarm("CA 옵션 모호")}
     return
    }
    val tofu=all.filter{label(it).contains("처음 사용할 때 신뢰",true)||label(it).contains("Trust on first use",true)}
    if(tofu.size==1&&clickOne(tofu)){AccessibilityProbe.stage=4;AccessibilityProbe.log("2B 단계③b 성공: Trust on first use 클릭")}
    else if(tofu.size>1){AccessibilityProbe.log("2B 단계③b 실패: TOFU 옵션 모호 count="+tofu.size);dump(root,"TOFU 옵션 모호");AccessibilityProbe.disarm("TOFU 옵션 모호")}
   }
   3->{
    val tofu=all.filter{label(it).contains("처음 사용할 때 신뢰",true)||label(it).contains("Trust on first use",true)}
    if(tofu.size==1&&clickOne(tofu)){AccessibilityProbe.stage=4;AccessibilityProbe.log("2B 단계③b 성공: Trust on first use 클릭")}
    else if(tofu.size>1){AccessibilityProbe.log("2B 단계③b 실패: TOFU 옵션 모호 count="+tofu.size);dump(root,"TOFU 옵션 모호");AccessibilityProbe.disarm("TOFU 옵션 모호")}
   }
   4->{
    val buttons=all.filter{n->n.isClickable&&listOf("연결","저장","Connect","Save").any{label(n).equals(it,true)}}
    val unique=buttons.distinctBy{n->val r=Rect();n.getBoundsInScreen(r);(n.viewIdResourceName?:n.className.toString())+":"+r.flattenToString()}
    if(unique.size==1){
     if(unique[0].performAction(AccessibilityNodeInfo.ACTION_CLICK)){
      AccessibilityProbe.log("2B 단계④ 성공: 유일한 연결/저장 버튼 클릭")
      AccessibilityProbe.disarm("연결/저장 클릭 후 즉시 해제")
     }else{AccessibilityProbe.log("2B 단계④ 실패: 버튼 클릭 반환 false");dump(root,"연결 버튼 클릭 실패");AccessibilityProbe.disarm("버튼 클릭 실패")}
    }else if(unique.size>1){AccessibilityProbe.log("2B 단계④ 실패: 연결/저장 버튼 모호 count="+unique.size);dump(root,"버튼 모호");AccessibilityProbe.disarm("버튼 모호")}
   }
  }
 }
 override fun onInterrupt(){AccessibilityProbe.disarm("interrupt")}
}
