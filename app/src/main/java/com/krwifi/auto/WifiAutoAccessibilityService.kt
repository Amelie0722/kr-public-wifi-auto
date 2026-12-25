package com.krwifi.auto
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
object AccessibilityProbe {
 @Volatile var armed=false; @Volatile var mode="dry"; @Volatile var target="KTX_WiFi"
 @Volatile var identity="wifi"; @Volatile var password=""; @Volatile var sink:((String)->Unit)?=null; @Volatile var stage=0
 private val h=Handler(Looper.getMainLooper())
 fun arm(m:String,t:String,id:String,pw:String,log:(String)->Unit){disarm("re-arm");mode=m;target=t;identity=id;password=pw;sink=log;stage=0;armed=true;h.postDelayed({disarm("45초 TTL 만료")},45000);log("접근성 무장 mode=$m target=$t TTL=45s")}
 fun disarm(reason:String){armed=false;stage=0;h.removeCallbacksAndMessages(null);sink?.invoke("접근성 disarm: $reason")}
 fun log(s:String){sink?.invoke(LogRedactor.clean(s))}
}
class WifiAutoAccessibilityService:AccessibilityService() {
 override fun onServiceConnected(){serviceInfo=AccessibilityServiceInfo().apply{eventTypes=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;feedbackType=AccessibilityServiceInfo.FEEDBACK_GENERIC;packageNames=arrayOf("com.android.settings");flags=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;notificationTimeout=100};AccessibilityProbe.log("접근성 연결: Settings 전용")}
 override fun onAccessibilityEvent(event:AccessibilityEvent?){if(!AccessibilityProbe.armed || event?.packageName?.toString()!="com.android.settings")return;val root=rootInActiveWindow?:return
  if(AccessibilityProbe.mode=="dry"){dump(root,"2A Dry-Run");AccessibilityProbe.disarm("dump 완료");return}
  try{step(root)}catch(e:Throwable){AccessibilityProbe.log("2B ERROR: ${e.javaClass.name}: ${e.message}");dump(root,"오류");AccessibilityProbe.disarm("오류")}
 }
 private fun dump(root:AccessibilityNodeInfo,title:String){val rows=mutableListOf<String>();fun walk(n:AccessibilityNodeInfo,d:Int){if(rows.size>=80)return;val edit=n.isEditable;rows+="${" ".repeat(d.coerceAtMost(8))}text=${if(edit)"<MASKED>" else n.text} desc=${if(edit)"<MASKED>" else n.contentDescription} id=${n.viewIdResourceName} class=${n.className} clickable=${n.isClickable} editable=$edit";for(i in 0 until n.childCount)n.getChild(i)?.let{walk(it,d+1)}};walk(root,0);AccessibilityProbe.log("$title nodes=${rows.size}\\n"+rows.joinToString("\\n"))}
 private fun step(root:AccessibilityNodeInfo){
  val all=mutableListOf<AccessibilityNodeInfo>();fun walk(n:AccessibilityNodeInfo){all+=n;for(i in 0 until n.childCount)n.getChild(i)?.let(::walk)};walk(root)
  fun matches(vararg words:String)=all.filter{n->val s=n.text?.toString().orEmpty()+" "+n.contentDescription?.toString().orEmpty();words.any{s.contains(it,true)}}
  when(AccessibilityProbe.stage){
   0->{val m=matches(AccessibilityProbe.target);if(m.size==1){m[0].performAction(AccessibilityNodeInfo.ACTION_CLICK);AccessibilityProbe.stage=1;AccessibilityProbe.log("2B SSID 선택 시도")}else{AccessibilityProbe.log("2B STOP: SSID match count=${m.size}");dump(root,"SSID 모호");AccessibilityProbe.disarm("SSID 모호/미발견")}}
   1->{val edits=all.filter{it.isEditable};if(edits.isEmpty())return;if(edits.size>2){dump(root,"입력필드 모호");AccessibilityProbe.disarm("입력필드 모호");return};edits.forEachIndexed{i,n->val v=if(edits.size==1||i==edits.lastIndex)AccessibilityProbe.password else AccessibilityProbe.identity;n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,v)});AccessibilityProbe.log("2B field[$i]=<MASKED>")};AccessibilityProbe.stage=2}
   2->{val trust=matches("CA 인증서","처음 사용할 때 신뢰","Trust on first use","TOFU");if(trust.size==1){trust[0].performAction(AccessibilityNodeInfo.ACTION_CLICK);AccessibilityProbe.log("2B trust option 선택 시도")};val buttons=matches("연결","저장").filter{it.isClickable};if(buttons.size==1){buttons[0].performAction(AccessibilityNodeInfo.ACTION_CLICK);AccessibilityProbe.log("2B unique 연결/저장 클릭");AccessibilityProbe.disarm("시도 완료")}else if(buttons.size>1){dump(root,"버튼 모호");AccessibilityProbe.disarm("버튼 모호")}}
  }
 }
 override fun onInterrupt(){AccessibilityProbe.disarm("interrupt")}
}