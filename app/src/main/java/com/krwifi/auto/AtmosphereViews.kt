package com.krwifi.auto

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.util.Calendar
import java.util.Random
import kotlin.math.cos
import kotlin.math.min

enum class AtmospherePeriod { DAY, SUNSET, NIGHT }
data class Atmosphere(val top:Int,val bottom:Int,val aura:Int,val stars:Boolean,val windows:Boolean,val dark:Boolean=false)
object HomeAtmosphereResolver {
 fun resolve(context:Context, now:Calendar=Calendar.getInstance()):Atmosphere {
  val h=now.get(Calendar.HOUR_OF_DAY)
  val period=when { h in 6..16->AtmospherePeriod.DAY; h in 17..20->AtmospherePeriod.SUNSET; else->AtmospherePeriod.NIGHT }
  val dark=(context.resources.configuration.uiMode and 0x30)==0x20
  return when(period) {
   AtmospherePeriod.DAY -> if(dark) Atmosphere(Color.rgb(94,115,121),Color.rgb(123,141,145),Color.TRANSPARENT,false,false,true) else Atmosphere(Color.rgb(247,249,252),Color.rgb(225,239,248),Color.rgb(186,225,244),false,false)
   AtmospherePeriod.SUNSET -> Atmosphere(if(dark)Color.rgb(105,83,101) else Color.rgb(255,190,145),if(dark)Color.rgb(65,69,98) else Color.rgb(205,190,220),Color.rgb(245,158,115),false,false,dark)
   AtmospherePeriod.NIGHT -> if(dark) Atmosphere(Color.rgb(13,19,33),Color.rgb(28,43,62),Color.rgb(33,54,83),true,true,true) else Atmosphere(Color.rgb(229,236,247),Color.rgb(243,246,251),Color.rgb(210,224,244),true,true,false)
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

private const val FIXED_SEED = 0x4B54584

class HorizonSkinView(context:Context):View(context) {
 private var currentAtmosphere=HomeAtmosphereResolver.resolve(context)
 val atmosphere get()=currentAtmosphere
 var preset=VenueSkinPresets.all.last()
 var trademarkSafeMode=true
 private val density=resources.displayMetrics.density
 private val fill=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
 private val glow=Paint(Paint.ANTI_ALIAS_FLAG)
 private val skylinePaint=Paint(Paint.ANTI_ALIAS_FLAG)
 private val railPaint=Paint(Paint.ANTI_ALIAS_FLAG)
 private val windowPaint=Paint(Paint.ANTI_ALIAS_FLAG)
 private val skyPath=Path()
 private val skylinePath=Path()
 private val bridgePath=Path()
 private val railPath=Path()
 private val railHighlightPath=Path()
 private var skyShader:LinearGradient?=null
 private var scrimShader:LinearGradient?=null
 private var glowShader:RadialGradient?=null
 private var dayGlowLeft:RadialGradient?=null
 private var dayGlowRight:RadialGradient?=null
 private val bitmapDst=RectF()
 private var starsX=FloatArray(0)
 private var starsY=FloatArray(0)
 private var starsR=FloatArray(0)
 private var cachedBitmap:Bitmap?=null
 private var cachedPreset=""
 private var pulseAnimator:ValueAnimator?=null
 private var pulsePhase=0f
 private var visibleNow=true
 private var cachedW=0
 private var cachedH=0
 init { setLayerType(View.LAYER_TYPE_HARDWARE,null); startPulse() }
 private fun dp(v:Float)=v*density
 fun setSkin(value:VenueSkinPreset){if(preset.id!=value.id){preset=value;cachedPreset="";invalidate()}}
 fun setAtmosphere(value:Atmosphere){currentAtmosphere=value;rebuildShaders(width,height);invalidate()}
 private fun startPulse(){
  if(!visibleNow||pulseAnimator!=null||!isAttachedToWindow)return
  pulseAnimator=ValueAnimator.ofFloat(0f,1f).apply{duration=2000L;repeatCount=ValueAnimator.INFINITE;interpolator=LinearInterpolator();addUpdateListener{pulsePhase=it.animatedValue as Float;invalidate()};start()}
 }
 private fun stopPulse(){pulseAnimator?.cancel();pulseAnimator?.removeAllUpdateListeners();pulseAnimator?.removeAllListeners();pulseAnimator=null}
 override fun onAttachedToWindow(){super.onAttachedToWindow();startPulse()}
 override fun onDetachedFromWindow(){stopPulse();super.onDetachedFromWindow()}
 override fun onVisibilityChanged(changedView:View,visibility:Int){super.onVisibilityChanged(changedView,visibility);visibleNow=visibility==VISIBLE;if(visibleNow)startPulse() else stopPulse()}
 override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){super.onSizeChanged(w,h,oldw,oldh);rebuildGeometry(w,h);rebuildShaders(w,h)}
 private fun rebuildShaders(w:Int,h:Int){
  if(w<=0||h<=0)return
  skyShader=LinearGradient(0f,0f,0f,h.toFloat(),currentAtmosphere.top,currentAtmosphere.bottom,Shader.TileMode.CLAMP)
  scrimShader=LinearGradient(0f,0f,0f,h.toFloat(),intArrayOf(0x22000000,0x00000000,0x33000000),floatArrayOf(0f,.55f,1f),Shader.TileMode.CLAMP)
  glowShader=RadialGradient(w*.50f,h*.77f,min(w,h)*.56f, intArrayOf(0x4469b9ff,0x1269b9ff,0x0069b9ff),floatArrayOf(0f,.55f,1f),Shader.TileMode.CLAMP)
  dayGlowLeft=RadialGradient(w*.28f,h*.35f,w*.52f,intArrayOf(0x55b8dff5,0x00b8dff5),null,Shader.TileMode.CLAMP)
  dayGlowRight=RadialGradient(w*.82f,h*.42f,w*.38f,intArrayOf(0x33f4d8c9,0x00f4d8c9),null,Shader.TileMode.CLAMP)
 }
 private fun rebuildGeometry(w:Int,h:Int){
  cachedW=w;cachedH=h;skylinePath.reset();bridgePath.reset();railPath.reset();railHighlightPath.reset()
  if(w<=0||h<=0)return
  val horizon=h*.66f
  val rng=Random(FIXED_SEED.toLong())
  val count=48
  starsX=FloatArray(count){rng.nextFloat()*w}
  starsY=FloatArray(count){rng.nextFloat()*h*.48f}
  starsR=FloatArray(count){dp(.45f+rng.nextFloat()*1.35f)}
  skylinePath.moveTo(0f,horizon)
  var x=0f
  while(x<w){val bw=dp(18f+rng.nextInt(34).toFloat());val bh=h*(.035f+rng.nextFloat()*.12f);skylinePath.lineTo(x,horizon-bh);skylinePath.lineTo(x+bw,horizon-bh);skylinePath.lineTo(x+bw,horizon);x+=bw+dp(5f+rng.nextInt(12).toFloat())}
  skylinePath.lineTo(w.toFloat(),horizon);skylinePath.close()
  bridgePath.moveTo(0f,h*.60f);bridgePath.lineTo(w*.18f,h*.60f);bridgePath.quadTo(w*.50f,h*.48f,w*.82f,h*.60f);bridgePath.lineTo(w.toFloat(),h*.60f)
  railPath.moveTo(-w*.08f,h*1.02f);railPath.cubicTo(w*.18f,h*.89f,w*.35f,h*.82f,w*.55f,h*.81f);railPath.cubicTo(w*.76f,h*.80f,w*.88f,h*.88f,w*1.08f,h*.98f)
  railHighlightPath.moveTo(-w*.08f,h*.985f);railHighlightPath.cubicTo(w*.18f,h*.855f,w*.35f,h*.785f,w*.55f,h*.775f);railHighlightPath.cubicTo(w*.76f,h*.765f,w*.88f,h*.845f,w*1.08f,h*.945f)
 }
 private fun asset():Bitmap?{
  if(cachedPreset==preset.id)return cachedBitmap
  cachedPreset=preset.id
  cachedBitmap=DrawableSkinAssetLoader.load(context,preset)
  return cachedBitmap
 }
 override fun onDraw(c:Canvas){
  super.onDraw(c);val w=width.toFloat();val h=height.toFloat();if(w<=0f||h<=0f)return
  fill.shader=skyShader;c.drawRect(0f,0f,w,h,fill);fill.shader=null
  if(currentAtmosphere.stars&&currentAtmosphere.dark){
   fill.color=Color.WHITE
   for(i in starsX.indices)c.drawCircle(starsX[i],starsY[i],starsR[i],fill)
   fill.color=0xfffff1cf.toInt();c.drawCircle(w*.79f,h*.17f,dp(13f),fill)
   fill.color=currentAtmosphere.top;c.drawCircle(w*.79f+dp(6f),h*.17f-dp(4f),dp(12f),fill)
  }else if(!currentAtmosphere.dark){
   fill.shader=dayGlowLeft;c.drawRect(0f,0f,w,h,fill);fill.shader=null
   fill.shader=dayGlowRight;c.drawRect(0f,0f,w,h,fill);fill.shader=null
  }
  val bitmap=asset()
  if(bitmap!=null){val scale=min(w/bitmap.width.toFloat(),h/bitmap.height.toFloat());val bw=bitmap.width*scale;val bh=bitmap.height*scale;bitmapDst.set((w-bw)/2f,h-bh,(w+bw)/2f,h);c.drawBitmap(bitmap,null,bitmapDst,fill)}
  else{
   skylinePaint.color=if(currentAtmosphere.dark)0xff26394c.toInt() else 0xff8ca6b3.toInt()
   c.drawPath(skylinePath,skylinePaint)
   skylinePaint.style=Paint.Style.STROKE;skylinePaint.strokeWidth=dp(2f);skylinePaint.color=if(currentAtmosphere.dark)0xff405c70.toInt() else 0xffb1c7d1.toInt();c.drawPath(bridgePath,skylinePaint);skylinePaint.style=Paint.Style.FILL
   skylinePaint.color=if(currentAtmosphere.dark)0xff203246.toInt() else 0xff9eb6c3.toInt();c.drawRect(0f,h*.66f,w,h,skylinePaint)
  }
  if(currentAtmosphere.stars&&currentAtmosphere.dark&&currentAtmosphere.windows){
   windowPaint.color=0xffffbd55.toInt()
   for(i in 0..16){val x=w*.04f+i*w*.058f;val y=h*.68f+(i%4)*dp(7f);c.drawRoundRect(x,y,x+dp(4f),y+dp(6f),dp(1f),dp(1f),windowPaint)}
  }
  railPaint.style=Paint.Style.STROKE;railPaint.strokeCap=Paint.Cap.ROUND;railPaint.strokeWidth=dp(20f);railPaint.color=if(currentAtmosphere.dark)0xff16283b.toInt() else 0xff718b9b.toInt();c.drawPath(railPath,railPaint)
  railPaint.strokeWidth=dp(2.5f);railPaint.color=if(currentAtmosphere.dark)0xff52718a.toInt() else 0xffdce8ef.toInt();c.drawPath(railHighlightPath,railPaint)
  glow.alpha=(105f+35f*(.5f-.5f*cos(pulsePhase*2*Math.PI))).toInt().coerceIn(70,145)
  glow.shader=glowShader;c.drawRect(0f,h*.60f,w,h,glow);glow.shader=null
  fill.shader=scrimShader;c.drawRect(0f,0f,w,h,fill);fill.shader=null
 }
}

class AtmosphereViews(context:Context):FrameLayout(context){
 val horizon=HorizonSkinView(context)
 init{addView(horizon,LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT))}
 fun setAtmosphere(value:Atmosphere){horizon.setAtmosphere(value)}
 fun setSkin(value:VenueSkinPreset){horizon.setSkin(value)}
}

class GlassDockView(context:Context):LinearLayout(context) {
 init {orientation=HORIZONTAL;gravity=android.view.Gravity.CENTER;setPadding(8,4,8,4);background=GradientDrawable().apply{shape=GradientDrawable.RECTANGLE;cornerRadius=30f*resources.displayMetrics.density;setColor(0xbfffffff.toInt());setStroke((resources.displayMetrics.density).toInt().coerceAtLeast(1),0x66ffffff)}}
 fun applyTheme(dark:Boolean){background=GradientDrawable().apply{shape=GradientDrawable.RECTANGLE;cornerRadius=30f*resources.displayMetrics.density;setColor(if(dark)0xd91b2430.toInt() else 0xbfffffff.toInt());setStroke(resources.displayMetrics.density.toInt().coerceAtLeast(1),if(dark)0x557b8d9a else 0x66ffffff)}}
}

class PulseActionButtonView(context:Context):View(context) {
 private var currentState=ConnectionVisualState.IDLE
 val state get()=currentState
 private val p=Paint(Paint.ANTI_ALIAS_FLAG)
 private val density=resources.displayMetrics.density
 private var phase=0f
 private var burst=0f
 private var animator:ValueAnimator?=null
 private var burstAnimator:ValueAnimator?=null
 private var visibleNow=true
 fun setState(next:ConnectionVisualState){
  if(currentState==next)return
  stop();currentState=next;phase=0f;burst=0f
  burstAnimator=ValueAnimator.ofFloat(0f,1f).apply{duration=300L;addUpdateListener{burst=it.animatedValue as Float;invalidate()};start()}
  if(visibleNow)startBreathing()
  invalidate()
 }
 private fun startBreathing(){
  if(animator!=null||!visibleNow||!isAttachedToWindow)return
  animator=ValueAnimator.ofFloat(0f,1f).apply{duration=2000L;repeatCount=ValueAnimator.INFINITE;interpolator=LinearInterpolator();addUpdateListener{phase=it.animatedValue as Float;invalidate()};start()}
 }
 fun stop(){animator?.cancel();animator?.removeAllUpdateListeners();animator?.removeAllListeners();animator=null;burstAnimator?.cancel();burstAnimator?.removeAllUpdateListeners();burstAnimator?.removeAllListeners();burstAnimator=null}
 fun resumeAnimations(){visibleNow=true;startBreathing()}
 override fun onAttachedToWindow(){super.onAttachedToWindow();startBreathing()}
 override fun onDetachedFromWindow(){stop();super.onDetachedFromWindow()}
 override fun onVisibilityChanged(changedView:View,visibility:Int){super.onVisibilityChanged(changedView,visibility);visibleNow=visibility==VISIBLE;if(visibleNow)startBreathing() else stop()}
 override fun onDraw(c:Canvas){
  super.onDraw(c);val cx=width/2f;val cy=height/2f;val r=min(width,height)*.30f
  val accent=when(currentState){ConnectionVisualState.SECURE_CONNECTED->0xff34d399.toInt();ConnectionVisualState.OPEN_WARNING->0xfff59e0b.toInt();ConnectionVisualState.SCANNING->0xff60a5fa.toInt();else->0xff94a3b8.toInt()}
  val breath=1f+.035f*((1f-cos(phase*2*Math.PI).toFloat())*.5f)
  p.style=Paint.Style.STROKE;p.strokeWidth=2.5f*density;p.color=accent;p.alpha=if(currentState==ConnectionVisualState.OPEN_WARNING)255 else 175
  c.drawCircle(cx,cy,r+dp(13f)+breath*dp(3f),p)
  p.alpha=(150*(1f-burst)).toInt();c.drawCircle(cx,cy,r+burst*dp(42f),p)
  c.save();c.scale(breath,breath,cx,cy);p.style=Paint.Style.FILL;p.color=accent;p.alpha=if(currentState==ConnectionVisualState.IDLE)215 else 245;c.drawCircle(cx,cy,r,p)
  p.color=Color.WHITE;p.textAlign=Paint.Align.CENTER;p.textSize=14f*density;p.typeface=Typeface.create("sans-serif-medium",Typeface.BOLD)
  val label=when(currentState){ConnectionVisualState.IDLE->"대기";ConnectionVisualState.SCANNING->"탐색 중";ConnectionVisualState.SECURE_CONNECTED->"안심 연결";ConnectionVisualState.OPEN_WARNING->"보안 주의"}
  c.drawText(label,cx,cy+5*density,p);c.restore()
 }
 private fun dp(v:Float)=v*density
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
