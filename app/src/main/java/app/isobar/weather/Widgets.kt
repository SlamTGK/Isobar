package app.isobar.weather

import android.app.PendingIntent
import android.app.job.*
import android.appwidget.*
import android.content.*
import android.widget.RemoteViews
import kotlinx.coroutines.*

private const val PERIODIC=901
private const val INITIAL=902
internal val providers=mapOf(WidgetKind.NOW to NowWidget::class.java,
    WidgetKind.HOURS to HoursWidget::class.java,WidgetKind.DAYS to DaysWidget::class.java)

private fun Context.widgets():Map<WidgetKind,IntArray> {
    val manager=AppWidgetManager.getInstance(this)
    return providers.mapValues { manager.getAppWidgetIds(ComponentName(this,it.value)) }
        .filterValues { it.isNotEmpty() }
}

private fun Context.scheduleWidgets(initial:Boolean) {
    val scheduler=getSystemService(JobScheduler::class.java)
    if(widgets().isEmpty()) {
        scheduler.cancel(PERIODIC)
        scheduler.cancel(INITIAL)
        return
    }
    val prefs=getSharedPreferences("weather",0)
    val interval=WidgetStyle.decode(prefs.getString("widgets",null)).minutes*60000L
    fun job(id:Int)=JobInfo.Builder(id,ComponentName(this,WidgetJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
    if(scheduler.getPendingJob(PERIODIC)?.intervalMillis!=interval)
        scheduler.schedule(job(PERIODIC).setPeriodic(interval).setPersisted(true).build())
    if(initial && System.currentTimeMillis()-maxOf(prefs.getLong("updated",0),prefs.getLong("widgetStamp",0))>interval)
        scheduler.schedule(job(INITIAL).build())
}

private val drawing=Dispatchers.IO.limitedParallelism(1)

fun Context.updateWidgets(reschedule:Boolean=false,finished:()->Unit={}) {
    val app=applicationContext
    CoroutineScope(drawing).launch {
        try {
            if(reschedule) app.scheduleWidgets(true)
            app.renderWidgets()
        } finally { finished() }
    }
}

private fun Context.renderWidgets() {
    val active=widgets()
    if(active.isEmpty()) return
    val prefs=getSharedPreferences("weather",0)
    val snapshot=prefs.all
    val style=WidgetStyle.decode(snapshot["widgets"] as? String)
    val units=Appearance.decode(snapshot["appearance"] as? String).units
    val city=snapshot["name"] as? String ?: "Костанай"
    val stamp=snapshot["updated"] as? Long ?: 0L
    val widgetStamp=snapshot["widgetStamp"] as? Long ?: 0L
    val raw=snapshot[if(widgetStamp>stamp) "widgetCache" else "cache"] as? String
    val data=raw?.let { runCatching { OpenMeteo.decode(it) }.getOrNull() }
    val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE)
    val manager=AppWidgetManager.getInstance(this)
    val display=resources.displayMetrics
    active.forEach { (kind,ids) ->
        val maxScale=widgetScale(kind,display.widthPixels,display.heightPixels)
        for(scale in maxScale downTo 1) {
            val view=RemoteViews(packageName,R.layout.widget)
            val bitmap=widgetBitmap(kind,city,data,maxOf(stamp,widgetStamp),units,style,scale)
            view.setImageViewBitmap(R.id.forecast_widget,bitmap)
            view.setContentDescription(R.id.forecast_widget,"$city · ${units.temp(data?.now?.temp).deg()} · Открыть прогноз")
            view.setOnClickPendingIntent(R.id.forecast_widget,open)
            try {
                manager.updateAppWidget(ids,view)
                break
            } catch(_:IllegalArgumentException) {
                // Some launchers use a smaller bitmap budget than the current display size suggests.
            }
        }
    }
}

abstract class WeatherWidget:AppWidgetProvider() {
    override fun onUpdate(context:Context,manager:AppWidgetManager,ids:IntArray) {
        val pending=goAsync()
        context.updateWidgets(true) { pending.finish() }
    }
    override fun onDisabled(context:Context) { context.scheduleWidgets(false) }
}
class NowWidget:WeatherWidget()
class HoursWidget:WeatherWidget()
class DaysWidget:WeatherWidget()

class WidgetJob:JobService() {
    private val tasks=mutableMapOf<Int,Job>()
    override fun onStopJob(params:JobParameters):Boolean {
        tasks.remove(params.jobId)?.cancel()
        return false
    }
    override fun onStartJob(params:JobParameters):Boolean {
        if(widgets().isEmpty()) return false
        val prefs=getSharedPreferences("weather",0)
        fun place()=City(prefs.getString("name",null) ?: "Костанай",
            prefs.getString("lat",null)?.toDoubleOrNull() ?: 53.21435,
            prefs.getString("lon",null)?.toDoubleOrNull() ?: 63.62463)
        fun source()=ForecastModel.entries.find { it.api==prefs.getString("forecastModel",null) } ?: ForecastModel.AUTO
        val city=place()
        val mode=source()
        val start=System.currentTimeMillis()
        tasks[params.jobId]=CoroutineScope(Dispatchers.Main).launch {
            try {
                val raw=withContext(Dispatchers.IO) {
                    OpenMeteo.fetch(city,mode).also { OpenMeteo.decode(it) }
                }
                if(city==place() && mode==source() && prefs.getLong("updated",0)<start) {
                    prefs.edit().putString("widgetCache",raw).putLong("widgetStamp",System.currentTimeMillis()).apply()
                    withContext(drawing) { renderWidgets() }
                }
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { /* Keep the last successful forecast and its timestamp. */ }
            finally { if(isActive) {
                tasks.remove(params.jobId)
                jobFinished(params,false)
            } }
        }
        return true
    }
}
