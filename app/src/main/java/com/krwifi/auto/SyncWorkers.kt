package com.krwifi.auto
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import java.util.concurrent.Executors
object Scheduler{
 fun schedule(c:Context){try{val js=c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
  val job=JobInfo.Builder(4107,ComponentName(c,WifiSyncJobService::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(24L*60*60*1000).setPersisted(true).build()
  android.util.Log.i("WifiAuto","schedule result=${js.schedule(job)}")
 }catch(e:Throwable){android.util.Log.e("WifiAuto","schedule failed",e)}}
}
class WifiSyncJobService:JobService(){
 override fun onStartJob(params:JobParameters):Boolean{
  Executors.newSingleThreadExecutor().execute{try{
   val loaded=ProfileRepository(this).load(true);val ids=getSharedPreferences("selection",0).getStringSet("selected",emptySet())?:emptySet()
   val domains=getSharedPreferences("local_domains",0).all.mapNotNull{(k,v)->(v as? String)?.takeIf{it.isNotBlank()}?.let{k to it}}.toMap()
   val a=loaded.json.getJSONArray("profiles");val ps=ArrayList<Profile>();for(i in 0 until a.length())ps.add(Profile.from(a.getJSONObject(i)))
   val n=WifiEngine(this){android.util.Log.i("WifiAuto",it)}.sync(ps,ids,domains);android.util.Log.i("WifiAuto","job source=${loaded.source}; registered=$n")
  }catch(e:Throwable){android.util.Log.e("WifiAuto","job error",e)};jobFinished(params,false)}
  return true
 }
 override fun onStopJob(params:JobParameters)=true
}
class BootReceiver:BroadcastReceiver(){
 override fun onReceive(c:Context,i:Intent){try{if(i.action==Intent.ACTION_BOOT_COMPLETED)Scheduler.schedule(c)}catch(e:Throwable){android.util.Log.e("WifiAuto","boot receiver",e)}}
}
