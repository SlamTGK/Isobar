package app.isobar.weather

import android.app.PendingIntent
import android.app.job.*
import android.appwidget.*
import android.content.*
import android.widget.RemoteViews
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val PERIODIC=901
private const val INITIAL=902
internal val providers=mapOf(WidgetKind.NOW to NowWidget::class.java,
    WidgetKind.HOURS to HoursWidget::class.java,WidgetKind.DAYS to DaysWidget::class.java,
    WidgetKind.MINI to MiniWidget::class.java,WidgetKind.WIND to WindWidget::class.java,
    WidgetKind.CLOCK to ClockWidget::class.java,WidgetKind.GRAPH to GraphWidget::class.java,
    WidgetKind.STRIP to StripWidget::class.java,WidgetKind.LONG to LongWidget::class.java,
    WidgetKind.STATION to StationWidget::class.java)

internal fun Context.widgets():Map<WidgetKind,IntArray> {
    val manager=AppWidgetManager.getInstance(this)
    return providers.mapValues { manager.getAppWidgetIds(ComponentName(this,it.value)) }
        .filterValues { it.isNotEmpty() }
}

internal fun WidgetStyle.withMetric(name:String?)=widgetMetrics.find { it.name==name }?.let { copy(metric=it) } ?: this

internal fun SharedPreferences.widgetStyle(id:Int)=WidgetStyle.decode(getString("instance:$id",getString("widgets",null)))
    .withMetric(getString("widgetMetric:$id",null))

internal data class WidgetTarget(val city:City,val mode:ForecastModel,val suffix:String)

// Resolve all instances and their caches from the same preferences snapshot.
internal class WidgetConfig(val snapshot:Map<String,*>) {
    private val main=savedCity(snapshot["name"] as? String,snapshot["lat"] as? String,snapshot["lon"] as? String)
    private val model=ForecastModel.entries.find { it.api==snapshot["forecastModel"] } ?: ForecastModel.AUTO
    private val favorites by lazy {
        runCatching { parseCities(snapshot["favorites"] as? String ?: "[]").associateBy { it.key } }.getOrDefault(emptyMap())
    }
    private val common=WidgetStyle.decode(snapshot["widgets"] as? String)
    val interval=common.minutes*60000L
    private val styles=mutableMapOf<Int,WidgetStyle>()
    fun style(id:Int)=styles.getOrPut(id) {
        val raw=snapshot["instance:$id"] as? String
        val style=if(raw==null) common else WidgetStyle.decode(raw).copy(minutes=common.minutes)
        style.withMetric(snapshot["widgetMetric:$id"] as? String)
    }
    fun target(id:Int):WidgetTarget {
        val style=style(id)
        val city=if(style.city.isEmpty()) main else favorites[style.city] ?: main
        val mode=ForecastModel.entries.find { it.api==style.model } ?: model
        val suffix=if(city.key==main.key && mode==model) "" else mode.suffix(city)
        return WidgetTarget(city,mode,suffix)
    }
    fun stamp(suffix:String)=snapshot.cacheStamp(suffix)
}

internal fun SharedPreferences.storeBackground(suffix:String,raw:String,stamp:Long) {
    edit().putString("widgetCache$suffix",raw).putLong("widgetStamp$suffix",stamp).apply()
}

private fun Context.scheduleWidgets(active:Map<WidgetKind,IntArray>,config:WidgetConfig) {
    val scheduler=getSystemService(JobScheduler::class.java)
    val suffixes=active.values.flatMap { it.toList() }.map { config.target(it).suffix }.toSet()
    val edit=getSharedPreferences("weather",0).edit()
    config.snapshot.keys.filter { it.startsWith("widgetCache:") || it.startsWith("widgetStamp:") }.forEach {
        if(it.substring(it.indexOf(':')) !in suffixes) edit.remove(it)
    }
    edit.apply()
    if(active.isEmpty()) {
        scheduler.cancel(PERIODIC)
        scheduler.cancel(INITIAL)
        return
    }
    val interval=config.interval
    fun job(id:Int)=JobInfo.Builder(id,ComponentName(this,WidgetJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
    if(scheduler.getPendingJob(PERIODIC)?.intervalMillis!=interval)
        scheduler.schedule(job(PERIODIC).setPeriodic(interval).setPersisted(true).build())
    if(suffixes.any { System.currentTimeMillis()-config.stamp(it) !in 0L until interval })
        scheduler.schedule(job(INITIAL).build())
}

private val drawing=Dispatchers.IO.limitedParallelism(1)

fun Context.updateWidgets(reschedule:Boolean=false,onlyGraph:Int?=null,finished:()->Unit={}) {
    val app=applicationContext
    CoroutineScope(drawing).launch {
        try {
            val active=app.widgets()
            if(active.isEmpty() && !reschedule) return@launch
            val config=WidgetConfig(app.getSharedPreferences("weather",0).all)
            if(reschedule) app.scheduleWidgets(active,config)
            app.renderWidgets(active,config,onlyGraph)
        } finally { finished() }
    }
}

private fun Context.renderWidgets(active:Map<WidgetKind,IntArray>,config:WidgetConfig,onlyGraph:Int?=null) {
    if(active.isEmpty()) return
    val snapshot=config.snapshot
    val reports=mutableMapOf<String,Report?>()
    val units=Appearance.decode(snapshot["appearance"] as? String).units
    val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE)
    val manager=AppWidgetManager.getInstance(this)
    val display=resources.displayMetrics
    for((kind,ids) in active) for(id in ids) {
        if(onlyGraph!=null && (kind!=WidgetKind.GRAPH || id!=onlyGraph)) continue
        val style=config.style(id)
        val target=config.target(id)
        val city=target.city.name
        val suffix=target.suffix
        if(suffix !in reports) reports[suffix]=snapshot.cachedReport(suffix)
        val report=reports[suffix]
        val data=report?.forecast
        val maxScale=widgetScale(kind,display.widthPixels,display.heightPixels)
        for(scale in maxScale downTo 1) {
            val clock=kind==WidgetKind.CLOCK && data!=null
            val view=RemoteViews(packageName,if(clock) R.layout.widget_clock else R.layout.widget)
            if(clock) {
                view.setTextColor(R.id.clock,if(style.dark) android.graphics.Color.WHITE else android.graphics.Color.BLACK)
                view.setString(R.id.clock,"setTimeZone",data!!.now.time.zone.id)
            }
            val bitmap=widgetBitmap(kind,city,data,report?.stamp ?: 0L,units,style,scale)
            view.setImageViewBitmap(R.id.forecast_widget,bitmap)
            view.setContentDescription(R.id.forecast_widget,"$city · ${units.temp(data?.now?.temp).deg()} · Открыть прогноз")
            if(kind==WidgetKind.GRAPH && data!=null) {
                val cycle=Intent(this,GraphWidget::class.java).setAction("app.isobar.CYCLE").putExtra("widget",id)
                view.setOnClickPendingIntent(R.id.forecast_widget,PendingIntent.getBroadcast(this,id,cycle,PendingIntent.FLAG_IMMUTABLE))
                view.setContentDescription(R.id.forecast_widget,"$city · сменить показатель")
            } else view.setOnClickPendingIntent(R.id.forecast_widget,open)
            try {
                manager.updateAppWidget(id,view)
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
    override fun onDeleted(context:Context,ids:IntArray) {
        val edit=context.getSharedPreferences("weather",0).edit()
        ids.forEach { edit.remove("instance:$it").remove("widgetMetric:$it") }
        edit.apply()
        val pending=goAsync()
        context.updateWidgets(true) { pending.finish() }
    }
    override fun onDisabled(context:Context) {
        val pending=goAsync()
        context.updateWidgets(true) { pending.finish() }
    }
}
class NowWidget:WeatherWidget()
class HoursWidget:WeatherWidget()
class DaysWidget:WeatherWidget()
class MiniWidget:WeatherWidget()
class WindWidget:WeatherWidget()
class StripWidget:WeatherWidget()
class ClockWidget:WeatherWidget()
class StationWidget:WeatherWidget()
class LongWidget:WeatherWidget()
class GraphWidget:WeatherWidget() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action!="app.isobar.CYCLE") return super.onReceive(context,intent)
        val id=intent.getIntExtra("widget",-1)
        if(context.widgets()[WidgetKind.GRAPH]?.contains(id)!=true) return
        val prefs=context.getSharedPreferences("weather",0)
        val style=prefs.widgetStyle(id)
        val next=widgetMetrics[(widgetMetrics.indexOf(style.metric)+1)%widgetMetrics.size]
        prefs.edit().putString("widgetMetric:$id",next.name).apply()
        val pending=goAsync()
        context.updateWidgets(onlyGraph=id) { pending.finish() }
    }
}

class WidgetJob:JobService() {
    private val tasks=mutableMapOf<Int,Job>()
    private val refreshLock=Mutex()
    override fun onStopJob(params:JobParameters):Boolean {
        tasks.remove(params.jobId)?.cancel()
        return false
    }
    override fun onStartJob(params:JobParameters):Boolean {
        val prefs=getSharedPreferences("weather",0)
        tasks[params.jobId]=CoroutineScope(Dispatchers.Main).launch {
            try {
                refreshLock.withLock { refreshTargets(prefs,params.jobId==INITIAL) }
                withContext(drawing) { renderWidgets(widgets(),WidgetConfig(prefs.all)) }
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { /* Keep the last successful forecast and its timestamp. */ }
            finally { if(isActive) {
                tasks.remove(params.jobId)
                jobFinished(params,false)
            } }
        }
        return true
    }

    private suspend fun refreshTargets(prefs:SharedPreferences,initial:Boolean) {
        val ids=widgets().values.flatMap { it.toList() }
        val config=WidgetConfig(prefs.all)
        val minAge=if(initial) config.interval else BACKGROUND_REUSE_MS
        for(id in ids.distinctBy { config.target(it).suffix }) {
            val target=config.target(id)
            val (city,mode,suffix)=target
            val start=System.currentTimeMillis()
            if(start-config.stamp(suffix) in 0L until minAge) continue
            if(WidgetConfig(prefs.all).target(id)!=target) continue
            val raw=try {
                withContext(Dispatchers.IO) { OpenMeteo.fetch(city,mode).also { OpenMeteo.decode(it) } }
            } catch(e:CancellationException) { throw e } catch(_:Exception) { continue }
            val latest=WidgetConfig(prefs.all)
            if(latest.target(id)==target && latest.stamp(suffix)==config.stamp(suffix))
                prefs.storeBackground(suffix,raw,System.currentTimeMillis())
        }
    }
}
