package app.isobar.weather

import android.app.*
import android.app.job.*
import android.content.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.time.LocalTime

private const val JOB=853
private const val CHANNEL="accuracy_notes"

internal fun Context.stopAccuracy() {
    getSystemService(JobScheduler::class.java).cancel(JOB)
    getSystemService(NotificationManager::class.java).cancel(JOB)
    Journal.get(this).options.edit().remove("interval").remove("refresh").remove("notify").apply()
}

@Composable
internal fun CollectionSettings(model:ScreenModel,db:Journal) {
    val app=model.getApplication<Application>()
    val prefs=db.options
    var refresh by remember { mutableStateOf(prefs.getBoolean("refresh",false)) }
    var interval by remember { mutableIntStateOf(prefs.getInt("interval",0)) }
    var notify by remember { mutableStateOf(prefs.getBoolean("notify",false)) }
    var error by remember { mutableStateOf("") }
    fun schedule(hours:Int,notes:Boolean) {
        val scheduler=app.getSystemService(JobScheduler::class.java)
        if(hours==0) scheduler.cancel(JOB)
        else {
            val job=JobInfo.Builder(JOB,ComponentName(app,AccuracyJob::class.java))
                .setPeriodic(hours*3600000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build()
            if(scheduler.schedule(job)!=JobScheduler.RESULT_SUCCESS) { error="Не удалось запланировать";return }
        }
        interval=hours;notify=notes && hours>0
        if(!notify) app.getSystemService(NotificationManager::class.java).cancel(JOB)
        prefs.edit().putInt("interval",hours).putBoolean("notify",notify).apply()
        error=""
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if(it) schedule(interval,true) else error="Разрешите уведомления в системе"
    }
    Text("Текущий город · все включённые модели и METAR. Дополнительные запросы тратят трафик.")
    Toggle("Собирать при обновлении приложения",refresh) { refresh=it;prefs.edit().putBoolean("refresh",it).apply() }
    Text("Фоновый сбор")
    Strip(listOf("Выкл.","6 часов","12 часов"),interval/6) { schedule(it*6,notify) }
    if(interval>0) Toggle("Спрашивать погоду после сбора (8–21 ч)",notify) {
        if(it && android.os.Build.VERSION.SDK_INT>=33) permission.launch("android.permission.POST_NOTIFICATIONS")
        else schedule(interval,it)
    }
    if(error.isNotEmpty()) Text(error)
    HorizontalDivider()
}

internal suspend fun Journal.update(city:City,models:List<ForecastModel>,cache:Map<ForecastModel,Report>) {
    val result=mutableMapOf<ForecastModel,Report>()
    for(m in models) {
        currentCoroutineContext().ensureActive()
        try {
            result[m]=cache[m]?.takeIf { it.fresh() } ?: OpenMeteo.fetch(city,m).let {
                Report(it,OpenMeteo.decode(it),System.currentTimeMillis())
            }
        } catch(_:java.io.IOException) { continue } catch(_:org.json.JSONException) { continue }
        catch(_:IllegalArgumentException) { continue }
    }
    currentCoroutineContext().ensureActive()
    collect(city,result)
}

class AccuracyJob:JobService() {
    private var task:Job?=null
    override fun onStopJob(params:JobParameters):Boolean { task?.cancel();return false }
    override fun onStartJob(params:JobParameters):Boolean {
        val prefs=getSharedPreferences("weather",0)
        val f=Features.decode(prefs.getString("features",null))
        val db=Journal.get(this)
        if(Feature.ACCURACY !in f || db.options.getInt("interval",0)==0) return false
        val city=prefs.place()
        val models=ForecastModel.entries.filter { Feature.MODELS in f || it.ordinal<3 || it==prefs.source() }
        task=CoroutineScope(Dispatchers.IO).launch {
            try {
                val snapshot=prefs.all
                val cache=models.mapNotNull { m -> snapshot.cachedReport(if(m==prefs.source()) "" else m.suffix(city))?.let { m to it } }.toMap()
                db.update(city,models,cache)
                val hour=LocalTime.now().hour
                if(db.options.getBoolean("notify",false) && hour in 8..20 && prefs.place()==city &&
                    !Schedule.decode(prefs.getString("schedule",null)).quiet(hour)) prompt(city)
            } catch(e:CancellationException) { throw e } catch(_:Exception) { /* next scheduled run */ }
            finally { if(isActive) jobFinished(params,false) }
        }
        return true
    }
    private fun prompt(city:City) {
        val manager=getSystemService(NotificationManager::class.java)
        if(!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Погода за окном",NotificationManager.IMPORTANCE_LOW))
        val b=Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_forecast)
            .setContentTitle("${city.name} · погода за окном?").setContentText("Отметьте один признак").setTimeoutAfter(900000)
        listOf("Ясно","Пасмурно","Осадки").forEachIndexed { i,s ->
            val intent=Intent(this,QuickNote::class.java).putExtra("city",city.key).putExtra("value",i)
            val pi=PendingIntent.getBroadcast(this,JOB+i,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null,s,pi).build())
        }
        manager.notify(JOB,b.build())
    }
}

class QuickNote:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val city=context.getSharedPreferences("weather",0).place()
        if(city.key!=intent.getStringExtra("city")) return
        val i=intent.getIntExtra("value",-1)
        val p=when(i) {
            0,1 -> Point("#",epoch(),sky=i*3)
            2 -> Point("#",epoch(),rain=7)
            else -> return
        }
        val pending=goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Journal.get(context).write(city,listOf(p))
                context.getSystemService(NotificationManager::class.java).cancel(JOB)
            } catch(_:Exception) { /* no saved observation */ } finally { pending.finish() }
        }
    }
}
