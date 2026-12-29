package app.isobar.weather

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import kotlin.math.*

internal data class Estimate(val model:ForecastModel,val issued:Long,val target:Long,val lead:Int,val temp:Double)
internal data class Observation(val station:String,val time:Long,val temp:Double,val distance:Double)
internal data class Score(val model:ForecastModel,val error:Double,val count:Int)

internal fun scores(samples:List<Estimate>,observed:List<Observation>,lead:Int,now:Long):List<Score> {
    val readings=observed.filter { it.time in now-30*86400L..now }.sortedBy { it.time }
    if(readings.isEmpty()) return emptyList()
    fun nearest(target:Long):Observation? {
        val index=readings.binarySearchBy(target) { it.time }
        if(index>=0) return readings[index]
        val after=-index-1
        val left=readings.getOrNull(after-1)
        val right=readings.getOrNull(after)
        val best=when {
            left==null -> right
            right==null -> left
            target-left.time<=right.time-target -> left
            else -> right
        }
        return best?.takeIf { abs(it.time-target)<=900 }
    }
    return samples.filter { it.lead==lead && it.target in now-30*86400L..now &&
        it.target-it.issued in lead*3600L until (lead+1)*3600L }
        .distinctBy { it.model to it.target }.groupBy { it.model }.mapNotNull { (model,items) ->
            val errors=items.mapNotNull { item ->
                nearest(item.target)?.let { abs(item.temp-it.temp) }
            }
            if(errors.isEmpty()) null else Score(model,errors.average(),errors.size)
        }.sortedBy { it.error }
}

private fun observations(city:City):List<Observation> {
    val dx=(.25/cos(Math.toRadians(city.lat))).coerceIn(.25,2.0)
    val box=listOf(max(-90.0,city.lat-.25),max(-180.0,city.lon-dx),
        min(90.0,city.lat+.25),min(180.0,city.lon+dx)).joinToString(",") { String.format(java.util.Locale.US,"%.2f",it) }
    val raw=OpenMeteo.get("https://aviationweather.gov/api/data/metar?bbox=$box&format=json&hours=48")
    val rows=JSONArray(raw.ifBlank { "[]" })
    return (0 until rows.length()).mapNotNull {
        val r=rows.getJSONObject(it)
        val km=distanceKm(city,r.optDouble("lat"),r.optDouble("lon"))
        val temp=r.optDouble("temp")
        if(km in 0.0..25.0 && temp.isFinite())
            Observation(r.getString("icaoId"),r.getLong("obsTime"),temp,km) else null
    }
}

private val leads=listOf(6,24,48)
private data class History(val rows:List<List<Score>>,val station:Observation?,val offline:Boolean)
private val historyLock=Mutex()

private fun history(model:ScreenModel,city:City,reports:Map<ForecastModel,Report>):History {
    val prefs=model.getApplication<android.app.Application>().getSharedPreferences("scores",0)
    val now=System.currentTimeMillis()/1000
    val key=city.key
    val prior=prefs.getStringSet("f$key",null).orEmpty().mapNotNull { row ->
        runCatching {
            val v=row.split('|')
            Estimate(ForecastModel.valueOf(v[0]),v[1].toLong(),v[2].toLong(),v[3].toInt(),v[4].toDouble())
        }.getOrNull()?.takeIf { it.temp.isFinite() }
    }
    val fresh=reports.flatMap { (mode,report) ->
        val issued=report.stamp/1000
        leads.mapNotNull { lead ->
            val start=issued+lead*3600
            report.forecast.hours.firstOrNull { it.time.toEpochSecond() in start until start+3600 }
                ?.let { w -> w.temp?.let { Estimate(mode,issued,w.time.toEpochSecond(),lead,it) } }
        }
    }
    val samples=(prior+fresh).filter { it.target>=now-30*86400 }.distinctBy { Triple(it.target,it.model,it.lead) }
    val saved=prefs.getStringSet("o$key",null).orEmpty().mapNotNull { row ->
        runCatching {
            val v=row.split('|')
            Observation(v[0],v[1].toLong(),v[2].toDouble(),v[3].toDouble())
        }.getOrNull()?.takeIf { it.temp.isFinite() && it.distance in 0.0..25.0 }
    }
    val edit=prefs.edit()
    val new=if(now-prefs.getLong(key,0) in 0..1799) emptyList() else
        runCatching { observations(city).also { edit.putLong(key,now) } }.getOrNull()
    val all=(new.orEmpty()+saved).filter { it.time in now-30*86400L..now }.distinctBy { it.station to it.time }
    val station=all.minByOrNull { it.distance }?.station
    val readings=all.filter { it.station==station }
    edit.putStringSet("f$key",samples.map { "${it.model}|${it.issued}|${it.target}|${it.lead}|${it.temp}" }.toSet())
        .putStringSet("o$key",readings.map { "${it.station}|${it.time}|${it.temp}|${it.distance}" }.toSet()).apply()
    return History(leads.map { scores(samples,readings,it,now) },readings.firstOrNull(),new==null)
}

@Composable
fun AccuracyPanel(model:ScreenModel,units:Units) {
    val city=model.city
    var h by remember(city) { mutableStateOf<History?>(null) }
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(city,model.comparing,model.reports) {
        if(!model.comparing && model.reports.isNotEmpty()) {
            val reports=model.reports
            h=withContext(Dispatchers.IO) { historyLock.withLock { history(model,city,reports) } }
        }
    }
    Text("Средняя абсолютная ошибка · 30 дней")
    Choices(leads.map { "За $it ч" },index) { index=it }
    val state=h
    if(state==null) Text("Собираем данные…")
    else {
        val station=state.station
        if(state.offline) Text("Не удалось обновить наблюдения.")
        if(station==null) {
            if(!state.offline) Text("Нет наблюдений METAR в радиусе 25 км.")
        }
        else {
            Text("${station.station} · ${station.distance.roundToInt()} км · NOAA METAR",color=MaterialTheme.colorScheme.primary)
            val rows=state.rows[index]
            if(rows.isEmpty()) Text("Пока нет совпадений. Откройте сравнение ещё раз после срока прогноза.")
            rows.forEach {
                val value=String.format(ru,"%.1f",it.error*if(units.fahrenheit) 1.8 else 1.0)
                Text("${it.model.label}   $value ${units.degrees}   ·   замеров: ${it.count}")
            }
        }
        Text("Сохраняем прогнозы при сравнении. Срок считается от загрузки. Время замера ±15 мин. У аэропорта и в городе температура может отличаться.",fontSize=12.sp,lineHeight=16.sp)
    }
    HorizontalDivider(Modifier.padding(vertical=4.dp))
}
