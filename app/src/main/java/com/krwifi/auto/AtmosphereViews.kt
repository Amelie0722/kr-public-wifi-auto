package com.krwifi.auto

import android.content.Context
import android.graphics.*
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import java.util.Calendar

enum class AtmospherePeriod { DAY, SUNSET, NIGHT }
data class Atmosphere(val top:Int,val bottom:Int,val aura:Int,val stars:Boolean,val windows:Boolean)
object HomeAtmosphereResolver {
 fun resolve(context:Context, now:Calendar=Calendar.getInstance()):Atmosphere {
  val h=now.get(Calendar.HOUR_OF_DAY)
  val period=when { h in 6..16->AtmospherePeriod.DAY; h in 17..19->AtmospherePeriod.SUNSET; else->AtmospherePeriod.NIGHT }
  val night=(context.resources.configuration.uiMode and 0x30)==0x20
  return when(period) {
   AtmospherePeriod.DAY -> if(night) Atmosphere(Color.rgb(94,115,121),Color.rgb(123,141,145),Color.TRANSPARENT,false,false) else Atmosphere(Color.rgb(247,249,252),Color.rgb(225,239,248),Color.rgb(186,225,244),false,false)
   AtmospherePeriod.SUNSET -> Atmosphere(if(night) Color.rgb(93,91,104) else Color.rgb(255,211,181),if(night) Color.rgb(112,94,104) else Color.rgb(248,225,195),Color.rgb(245,158,115),false,night)
   AtmospherePeriod.NIGHT -> if(night) Atmosphere(Color.rgb(13,19,33),Color.rgb(28,43,62),Color.rgb(33,54,83),true,true) else Atmosphere(Color.rgb(229,236,247),Color.rgb(243,246,251),Color.rgb(210,224,244),true,true)
  }
 }
}
data class VenueSkinPreset(val id:String,val title:String,val label:String)
object VenueSkinPresets {
 val all=listOf(
  VenueSkinPreset("rail","KTX·SRT 열차","열차"),VenueSkinPreset("subway","지하철 승강장","지하철"),VenueSkinPreset("groundrail","지상철·한강철교","철교"),
  VenueSkinPreset("bus","시내·고속버스","버스"),VenueSkinPreset("airport","공항·터미널","공항"),VenueSkinPreset("public","관공서·도서관·공원","공공장소"),
  VenueSkinPreset("cafe","프랜차이즈 카페","카페"),VenueSkinPreset("mall","대형마트·복합쇼핑몰","쇼핑"),VenueSkinPreset("store","편의점·푸드·영화관","생활"),
  VenueSkinPreset("campus","병원·대학교 캠퍼스","캠퍼스"),VenueSkinPreset("open","미등록·개방형","일반")
 )
}
class HorizonSkinView(context:Context):View(context) {
 var atmosphere=HomeAtmosphereResolver.resolve(context); var preset=VenueSkinPresets.all.last()
 private val paint=Paint(3); private val path=Path()
 override fun onDraw(c:Canvas) {
  super.onDraw(c); val w=width.toFloat();val h=height.toFloat()
  paint.shader=LinearGradient(0f,0f,0f,h,atmosphere.top,atmosphere.bottom,Shader.TileMode.CLAMP);c.drawRect(0f,0f,w,h,paint);paint.shader=null
  paint.color=atmosphere.aura;paint.alpha=65;c.drawCircle(w*.5f,h*.48f,w*.7f,paint);paint.alpha=255
  if(atmosphere.stars){paint.color=if(atmosphere.top==Color.rgb(13,19,33)) Color.WHITE else Color.rgb(255,255,255);for(i in 0..17)c.drawCircle((i*73%w.toInt().coerceAtLeast(1)).toFloat(),(i*31% (h*.55f).toInt().coerceAtLeast(1)).toFloat(),1.3f,paint)}
  val horizon=h*.72f;paint.color=if(atmosphere.top==Color.rgb(13,19,33))0xff52677d.toInt() else 0xff9aafbd.toInt();paint.style=Paint.Style.STROKE;paint.strokeWidth=resources.displayMetrics.density*1.5f
  path.reset();path.moveTo(0f,horizon);path.cubicTo(w*.22f,horizon-18,w*.34f,horizon+8,w*.52f,horizon);path.cubicTo(w*.7f,horizon-12,w*.82f,horizon+8,w,horizon-3);c.drawPath(path,paint);paint.style=Paint.Style.FILL
  for(i in 0..8){val x=w*.08f+i*w*.105f;val y=horizon+12+(i%3)*9;paint.color=if(atmosphere.windows)0xffffc477.toInt() else 0x338ca6b5;c.drawRoundRect(x,y,x+7,y+9,2f,2f,paint)}
 }
}
class GlassDockView(context:Context):android.widget.LinearLayout(context) {
 init { orientation=HORIZONTAL;gravity=android.view.Gravity.CENTER;setPadding(8,4,8,4);background=GradientDrawable().apply{shape=GradientDrawable.RECTANGLE;cornerRadius=30f;setColor(0x99ffffff.toInt());setStroke((resources.displayMetrics.density).toInt().coerceAtLeast(1),0x66ffffff)} }
}

interface SkinAssetLoader { fun load(context:Context,preset:VenueSkinPreset):Bitmap? }
object DrawableSkinAssetLoader:SkinAssetLoader {
 private val cache=android.util.LruCache<String,Bitmap>(8)
 override fun load(context:Context,preset:VenueSkinPreset):Bitmap? {
  cache.get(preset.id)?.let{return it}
  val id=context.resources.getIdentifier("skin_${preset.id}","drawable",context.packageName)
  if(id==0)return null
  return runCatching{BitmapFactory.decodeResource(context.resources,id)}.getOrNull()?.also{cache.put(preset.id,it)}
 }
}
