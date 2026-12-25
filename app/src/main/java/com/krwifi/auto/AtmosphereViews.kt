package com.krwifi.auto

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import java.util.Calendar

enum class AtmospherePeriod { DAY, SUNSET, NIGHT }
data class Atmosphere(val top:Int,val bottom:Int,val aura:Int,val stars:Boolean,val windows:Boolean,val dark:Boolean=false)
object HomeAtmosphereResolver {
 fun resolve(context:Context, now:Calendar=Calendar.getInstance()):Atmosphere {
  val h=now.get(Calendar.HOUR_OF_DAY)
  val period=when { h in 6..16->AtmospherePeriod.DAY; h in 17..20->AtmospherePeriod.SUNSET; else->AtmospherePeriod.NIGHT }
  val dark=(context.resources.configuration.uiMode and 0x30)==0x20
  return when(period) {
   AtmospherePeriod.DAY -> if(dark) Atmosphere(Color.rgb(94,115,121),Color.rgb(123,141,145),Color.TRANSPARENT,false,false,true) else Atmosphere(Color.rgb(247,249,252),Color.rgb(225,239,248),Color.rgb(186,225,244),false,false)
   AtmospherePeriod.SUNSET -> Atmosphere(if(dark)Color.rgb(105,83,101) else Color.rgb(255,190,145),if(dark)Color.rgb(65,69,98) else Color.rgb(205,190,220),Color.rgb(245,158,115),false,dark,dark)
   AtmospherePeriod.NIGHT -> if(dark) Atmosphere(Color.rgb(13,19,33),Color.rgb(28,43,62),Color.rgb(33,54,83),true,true,true) else Atmosphere(Color.rgb(229,236,247),Color.rgb(243,246,251),Color.rgb(210,224,244),true,true)
  }
 }
}
data class VenueSkinPreset(val id:String,val title:String,val label:String)
object VenueSkinPresets {
 val all=listOf(
  VenueSkinPreset("rail","KTX·SRT 열차","KTX"),VenueSkinPreset("subway","지하철 승강장","지하철"),VenueSkinPreset("groundrail","지상철·한강철교","철교"),
  VenueSkinPreset("bus","시내·고속버스","버스"),VenueSkinPreset("airport","공항·터미널","공항"),VenueSkinPreset("public","관공서·도서관·공원","공공장소"),
  VenueSkinPreset("cafe","프랜차이즈 카페","카페"),VenueSkinPreset("mall","대형마트·복합쇼핑몰","쇼핑"),VenueSkinPreset("store","편의점·푸드·영화관","생활"),
  VenueSkinPreset("campus","병원·대학교 캠퍼스","캠퍼스"),VenueSkinPreset("open","미등록·개방형","일반")
 )
}
enum class ConnectionVisualState { IDLE, SCANNING, SECURE_CONNECTED, OPEN_WARNING }
class HorizonSkinView(context:Context):View(context) {
 var atmosphere=HomeAtmosphereResolver.resolve(context)
 var preset=VenueSkinPresets.all.last()
 var trademarkSafeMode=true
 private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
 private val path=Path()
 private var cachedBitmap:Bitmap?=null
 private var cachedPreset=""
 fun setSkin(value:VenueSkinPreset){preset=value;cachedBitmap=null;invalidate()}
 private fun dp(v:Float)=v*resources.displayMetrics.density
 override fun onDraw(c:Canvas) {
  super.onDraw(c);val w=width.toFloat();val h=height.toFloat();if(w<=0||h<=0)return
  // L1: one continuous sky, no card boundary.
  paint.shader=LinearGradient(0f,0f,0f,h,atmosphere.top,atmosphere.bottom,Shader.TileMode.CLAMP);c.drawRect(0f,0f,w,h,paint);paint.shader=null
  // L2: celestial / daytime aura.
  if(atmosphere.stars){
   paint.color=Color.WHITE
   for(i in 0..21){val x=(i*73%w.toInt().coerceAtLeast(1)).toFloat();val y=(i*31%(h*.52f).toInt().coerceAtLeast(1)).toFloat();c.drawCircle(x,y,if(i%4==0)dp(1.7f) else dp(1f),paint)}
   val cx=w*.78f;val cy=h*.19f;paint.color=0xfffff1cf.toInt();c.drawCircle(cx,cy,dp(13f),paint);paint.color=atmosphere.top;c.drawCircle(cx+dp(6f),cy-dp(4f),dp(12f),paint)
  }else if(!atmosphere.dark){
   paint.shader=RadialGradient(w*.28f,h*.35f,w*.52f,intArrayOf(0x55b8dff5,0x00b8dff5),null,Shader.TileMode.CLAMP);c.drawRect(0f,0f,w,h,paint);paint.shader=null
   paint.shader=RadialGradient(w*.82f,h*.42f,w*.38f,intArrayOf(0x33f4d8c9,0x00f4d8c9),null,Shader.TileMode.CLAMP);c.drawRect(0f,0f,w,h,paint);paint.shader=null
  }
  // L3: transparent WebP slot, with vector silhouette fallback.
  val bitmap=asset()
  if(bitmap!=null){val scale=minOf(w/bitmap.width,h/bitmap.height);val bw=bitmap.width*scale;val bh=bitmap.height*scale;val dst=RectF((w-bw)/2f,h-bh,w/2f+bw/2f,h);paint.alpha=255;c.drawBitmap(bitmap,null,dst,paint)}
  else drawVectorSilhouette(c,w,h)
  // L4: warm lights only at night in either theme.
  if(atmosphere.windows){
   paint.color=0xfff59e0b.toInt()
   for(i in 0..12){val x=w*.08f+i*w*.067f;val y=h*.72f+(i%4)*dp(8f);c.drawRoundRect(x,y,x+dp(5f),y+dp(7f),dp(1f),dp(1f),paint)}
   paint.color=0xfffbbf24.toInt();c.drawCircle(w*.14f,h*.89f,dp(2.5f),paint);c.drawCircle(w*.86f,h*.89f,dp(2.5f),paint)
  }
  // L5: subtle readability scrim.
  paint.shader=LinearGradient(0f,0f,0f,h,intArrayOf(0x22000000,0x00000000,0x33000000),floatArrayOf(0f,.55f,1f),Shader.TileMode.CLAMP);c.drawRect(0f,0f,w,h,paint);paint.shader=null
 }
 private fun asset():Bitmap? {
  if(cachedPreset==preset.id)return cachedBitmap
  cachedPreset=preset.id
  val id=resources.getIdentifier("skin_${preset.id}","drawable",context.packageName)
  cachedBitmap=DrawableSkinAssetLoader.load(context,preset)
  return cachedBitmap
 }
 private fun drawVectorSilhouette(c:Canvas,w:Float,h:Float){
  val base=h*.76f
  paint.color=if(atmosphere.dark)0xff24364a.toInt() else if(atmosphere.top==Color.rgb(94,115,121))0xff526b70.toInt() else 0xff9eb6c3.toInt()
  val n=when(preset.id){"rail"->3;"subway"->5;"groundrail"->4;"bus"->2;"airport"->3;"public"->4;"cafe"->4;"mall"->3;"store"->5;"campus"->4;else->3}
  when(preset.id){
   "rail"->{c.drawRoundRect(w*.08f,base-h*.20f,w*.92f,base,dp(18f),dp(18f),paint);for(i in 0..5)c.drawRoundRect(w*.16f+i*w*.12f,base-h*.16f,w*.23f+i*w*.12f,base-h*.08f,dp(3f),dp(3f),Paint(paint).apply{color=0x668ca6b5})}
   "subway"->{c.drawRect(w*.06f,base-h*.10f,w*.94f,base,paint);c.drawRect(w*.13f,base-h*.36f,w*.87f,base-h*.10f,paint);for(i in 0..4)c.drawRect(w*.17f+i*w*.15f,base-h*.33f,w*.23f+i*w*.15f,base-h*.16f,Paint(paint).apply{color=0x668ca6b5})}
   "groundrail"->{c.drawRect(0f,base-h*.06f,w,base,paint);for(i in 0..4)c.drawRect(i*w*.25f,base-h*.34f,i*w*.25f+dp(5f),base,paint);c.drawRect(0f,base-h*.34f,w,base-h*.30f,paint)}
   "bus"->{c.drawRoundRect(w*.18f,base-h*.34f,w*.82f,base,dp(18f),dp(18f),paint);c.drawRect(w*.25f,base-h*.28f,w*.75f,base-h*.14f,Paint(paint).apply{color=0x668ca6b5})}
   "airport"->{c.drawRect(w*.08f,base-h*.18f,w*.92f,base,paint);c.drawRect(w*.18f,base-h*.43f,w*.82f,base-h*.18f,paint);c.drawRect(w*.46f,base-h*.60f,w*.54f,base-h*.43f,paint)}
   "public","campus"->{for(i in 0 until n){val x=w*.08f+i*w*.22f;c.drawRect(x,base-h*(.18f+(i%2)*.08f),x+w*.18f,base,paint)}}
   "cafe","store"->{for(i in 0 until n){val x=w*.06f+i*w*.22f;c.drawRoundRect(x,base-h*.25f,x+w*.17f,base,dp(5f),dp(5f),paint);c.drawRect(x+w*.02f,base-h*.21f,x+w*.15f,base-h*.11f,Paint(paint).apply{color=0x668ca6b5})}}
   "mall"->{c.drawRoundRect(w*.08f,base-h*.39f,w*.92f,base,dp(8f),dp(8f),paint);for(i in 0..3)c.drawRect(w*.16f+i*w*.18f,base-h*.32f,w*.27f+i*w*.18f,base-h*.18f,Paint(paint).apply{color=0x668ca6b5})}
   else->{for(i in 0 until n){val x=w*.08f+i*w*.27f;c.drawRect(x,base-h*(.18f+(i%2)*.07f),x+w*.20f,base,paint)}}
  }
  paint.color=if(atmosphere.dark)0xff344b60.toInt() else 0xff829eaa.toInt();c.drawRect(0f,base,w,h,paint)
 }
}

class GlassDockView(context:Context):LinearLayout(context) {
 init {orientation=HORIZONTAL;gravity=android.view.Gravity.CENTER;setPadding(8,4,8,4);background=GradientDrawable().apply{shape=GradientDrawable.RECTANGLE;cornerRadius=30f*resources.displayMetrics.density;setColor(0xbfffffff.toInt());setStroke((resources.displayMetrics.density).toInt().coerceAtLeast(1),0x66ffffff)}}
 fun applyTheme(dark:Boolean){background=GradientDrawable().apply{shape=GradientDrawable.RECTANGLE;cornerRadius=30f*resources.displayMetrics.density;setColor(if(dark)0xd91b2430.toInt() else 0xbfffffff.toInt());setStroke(resources.displayMetrics.density.toInt().coerceAtLeast(1),if(dark)0x557b8d9a else 0x66ffffff)}}
}



class PulseActionButtonView(context:Context):View(context) {
 var state=ConnectionVisualState.IDLE;private set
 private val p=Paint(Paint.ANTI_ALIAS_FLAG);private var phase=0f;private var burst=0f
 private var animator:ValueAnimator?=null;private var burstAnimator:ValueAnimator?=null
 private val density=resources.displayMetrics.density
 fun setState(next:ConnectionVisualState){
  if(state==next)return
  stop();state=next;phase=0f;burst=0f
  when(next){
   ConnectionVisualState.IDLE->{}
   ConnectionVisualState.SCANNING->animate(1300L,true)
   ConnectionVisualState.SECURE_CONNECTED->{animate(2000L,true);burstAnimator=ValueAnimator.ofFloat(0f,1f).apply{duration=300;addUpdateListener{burst=it.animatedValue as Float;invalidate()};start()}}
   ConnectionVisualState.OPEN_WARNING->{}
  };invalidate()
 }
 private fun animate(duration:Long,repeat:Boolean){animator=ValueAnimator.ofFloat(0f,1f).apply{this.duration=duration;repeatCount=if(repeat)ValueAnimator.INFINITE else 0;interpolator=LinearInterpolator();addUpdateListener{phase=it.animatedValue as Float;invalidate()};start()}}
 fun stop(){animator?.let{it.cancel();it.removeAllUpdateListeners();it.removeAllListeners()};animator=null;burstAnimator?.let{it.cancel();it.removeAllUpdateListeners();it.removeAllListeners()};burstAnimator=null}
 fun resumeAnimations(){val current=state;state=ConnectionVisualState.IDLE;setState(current)}
 override fun onDraw(c:Canvas){
  super.onDraw(c);val cx=width/2f;val cy=height/2f;val r=minOf(width,height)*.31f
  val accent=when(state){ConnectionVisualState.SECURE_CONNECTED->0xff34d399.toInt();ConnectionVisualState.OPEN_WARNING->0xfff59e0b.toInt();ConnectionVisualState.SCANNING->0xff60a5fa.toInt();else->0xff64748b.toInt()}
  if(state==ConnectionVisualState.SCANNING){p.style=Paint.Style.STROKE;p.strokeWidth=2.5f*density;for(i in 0..2){val q=(phase+i/3f)%1f;p.alpha=((1f-q)*170).toInt();p.color=accent;c.drawCircle(cx,cy,r+q*38*density,p)}}
  if(state==ConnectionVisualState.SECURE_CONNECTED){p.style=Paint.Style.STROKE;p.strokeWidth=2*density;p.color=accent;p.alpha=((1f-burst)*180).toInt();c.drawCircle(cx,cy,r+burst*44*density,p)}
  val breath=if(state==ConnectionVisualState.SECURE_CONNECTED)1f+.035f*((1f-kotlin.math.cos(phase*2*Math.PI).toFloat())/2f).toFloat() else 1f
  c.save();c.scale(breath,breath,cx,cy);p.style=Paint.Style.FILL;p.color=accent;p.alpha=if(state==ConnectionVisualState.IDLE)210 else 245;c.drawCircle(cx,cy,r,p)
  p.color=Color.WHITE;p.textAlign=Paint.Align.CENTER;p.textSize=14f*density;p.typeface=Typeface.create("sans-serif-medium",Typeface.BOLD)
  val label=when(state){ConnectionVisualState.IDLE->"대기";ConnectionVisualState.SCANNING->"탐색 중";ConnectionVisualState.SECURE_CONNECTED->"안심 연결";ConnectionVisualState.OPEN_WARNING->"보안 주의"}
  c.drawText(label,cx,cy+5*density,p);c.restore()
  if(state==ConnectionVisualState.OPEN_WARNING){p.color=accent;p.style=Paint.Style.STROKE;p.strokeWidth=2*density;c.drawCircle(cx,cy,r+8*density,p)}
 }
 override fun onDetachedFromWindow(){stop();super.onDetachedFromWindow()}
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
