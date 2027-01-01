package app.isobar.weather

import android.app.Application
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONArray
import java.net.*
import java.time.*
import kotlin.math.roundToInt

data class City(val name: String, val lat: Double, val lon: Double, val region: String = "") {
    val key get() = "$lat,$lon"
}

internal fun savedCity(name:String?,lat:String?,lon:String?)=City(name ?: "Костанай",
    lat?.toDoubleOrNull() ?: 53.21435,lon?.toDoubleOrNull() ?: 63.62463)

internal fun SharedPreferences.place()=savedCity(getString("name",null),getString("lat",null),getString("lon",null))
internal fun SharedPreferences.source():ForecastModel {
    val api=getString("forecastModel",null)
    return ForecastModel.entries.find { it.api==api } ?: ForecastModel.AUTO
}

internal fun parseCities(json:String):List<City> {
    val array=JSONArray(json)
    return List(array.length()) { i ->
        val obj=array.getJSONObject(i)
        City(obj.getString("name"),obj.getDouble("lat"),obj.getDouble("lon"),obj.optString("region")).also {
            require(it.name.isNotBlank() && it.name.length<=512 && it.lat in -90.0..90.0 && it.lon in -180.0..180.0)
        }
    }
}
internal fun SharedPreferences.cities()=runCatching { parseCities(getString("favorites",null) ?: "[]") }.getOrDefault(emptyList())

fun List<City>.neighbor(current: City, forward: Boolean): City? {
    if (isEmpty()) return null
    val i = indexOfFirst { it.key == current.key }
    if (i < 0) return if (forward) first() else last()
    if (size == 1) return null
    return get((i + if (forward) 1 else size-1) % size)
}

fun List<City>.toggled(place: City): List<City> =
    if (any { it.key==place.key }) filterNot { it.key==place.key } else this + place

enum class ForecastModel(val label: String,val api: String) {
    AUTO("Open-Meteo","best_match"), GFS("GFS","gfs_global"), ECMWF("ECMWF","ecmwf_ifs025"),
    ICON("ICON","icon_global"), GEM("GEM","gem_global"), ARPEGE("ARPEGE","meteofrance_arpege_world"),
    MET("MET.no","metno_seamless");

    fun suffix(city: City) = if(this==AUTO) ":${city.key}" else ":$api:${city.key}"
}

data class Report(val raw: String,val forecast: Forecast,val stamp: Long)

internal const val BACKGROUND_REUSE_MS=5*60000L
internal fun Map<String,*>.cacheStamp(suffix:String)=
    maxOf(this["updated$suffix"] as? Long ?: 0L,this["widgetStamp$suffix"] as? Long ?: 0L)

internal fun Map<String,*>.cachedReport(suffix:String,existing:Report?=null,
                                        decode:(String)->Forecast=OpenMeteo::decode):Report? {
    val appStamp=this["updated$suffix"] as? Long ?: 0L
    val widgetStamp=this["widgetStamp$suffix"] as? Long ?: 0L
    fun read(key:String,stamp:Long):Report? {
        if(existing!=null && existing.stamp>=stamp) return existing
        val raw=this["$key$suffix"] as? String ?: return null
        return runCatching { Report(raw,decode(raw),stamp) }.getOrNull()
    }
    if(widgetStamp>appStamp) read("widgetCache",widgetStamp)?.let { return it }
    return read("cache",appStamp) ?: existing
}

// The widget can be newer than the last report displayed in the app.
internal fun Map<String,*>.previousUpdate(currentStamp:Long,decode:(String)->Forecast):Report? {
    for(suffix in listOf("","Previous")) {
        val stamp=this["updated$suffix"] as? Long ?: continue
        if(stamp<=0 || stamp>=currentStamp) continue
        val raw=this["cache$suffix"] as? String ?: continue
        val forecast=runCatching { decode(raw) }.getOrNull() ?: continue
        return Report(raw,forecast,stamp)
    }
    return null
}

internal fun Map<String,*>.restoreReports(suffix:String,existing:Report?,decode:(String)->Forecast):Pair<Report?,Report?> {
    val current=cachedReport("",existing,decode)
    val stamp=this["updated"] as? Long ?: 0L
    if(current==null) {
        val favorite=cachedReport(suffix,null,decode)
        val old=previousUpdate(if(stamp>0) stamp else Long.MAX_VALUE,decode)
        val best=listOfNotNull(favorite,old).maxByOrNull { it.stamp }
        return best to old?.takeIf { best!=null && it.stamp<best.stamp }
    }
    if(existing!=null) return current to null
    val features=Features.decode(this["features"] as? String)
    val loadOld=current.stamp>stamp || Feature.PREVIOUS in features || Feature.BRIEF in features
    return current to if(loadOld) previousUpdate(current.stamp,decode) else null
}

internal fun Report.fresh(now:Long=System.currentTimeMillis()):Boolean {
    val time=forecast.now.time
    return now-stamp in 0..3599999 && time.toLocalDate()==Instant.ofEpochMilli(now).atZone(time.zone).toLocalDate()
}

interface WeatherSource {
    fun search(query: String): List<City>
    fun fetch(city: City, model: ForecastModel): String
    fun decode(raw: String): Forecast
}

// The screen and JobServices share a process. Keep no Activity or service references.
internal val forecasts=ForecastDownloads(CoroutineScope(SupervisorJob()+Dispatchers.IO),OpenMeteo)

internal class ForecastDownloads(private val scope:CoroutineScope,private val source:WeatherSource) {
    private val active=mutableMapOf<Pair<String,ForecastModel>,Deferred<Report>>()
    private val recent=linkedMapOf<Pair<String,ForecastModel>,Report>()

    suspend fun get(place:City,mode:ForecastModel,reuse:Boolean=false):Report {
        val key=place.key to mode
        val task=synchronized(active) {
            active[key]?.takeUnless { it.isCompleted }?.let { return@synchronized it }
            val now=System.currentTimeMillis()
            recent.entries.removeAll { now-it.value.stamp !in 0L until BACKGROUND_REUSE_MS }
            if(reuse) recent[key]?.takeIf { it.fresh(now) }?.let { return it }
            scope.async(Dispatchers.IO,start=CoroutineStart.LAZY) {
                val raw=source.fetch(place,mode)
                val result=Report(raw,source.decode(raw),System.currentTimeMillis())
                synchronized(active) {
                    recent.remove(key)
                    recent[key]=result
                    if(recent.size>ForecastModel.entries.size) recent.remove(recent.keys.first())
                }
                result
            }.also { job ->
                active[key]=job
                job.invokeOnCompletion { synchronized(active) { active.remove(key,job) } }
            }
        }
        return task.await()
    }
}

internal class HttpFailure(val code:Int,val retryAfter:Long?):java.io.IOException("HTTP $code")

internal fun retryDelay(error:Exception,attempt:Int):Long? {
    if(attempt !in 0..1 || error !is java.io.IOException || error is javax.net.ssl.SSLException) return null
    val pause=if(attempt==0) 5000L else 20000L
    if(error !is HttpFailure) return pause
    if(error.code !in listOf(408,429,500,502,503,504)) return null
    val minimum=if(error.code==429) 60000L else pause
    return maxOf(minimum,error.retryAfter ?: 0L).takeIf { it<=120000 }
}

internal data class Retry(val attempt:Int,val delayMillis:Long)

object OpenMeteo : WeatherSource {
    internal fun get(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 12000
        connection.setRequestProperty("User-Agent","IsobarAndroid (+https://github.com/SlamTGK/Isobar)")
        return try {
            val status=connection.responseCode
            if(status>=400) {
                val header=connection.getHeaderField("Retry-After")
                val after=header?.toLongOrNull()?.coerceIn(0,121)?.times(1000)
                    ?: header?.let { connection.getHeaderFieldDate("Retry-After",Long.MAX_VALUE)-System.currentTimeMillis() }
                throw HttpFailure(status,after)
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        }
        finally { connection.disconnect() }
    }

    override fun search(query: String): List<City> {
        val name = URLEncoder.encode(query, "UTF-8")
        val list = JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?name=$name&language=ru&count=8"))
            .optJSONArray("results") ?: return emptyList()
        return List(list.length()) {
            val c = list.getJSONObject(it)
            City(c.getString("name"), c.getDouble("latitude"), c.getDouble("longitude"),
                listOf(c.optString("admin1"), c.optString("country")).filter(String::isNotEmpty).joinToString(", "))
        }
    }

    override fun fetch(city: City, model: ForecastModel): String {
        val fields = "temperature_2m,apparent_temperature,weather_code,wind_speed_10m," +
            "wind_direction_10m,relative_humidity_2m,precipitation,cloud_cover," +
            "surface_pressure,wind_gusts_10m,dew_point_2m,visibility,snow_depth,soil_temperature_0cm"
        return get("https://api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}" +
            "&current=$fields,uv_index&hourly=$fields,precipitation_probability,uv_index,snowfall,rain,showers" +
            "&daily=sunrise,sunset,daylight_duration&past_days=2" +
            "&timezone=auto&wind_speed_unit=ms&forecast_days=16&timeformat=unixtime&models=${model.api}")
    }

    override fun decode(raw: String): Forecast {
        val json = JSONObject(raw)
        val zone = runCatching { ZoneId.of(json.getString("timezone")) }
            .getOrElse { ZoneOffset.ofTotalSeconds(json.getInt("utc_offset_seconds")) }
        val daily = json.optJSONObject("daily")
        val sunlight = mutableMapOf<LocalDate,Daylight>()
        if (daily != null) {
            val times = daily.getJSONArray("time")
            for (i in 0 until times.length()) {
                fun number(key: String) = daily.optJSONArray(key)?.optDouble(i)?.takeIf { it.isFinite() }
                fun clock(key: String) = number(key)?.let {
                    Instant.ofEpochSecond(it.toLong()).atZone(zone).toLocalTime()
                }
                val duration = number("daylight_duration")?.div(60)?.roundToInt()
                // Use the middle of the local day to tolerate a DST offset change.
                val date = Instant.ofEpochSecond(times.getLong(i)+43200).atZone(zone).toLocalDate()
                sunlight[date] = Daylight(clock("sunrise"),clock("sunset"),duration)
            }
        }
        fun read(obj: JSONObject, index: Int = -1): Weather {
            fun value(k: String) = (if (index < 0) obj.optDouble(k)
                else obj.optJSONArray(k)?.optDouble(index))?.takeIf { it.isFinite() }
            fun n(k: String) = value(k)?.roundToInt()
            val time = Instant.ofEpochSecond(requireNotNull(value("time")).toLong()).atZone(zone)
            return Weather(time,
                value("temperature_2m"), value("apparent_temperature"), n("weather_code"), value("wind_speed_10m"),
                n("wind_direction_10m"), n("relative_humidity_2m"), value("precipitation"),
                n("precipitation_probability"), n("cloud_cover"), n("uv_index"),
                value("surface_pressure"), value("wind_gusts_10m"), value("dew_point_2m"),
                n("visibility"), sunlight[time.toLocalDate()],value("snow_depth")?.times(100),value("soil_temperature_0cm"),
                value("snowfall"),listOfNotNull(value("rain"),value("showers")).takeIf { it.isNotEmpty() }?.sum())
        }
        val h = json.getJSONObject("hourly")
        val hours = List(h.getJSONArray("time").length()) { read(h, it) }
        val current=read(json.getJSONObject("current"))
        require(hours.size>=24 && hours.any { it.time>=current.time && it.temp!=null })
        require((1 until hours.size).all { hours[it].time>hours[it-1].time })
        return Forecast(current, hours)
    }
}

class ScreenModel(app: Application) : AndroidViewModel(app) {
    val prefs = app.getSharedPreferences("weather", 0)
    val source: WeatherSource = OpenMeteo
    private val downloads=forecasts
    var city by mutableStateOf(prefs.place().copy(region=prefs.getString("region",null).orEmpty()))
        private set
    var favorites by mutableStateOf(runCatching {
        parseCities(prefs.getString("favorites",null) ?: return@runCatching listOf(city))
    }.getOrElse { listOf(city) })
        private set
    var retryCity = city
    var selectedModel by mutableStateOf(prefs.source())
        private set
    var retryModel = selectedModel
    internal var retry by mutableStateOf<Retry?>(null)
        private set
    var reports by mutableStateOf<Map<ForecastModel,Report>>(emptyMap())
        private set
    var comparing by mutableStateOf(false)
    private var comparisonJob: Job?=null
    var data by mutableStateOf<Forecast?>(null)
    var previousReport by mutableStateOf<Report?>(null)
        private set
    var loading by mutableStateOf(false)
    var message by mutableStateOf("")
    var updated by mutableLongStateOf(prefs.getLong("updated", 0))
    var demoMode by mutableStateOf(false)
    var personalRevision by mutableIntStateOf(0)

    init {
        if (!prefs.contains("favorites")) prefs.edit().putString("favorites",encodedFavorites()).apply()
        refresh(city, true)
    }

    fun toggleFavorite(place: City) {
        favorites = favorites.toggled(place)
        val edit = prefs.edit().putString("favorites",encodedFavorites())
        if (favorites.none { it.key==place.key }) {
            ForecastModel.entries.forEach { mode ->
                edit.remove("cache${mode.suffix(place)}").remove("updated${mode.suffix(place)}")
            }
            val plan=Schedule.decode(prefs.getString("schedule",null))
            if(place.key in plan.extra) edit.putString("schedule",plan.copy(extra=plan.extra-place.key).encode())
            for((key,value) in prefs.all) if(key.startsWith("instance:")) {
                val style=WidgetStyle.decode(value as? String)
                if(style.city==place.key) edit.putString(key,style.copy(city="").encode())
            }
        } else if (place.key==city.key) {
            edit.putString("cache${selectedModel.suffix(place)}",prefs.getString("cache",null))
                .putLong("updated${selectedModel.suffix(place)}",updated)
        }
        edit.apply()
        getApplication<Application>().updateWidgets(true)
    }

    private fun encodedFavorites():String {
        val saved = JSONArray()
        favorites.forEach {
            saved.put(JSONObject().put("name",it.name).put("lat",it.lat).put("lon",it.lon).put("region",it.region))
        }
        return saved.toString()
    }

    private fun display(place: City, report: Report, mode: ForecastModel) {
        val (raw,forecast,stamp)=report
        val changed=city.key!=place.key || selectedModel!=mode
        val oldCity=city
        val oldModel=selectedModel
        val edit=prefs.edit()
        if(changed || stamp<updated && stamp<=prefs.getLong("updatedPrevious",0)) {
            previousReport=null
            edit.remove("cachePrevious").remove("updatedPrevious")
        } else if(stamp>updated) {
            val previous=reports[mode] ?: previousReport
            if(previous!=null && previous.stamp<stamp) {
                previousReport=previous
                edit.putString("cachePrevious",previous.raw).putLong("updatedPrevious",previous.stamp)
            }
        }
        if (place.key!=city.key) reports=emptyMap()
        selectedModel=mode
        reports=reports+(mode to report)
        city=place
        data=forecast
        updated=stamp
        val app=getApplication<Application>()
        val journal=Journal.get(app)
        if(Feature.ACCURACY in Features.decode(prefs.getString("features",null)) &&
            journal.options.getBoolean("refresh",false) && journal.options.getInt("personal:${place.key}",0)==0 &&
            !comparing && report.fresh()) {
            val available=availableModels()
            val cache=reports
            viewModelScope.launch(Dispatchers.IO) {
                try { journal.update(place,available,cache,mode,true) }
                catch(e:CancellationException) { throw e } catch(_:Exception) { /* retry on next refresh */ }
            }
        }
        edit.putString("cache",raw).putLong("updated",stamp)
            .putString("forecastModel",mode.api)
            .putString("name",place.name).putString("lat",place.lat.toString())
            .putString("lon",place.lon.toString()).putString("region",place.region)
        val backgroundStamp=prefs.getLong("widgetStamp",0)
        if(changed && backgroundStamp>prefs.getLong("updated",0) && favorites.any { it.key==oldCity.key }) {
            val oldSuffix=oldModel.suffix(oldCity)
            prefs.getString("widgetCache",null)?.let {
                edit.putString("cache$oldSuffix",it).putLong("updated$oldSuffix",backgroundStamp)
            }
        }
        if(changed || stamp>=backgroundStamp) edit.remove("widgetStamp").remove("widgetCache")
        if (favorites.any { it.key==place.key }) {
            edit.putString("cache${mode.suffix(place)}",raw).putLong("updated${mode.suffix(place)}",stamp)
        }
        edit.apply()
        getApplication<Application>().updateWidgets(reschedule=changed)
        if(Schedule.decode(prefs.getString("schedule",null)).status)
            getApplication<Application>().showTemperature(forecast,place,Appearance.decode(prefs.getString("appearance",null)).units,stamp)
    }

    fun resumeForecast() {
        if(prefs.getLong("widgetStamp",0)>updated) refresh(initial=true)
        else if(reports[selectedModel]?.fresh()!=true && (retry==null || Feature.RETRY !in Features.decode(prefs.getString("features",null))))
            refresh()
    }

    private suspend fun cached(suffix:String,existing:Report?=null):Report? = withContext(Dispatchers.IO) {
        prefs.all.cachedReport(suffix,existing,source::decode)
    }

    internal fun hasPreviousUpdate()=previousReport!=null ||
        prefs.getLong("updatedPrevious",0L) in 1L until updated && prefs.contains("cachePrevious")

    internal suspend fun loadPreviousUpdate() {
        if(previousReport!=null || !hasPreviousUpdate()) return
        val stamp=updated
        val place=city.key
        val mode=selectedModel
        val previous=withContext(Dispatchers.IO) { prefs.all.previousUpdate(stamp,source::decode) }
        if(updated==stamp && city.key==place && selectedModel==mode && previousReport==null)
            previousReport=previous
    }

    suspend fun overlay(mode: ForecastModel): Forecast? {
        val place=city
        val saved=cached(mode.suffix(place),reports[mode])
        if(city.key!=place.key) return null
        if(saved!=null && saved.fresh() && saved.stamp>=updated-60000) {
            if(saved.stamp>(reports[mode]?.stamp ?: 0)) reports=reports+(mode to saved)
            return saved.forecast
        }
        val report=try { downloads.get(place,mode) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { return null }
        if(city.key!=place.key) return null
        reports=reports+(mode to report)
        return report.forecast
    }

    fun compare(force:Boolean=false) {
        if (loading || comparing) return
        if(!force && message.isNotEmpty() && retryCity.key==city.key && retryModel==selectedModel) return
        val place=city
        comparing=true
        comparisonJob=viewModelScope.launch {
            try {
                val target=data?.now?.time?.toInstant()
                val models=availableModels()
                val journal=Journal.get(getApplication())
                val main=selectedModel
                val memory=reports
                val savedReports=withContext(Dispatchers.IO) {
                    val snapshot=prefs.all
                    models.associateWith { mode ->
                        val best=listOfNotNull(memory[mode],journal.cached(place,mode)).maxByOrNull { it.stamp }
                        snapshot.cachedReport(if(mode==main) "" else mode.suffix(place),best,source::decode)
                    }
                }
                val aligned=target!=null && savedReports.values.all { it!=null && it.fresh() && it.forecast.now.time.toInstant()==target }
                val sync=target==null || !aligned && epoch()-target.epochSecond>=900
                coroutineScope {
                    models.forEach { mode ->
                        launch load@{
                            val saved=savedReports[mode]
                            if(saved!=null && saved.stamp>(reports[mode]?.stamp ?: 0)) {
                                if(mode==selectedModel) display(place,saved,mode)
                                else reports=reports+(mode to saved)
                            }
                            // An automatic comparison immediately after refresh must not rotate the
                            // main forecast a second time just because other models are out of sync.
                            if (!force && saved?.fresh()==true && saved.forecast.now.time.toInstant()==target &&
                                (!sync || System.currentTimeMillis()-saved.stamp<60000)) return@load
                            val report=try { downloads.get(place,mode) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { return@load }
                            if (mode==selectedModel) {
                                display(place,report,mode)
                                if(retryCity.key==place.key && retryModel==mode) {
                                    message=""
                                    retry=null
                                }
                            } else reports=reports+(mode to report)
                        }
                    }
                }
            } finally { comparing=false }
        }
    }

    fun availableModels(features:Features=Features.decode(prefs.getString("features",null))):List<ForecastModel> {
        return if(Feature.MODELS in features) ForecastModel.entries
            else ForecastModel.entries.filter { it.ordinal<3 || it==selectedModel }
    }

    fun refresh(place: City = city, initial: Boolean = false, mode: ForecastModel=selectedModel,attempt:Int=0) {
        if (loading) return
        comparisonJob?.cancel()
        retryCity=place
        retryModel=mode
        retry=null
        loading = true
        message = ""
        viewModelScope.launch {
            try {
                if (initial || place.key!=city.key || mode!=selectedModel) {
                    val existing=reports[mode]?.takeIf { city.key==place.key }
                    val saved=if(initial) {
                        // Read both visible runs from one snapshot, including a newer widget update.
                        val (restored,widgetStamp)=withContext(Dispatchers.IO) {
                            val snapshot=prefs.all
                            snapshot.restoreReports(mode.suffix(place),existing,source::decode) to
                                (snapshot["widgetStamp"] as? Long ?: 0L)
                        }
                        val (current,old)=restored
                        // A newer, unreadable widget entry would trigger another restore on
                        // every resume. Keep any update that arrived during decoding.
                        if(widgetStamp>(current?.stamp ?: 0L) && prefs.getLong("widgetStamp",0)==widgetStamp) {
                            prefs.edit().remove("widgetCache").remove("widgetStamp").apply()
                        }
                        if(data==null) previousReport=old
                        current
                    } else cached(mode.suffix(place),existing)
                    if (saved!=null) {
                        val recovered=initial && saved.stamp<updated
                        display(place,saved,mode)
                        if (!recovered && saved.forecast.now.sun!=null && saved.raw.contains("\"snow_depth\"") && saved.fresh()) return@launch
                    }
                }
                display(place,downloads.get(place,mode),mode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Не удалось обновить прогноз: ${place.name} · ${mode.label}"
                if(place.key==city.key && mode==selectedModel && Feature.RETRY in Features.decode(prefs.getString("features",null)))
                    retry=retryDelay(e,attempt)?.let { Retry(attempt+1,it) }
            } finally { loading = false }
        }
    }
}
