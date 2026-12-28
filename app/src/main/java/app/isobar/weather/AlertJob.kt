package app.isobar.weather

import android.app.*
import android.app.job.*
import android.content.*
import kotlinx.coroutines.*

private const val ID=801
private const val CHANNEL="weather_risks"

fun Context.alertAccess(): Boolean {
    val manager=getSystemService(NotificationManager::class.java)
    return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE
}

fun Context.scheduleAlerts(enabled: Boolean): Boolean {
    val scheduler=getSystemService(JobScheduler::class.java)
    val manager=getSystemService(NotificationManager::class.java)
    if(!enabled) {
        scheduler.cancel(ID)
        manager.cancel(ID)
        return true
    }
    manager.createNotificationChannel(NotificationChannel(CHANNEL,"Погодные предупреждения",NotificationManager.IMPORTANCE_DEFAULT))
    val info=JobInfo.Builder(ID,ComponentName(this,AlertJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(3600000L).setPersisted(true).build()
    return scheduler.schedule(info)==JobScheduler.RESULT_SUCCESS
}

class AlertJob: JobService() {
    private var task: Job?=null
    override fun onStopJob(params: JobParameters): Boolean {
        task?.cancel()
        return false
    }

    override fun onStartJob(params: JobParameters): Boolean {
        val prefs=getSharedPreferences("weather",0)
        if(!prefs.getBoolean("alerts",false) || !alertAccess()) return false
        fun city()=City(prefs.getString("name",null) ?: "Костанай",
            prefs.getString("lat",null)?.toDoubleOrNull() ?: 53.21435,
            prefs.getString("lon",null)?.toDoubleOrNull() ?: 63.62463)
        fun model()=ForecastModel.entries.find { it.api==prefs.getString("forecastModel",null) } ?: ForecastModel.AUTO
        val place=city()
        val mode=model()
        task=CoroutineScope(Dispatchers.Main).launch {
            try {
                val forecast=withContext(Dispatchers.IO) { OpenMeteo.decode(OpenMeteo.fetch(place,mode)) }
                if(!prefs.getBoolean("alerts",false) || city()!=place || mode!=model() || !alertAccess()) return@launch
                val now=System.currentTimeMillis()
                val risks=forecast.warnings(Rules.decode(prefs.getString("rules",null)))
                val manager=getSystemService(NotificationManager::class.java)
                if(risks.isEmpty()) manager.cancel(ID)
                fun key(w: Warning)="alert:${place.key}:${w.risk.name}"
                val pending=risks.filter { it.due(prefs.getLong(key(it),0),now) }
                if(pending.isEmpty()) return@launch
                val units=Appearance.decode(prefs.getString("appearance",null)).units
                val text=pending.joinToString("\n") { it.text(units) }
                val open=PendingIntent.getActivity(this@AlertJob,ID,
                    Intent(this@AlertJob,MainActivity::class.java).putExtra("warnings",true),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val notification=Notification.Builder(this@AlertJob,CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("${place.name} · прогноз на 24 часа")
                    .setContentText(pending.first().text(units))
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(12*3600000L).build()
                manager.notify(ID,notification)
                val edit=prefs.edit()
                pending.forEach { edit.putLong(key(it),now) }
                edit.apply()
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { /* Retry at the next scheduled check. */ }
            finally { if(isActive) jobFinished(params,false) }
        }
        return true
    }
}
