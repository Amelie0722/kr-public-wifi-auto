package com.krwifi.auto
import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
class ProfileRepository(private val c:Context){
data class Loaded(val json:JSONObject,val source:String)
fun load(force:Boolean=false):Loaded{
val p=c.getSharedPreferences("profiles",0)
if(force||p.getString("json",null)==null)try{
val conn=URL("https://raw.githubusercontent.com/Amelie0722/kr-public-wifi-auto/main/data/profiles.json").openConnection() as HttpURLConnection
conn.connectTimeout=10000;conn.readTimeout=15000
try{if(conn.responseCode==200){val s=conn.inputStream.bufferedReader().use{it.readText()};val j=JSONObject(s);p.edit().putString("json",s).apply();return Loaded(j,"원격")}}finally{conn.disconnect()}
}catch(e:Throwable){android.util.Log.w("WifiAuto","remote fetch failed",e)}
if(!force)p.getString("json",null)?.let{try{return Loaded(JSONObject(it),"캐시")}catch(e:Throwable){android.util.Log.w("WifiAuto","bad cache",e)}}
val s=c.assets.open("profiles.json").bufferedReader().use{it.readText()};return Loaded(JSONObject(s),"내장")
}
}
