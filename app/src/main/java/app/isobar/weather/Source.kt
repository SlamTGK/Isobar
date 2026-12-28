package app.isobar.weather

import android.app.Application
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
    AUTO("Авто","best_match"), GFS("GFS","gfs_global"), ECMWF("ECMWF","ecmwf_ifs025");

    fun suffix(city: City) = if(this==AUTO) ":${city.key}" else ":$api:${city.key}"
}

data class Report(val raw: String,val forecast: Forecast,val stamp: Long)

interface WeatherSource {
    fun search(query: String): List<City>
    fun fetch(city: City, model: ForecastModel): String
    fun decode(raw: String): Forecast
}

object OpenMeteo : WeatherSource {
    internal fun get(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 12000
        return try { connection.inputStream.bufferedReader().use { it.readText() } }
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
            "&current=$fields,uv_index&hourly=$fields,precipitation_probability,uv_index" +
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
                n("visibility"), sunlight[time.toLocalDate()],value("snow_depth")?.times(100),value("soil_temperature_0cm"))
        }
        val h = json.getJSONObject("hourly")
        val hours = List(h.getJSONArray("time").length()) { read(h, it) }
        require(hours.size >= 24)
        return Forecast(read(json.getJSONObject("current")), hours)
    }
}

class ScreenModel(app: Application) : AndroidViewModel(app) {
    val prefs = app.getSharedPreferences("weather", 0)
    val source: WeatherSource = OpenMeteo
    var city by mutableStateOf(City(prefs.getString("name", null) ?: "Костанай",
        prefs.getString("lat", null)?.toDouble() ?: 53.21435,
        prefs.getString("lon", null)?.toDouble() ?: 63.62463, prefs.getString("region",null).orEmpty()))
    var favorites by mutableStateOf(runCatching {
        val saved = JSONArray(prefs.getString("favorites",null) ?: return@runCatching listOf(city))
        List(saved.length()) { i ->
            val c = saved.getJSONObject(i)
            City(c.getString("name"),c.getDouble("lat"),c.getDouble("lon"),c.optString("region"))
        }
    }.getOrElse { listOf(city) })
        private set
    var retryCity = city
    var selectedModel by mutableStateOf(ForecastModel.entries.firstOrNull {
        it.api==prefs.getString("forecastModel",null)
    } ?: ForecastModel.AUTO)
        private set
    var retryModel = selectedModel
    var reports by mutableStateOf<Map<ForecastModel,Report>>(emptyMap())
        private set
    var comparing by mutableStateOf(false)
    private var comparisonJob: Job?=null
    var data by mutableStateOf<Forecast?>(null)
    var loading by mutableStateOf(false)
    var message by mutableStateOf("")
    var updated by mutableLongStateOf(prefs.getLong("updated", 0))
    var demoMode by mutableStateOf(false)

    init {
        if (!prefs.contains("favorites")) saveFavorites()
        refresh(city, true)
    }

    fun toggleFavorite(place: City) {
        favorites = favorites.toggled(place)
        saveFavorites()
        val edit = prefs.edit()
        if (favorites.none { it.key==place.key }) {
            ForecastModel.entries.forEach { mode ->
                edit.remove("cache${mode.suffix(place)}").remove("updated${mode.suffix(place)}")
            }
        } else if (place.key==city.key) {
            edit.putString("cache${selectedModel.suffix(place)}",prefs.getString("cache",null))
                .putLong("updated${selectedModel.suffix(place)}",updated)
        }
        edit.apply()
    }

    private fun saveFavorites() {
        val saved = JSONArray()
        favorites.forEach {
            saved.put(JSONObject().put("name",it.name).put("lat",it.lat).put("lon",it.lon).put("region",it.region))
        }
        prefs.edit().putString("favorites",saved.toString()).apply()
    }

    private fun display(place: City, report: Report, mode: ForecastModel) {
        val (raw,forecast,stamp)=report
        val changed=city.key!=place.key || selectedModel!=mode
        if (place.key!=city.key) reports=emptyMap()
        selectedModel=mode
        reports=reports+(mode to report)
        city=place
        data=forecast
        updated=stamp
        val edit=prefs.edit().putString("cache",raw).putLong("updated",stamp)
            .putString("forecastModel",mode.api)
            .putString("name",place.name).putString("lat",place.lat.toString())
            .putString("lon",place.lon.toString()).putString("region",place.region)
        if(changed || stamp>=prefs.getLong("widgetStamp",0)) edit.remove("widgetStamp").remove("widgetCache")
        if (favorites.any { it.key==place.key }) {
            edit.putString("cache${mode.suffix(place)}",raw).putLong("updated${mode.suffix(place)}",stamp)
        }
        edit.apply()
        getApplication<Application>().updateWidgets()
    }

    fun resumeForecast() {
        if(prefs.getLong("widgetStamp",0)>updated) refresh(initial=true)
        else if(System.currentTimeMillis()-updated !in 0..3599999) refresh()
    }

    private suspend fun cached(suffix: String): Report? = withContext(Dispatchers.IO) {
        val snapshot=prefs.all
        val stamp=snapshot["updated$suffix"] as? Long ?: 0L
        val widgetStamp=snapshot["widgetStamp"] as? Long ?: 0L
        fun decode(key:String,time:Long):Report? {
            val raw=snapshot[key] as? String ?: return null
            return runCatching { Report(raw,source.decode(raw),time) }.getOrNull()
        }
        if(suffix.isEmpty() && widgetStamp>stamp)
            decode("widgetCache",widgetStamp)?.let { return@withContext it }
        decode("cache$suffix",stamp)
    }

    private suspend fun download(place: City,mode: ForecastModel): Report = withContext(Dispatchers.IO) {
        val raw=source.fetch(place,mode)
        val forecast=source.decode(raw)
        require(forecast.now.temp!=null || forecast.hours.any { it.temp!=null })
        Report(raw,forecast,System.currentTimeMillis())
    }

    private fun Report.fresh() = System.currentTimeMillis()-stamp in 0..3599999

    suspend fun overlay(mode: ForecastModel): Forecast? {
        val place=city
        val saved=reports[mode] ?: cached(mode.suffix(place))
        if(saved!=null && saved.fresh() && saved.stamp>=updated-60000) return saved.forecast
        val report=try { download(place,mode) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { return null }
        if(city.key!=place.key) return null
        reports=reports+(mode to report)
        return report.forecast
    }

    fun compare() {
        if (loading || comparing) return
        val place=city
        comparing=true
        comparisonJob=viewModelScope.launch {
            try {
                coroutineScope {
                    ForecastModel.entries.forEach { mode ->
                        launch load@{
                            val saved=reports[mode] ?: cached(mode.suffix(place))
                            if (saved!=null) reports=reports+(mode to saved)
                            if (saved?.fresh()==true) return@load
                            val report=try { download(place,mode) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { return@load }
                            if (mode==selectedModel) display(place,report,mode)
                            else reports=reports+(mode to report)
                        }
                    }
                }
            } finally { comparing=false }
        }
    }

    fun refresh(place: City = city, initial: Boolean = false, mode: ForecastModel=selectedModel) {
        if (loading) return
        comparisonJob?.cancel()
        retryCity=place
        retryModel=mode
        loading = true
        message = ""
        viewModelScope.launch {
            try {
                if (initial || place.key!=city.key || mode!=selectedModel) {
                    val saved=if (initial) cached("") else
                        reports[mode]?.takeIf { city.key==place.key } ?: cached(mode.suffix(place))
                    if (saved!=null) {
                        display(place,saved,mode)
                        if (saved.forecast.now.sun!=null && saved.raw.contains("\"snow_depth\"") && saved.fresh()) return@launch
                    }
                }
                display(place,download(place,mode),mode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Не удалось обновить прогноз: ${place.name} · ${mode.label}"
            } finally { loading = false }
        }
    }
}
