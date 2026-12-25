package com.krwifi.auto
import org.json.JSONObject
data class Profile(val id:String,val ssid:String,val displayName:String,val category:String,val provider:String,val authType:String,val tier:Int,val identity:String?,val password:String?,val pwRule:String,val domainSuffix:String?,val defaultEnabled:Boolean,val sourceUrl:String,val verificationStatus:String,val notes:String){
fun effectivePassword():String?=if(pwRule=="monthly_mm")"wifi"+java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Seoul")).monthValue.toString().padStart(2,'0') else password
companion object{fun from(j:JSONObject)=Profile(j.getString("id"),j.getString("ssid"),j.optString("displayName"),j.optString("category"),j.optString("provider"),j.optString("authType"),j.getString("tier").toInt(),j.optString("identity").takeUnless{it=="null"||it.isBlank()},j.optString("password").takeUnless{it=="null"||it.isBlank()},j.optString("pwRule","none"),j.optString("domainSuffix").takeUnless{it=="null"||it.isBlank()},j.optBoolean("defaultEnabled"),j.optString("sourceUrl"),j.optString("verificationStatus"),j.optString("notes"))}
}
