package app.isobar.weather

import android.app.*
import android.app.job.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.Icon
import kotlinx.coroutines.*
import java.time.ZonedDateTime
import java.time.Duration

private const val ID=801
private const val CHANNEL="weather_risks"
private const val DAILY="daily_weather"
private const val STATUS="current_temperature"

data class Schedule(val morning:Int=-1,val evening:Int=-1,val status:Boolean=false,
                    val from:Int=-1,val until:Int=7,val extra:Set<String> = emptySet()) {
    val daily get()=morning>=0 || evening>=0
    fun quiet(hour:Int)=from>=0 && if(from<until) hour in from until until else hour>=from || hour<until
    fun scheduledAt(now:ZonedDateTime,planned:Int):ZonedDateTime? {
        if(planned !in 0..23 || quiet(now.hour)) return null
        val day=if(now.hour<planned) now.toLocalDate().minusDays(1) else now.toLocalDate()
        val scheduled=day.atTime(planned,0).atZone(now.zone)
        return scheduled.takeIf { Duration.between(it,now).seconds in 0L until 10800L }
    }
    fun forFavorites(cities:List<City>)=copy(extra=extra.intersect(cities.map { it.key }.toSet()))
    fun encode()=listOf(morning,evening,status,from,until,extra.joinToString(";")).joinToString("|")
    companion object {
        fun decode(raw:String?):Schedule {
            val v=raw?.split('|') ?: return Schedule()
            return runCatching {
                fun hour(i:Int)=v[i].toInt().also { require(it in -1..23) }
                Schedule(hour(0),hour(1),v[2].toBooleanStrict(),hour(3),hour(4).also { require(it>=0) },
                    v[5].split(';').filter { it.isNotEmpty() }.take(5).toSet())
            }.getOrDefault(Schedule())
        }
    }
}

fun Context.alertAccess(enabled:Boolean,s:Schedule):Boolean {
    val m=getSystemService(NotificationManager::class.java)
    fun allowed(key:String)=m.getNotificationChannel(key)?.importance!=NotificationManager.IMPORTANCE_NONE
    return m.areNotificationsEnabled() && (!enabled || allowed(CHANNEL)) && (!s.daily || allowed(DAILY)) && (!s.status || allowed(STATUS))
}

internal fun Context.restoreAlertSchedule() {
    val prefs=getSharedPreferences("weather",0)
    val enabled=prefs.getBoolean("alerts",false)
    val plan=Schedule.decode(prefs.getString("schedule",null))
    if(!enabled && !plan.daily && !plan.status) return
    if(getSystemService(JobScheduler::class.java).getPendingJob(ID)==null && alertAccess(enabled,plan))
        scheduleAlerts(enabled,plan,restoring=true)
}

fun Context.scheduleAlerts(enabled:Boolean,s:Schedule,restoring:Boolean=false):Boolean {
    val scheduler=getSystemService(JobScheduler::class.java)
    val m=getSystemService(NotificationManager::class.java)
    if(!enabled && !s.daily && !s.status) scheduler.cancel(ID)
    else {
        m.createNotificationChannel(NotificationChannel(CHANNEL,"Погодные предупреждения",NotificationManager.IMPORTANCE_DEFAULT))
        m.createNotificationChannel(NotificationChannel(DAILY,"Прогноз по расписанию",NotificationManager.IMPORTANCE_DEFAULT))
        m.createNotificationChannel(NotificationChannel(STATUS,"Температура",NotificationManager.IMPORTANCE_LOW))
        val info=JobInfo.Builder(ID,ComponentName(this,AlertJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(if(s.daily || s.status) 1800000L else 3600000L)
            .setPersisted(true).build()
        if(scheduler.schedule(info)!=JobScheduler.RESULT_SUCCESS) return false
    }
    if(!restoring) m.activeNotifications.filter { it.id in ID..ID+3 }.forEach { m.cancel(it.tag,it.id) }
    return true
}

private fun digits(value:Int):Icon {
    val bitmap=Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888)
    val p=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color=Color.WHITE
        textAlign=Paint.Align.CENTER
        typeface=Typeface.DEFAULT_BOLD
        textSize=84f
        textScaleX=minOf(1f,94f/measureText("$value"))
    }
    Canvas(bitmap).drawText("$value",48f,48f-(p.ascent()+p.descent())/2,p)
    return Icon.createWithBitmap(bitmap)
}

internal fun Context.showTemperature(data:Forecast,city:City,units:Units,stamp:Long) {
    val manager=getSystemService(NotificationManager::class.java)
    val value=units.temp(data.now.temp)
    val remaining=3*3600000L-(System.currentTimeMillis()-stamp)
    if(value==null || remaining !in 1L..10800000L) {
        manager.cancel(ID+3)
        return
    }
    if(!manager.areNotificationsEnabled()) return
    val picture=widgetBitmap(WidgetKind.HOURS,city.name,data,stamp,units,WidgetStyle(opacity=100),2)
    val text="${data.now.code.description()} · ${units.windText(data.now.speed)} · ${units.pressureText(data.now)}"
    val open=PendingIntent.getActivity(this,ID+3,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
    try {
        manager.notify(ID+3,Notification.Builder(this,STATUS).setContentIntent(open)
            .setSmallIcon(digits(value)).setOnlyAlertOnce(true).setWhen(stamp)
            .setContentTitle("${city.name}   $value${units.degrees}   ·   ${data.now.format("HH:mm")}")
            .setContentText(text).setStyle(Notification.BigPictureStyle().bigPicture(picture).setSummaryText(text))
            .setOngoing(true).setTimeoutAfter(remaining).build())
    } catch(_:SecurityException) { /* Notifications disabled by Android. */ }
}

class AlertJob:JobService() {
    private var task:Job?=null
    override fun onStopJob(params:JobParameters):Boolean {
        task?.cancel()
        return false
    }
    override fun onStartJob(params:JobParameters):Boolean {
        val prefs=getSharedPreferences("weather",0)
        val schedule=Schedule.decode(prefs.getString("schedule",null))
        val enabled=prefs.getBoolean("alerts",false)
        val m=getSystemService(NotificationManager::class.java)
        if(!m.areNotificationsEnabled()) return false
        val main=prefs.place()
        val mode=prefs.source()
        val cities=(listOf(main)+prefs.cities().filter { it.key in schedule.extra }).distinctBy { it.key }
        task=CoroutineScope(Dispatchers.Main).launch {
            try {
                for(city in cities) {
                    val local=ZonedDateTime.now()
                    val risks=enabled && !schedule.quiet(local.hour)
                    val status=schedule.status && city==main
                    val times=listOf(schedule.morning,schedule.evening)
                    fun key(i:Int)="daily:${city.key}:$i"
                    fun due(i:Int,at:ZonedDateTime)=schedule.scheduledAt(at,times[i])?.takeIf {
                        prefs.getLong(key(i),-1)!=it.toLocalDate().toEpochDay()
                    }
                    if(!risks && !status && times.indices.none { due(it,local)!=null }) continue
                    val start=System.currentTimeMillis()
                    val suffix=if(city==main) "" else mode.suffix(city)
                    val report=try {
                        withContext(Dispatchers.IO) {
                            val snapshot=prefs.all
                            val stamp=snapshot.cacheStamp(suffix)
                            if(start-stamp in 0L until BACKGROUND_REUSE_MS) {
                                snapshot.cachedReport(suffix)?.takeIf { it.stamp==stamp && it.fresh(start) }
                                    ?.let { return@withContext it }
                            }
                            forecasts.get(city,mode,reuse=true)
                        }
                    } catch(e:CancellationException) { throw e } catch(_:Exception) { continue }
                    if(prefs.place()!=main || prefs.source()!=mode || prefs.getBoolean("alerts",false)!=enabled ||
                        Schedule.decode(prefs.getString("schedule",null))!=schedule || !m.areNotificationsEnabled()) break
                    if(city!=main && prefs.cities().none { it.key==city.key }) continue
                    val units=Appearance.decode(prefs.getString("appearance",null)).units
                    val data=report.forecast
                    fun builder(channel:String,id:Int):Notification.Builder {
                        val open=PendingIntent.getActivity(this@AlertJob,id,
                            Intent(this@AlertJob,MainActivity::class.java).putExtra("warnings",channel==CHANNEL && city==main),
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                        return Notification.Builder(this@AlertJob,channel).setContentIntent(open)
                            .setSmallIcon(R.drawable.ic_forecast).setTimeoutAfter(12*3600000L).setAutoCancel(true)
                    }
                    val now=System.currentTimeMillis()
                    if(status) {
                        val latest=maxOf(prefs.getLong("updated",0),prefs.getLong("widgetStamp",0))
                        if(latest<report.stamp) prefs.storeBackground("",report.raw,report.stamp)
                        if(latest<=report.stamp) showTemperature(data,main,units,report.stamp)
                    }
                    val delivery=ZonedDateTime.now()
                    if(schedule.quiet(delivery.hour)) continue
                    for(i in times.indices) {
                        val scheduled=due(i,delivery) ?: continue
                        val date=scheduled.toLocalDate().toEpochDay()
                        val target=scheduled.withZoneSameInstant(data.now.time.zone).toLocalDate().plusDays(i.toLong())
                        val today=data.now.time.toLocalDate()
                        if(target<today || target>today.plusDays(1)) continue
                        val tomorrow=target>today
                        val text=data.brief(units,tomorrow).joinToString(" ")
                        val title=if(tomorrow) "завтра" else "сегодня"
                        m.notify(city.key,ID+1+i,builder(DAILY,ID+1+i).setContentTitle("${city.name} · $title")
                            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).build())
                        prefs.edit().putLong(key(i),date).apply()
                    }
                    if(risks) {
                        val warnings=data.warnings(Rules.decode(prefs.getString("rules",null)))
                        if(warnings.isEmpty()) m.cancel(city.key,ID)
                        fun stamp(w:Warning)="alert:${city.key}:${w.risk.name}"
                        val pending=warnings.filter { it.due(prefs.getLong(stamp(it),0),now) }
                        if(pending.isEmpty()) continue
                        val text=pending.joinToString("\n") { it.text(units) }
                        m.notify(city.key,ID,builder(CHANNEL,if(city==main) ID else ID+4)
                            .setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("${city.name} · прогноз на 24 часа")
                            .setContentText(pending.first().text(units)).setStyle(Notification.BigTextStyle().bigText(text)).build())
                        val edit=prefs.edit()
                        pending.forEach { edit.putLong(stamp(it),now) }
                        edit.apply()
                    }
                }
            } catch(e:CancellationException) { throw e }
            catch(_:SecurityException) { /* Permission revoked while updating. */ }
            finally { if(isActive) jobFinished(params,false) }
        }
        return true
    }
}
