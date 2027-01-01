package app.isobar.weather

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.*

internal fun JSONObject.finite(key:String)=optDouble(key).takeIf { it.isFinite() }
internal fun JSONObject.sample(key:String,i:Int)=optJSONArray(key)?.optDouble(i)?.takeIf { it.isFinite() }
private val pollenNames=mapOf("birch" to "Берёза","alder" to "Ольха","grass" to "Злаки",
    "mugwort" to "Полынь","olive" to "Олива","ragweed" to "Амброзия")
private val stamp=DateTimeFormatter.ofPattern("dd.MM HH:mm")

private fun air(city:City,aqi:Boolean,pollen:Boolean):JSONObject {
    val fields=buildList {
        if(aqi) addAll(listOf("european_aqi","pm2_5","pm10"))
        if(pollen) addAll(pollenNames.keys.map { "${it}_pollen" })
    }
    return JSONObject(OpenMeteo.get("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=${city.lat}"+
        "&longitude=${city.lon}&timeformat=unixtime&past_days=1&forecast_days=5&hourly=${fields.joinToString(",")}"))
        .getJSONObject("hourly")
}

private fun airText(h:JSONObject,time:ZonedDateTime,aqi:Boolean,pollen:Boolean):String {
    val times=h.getJSONArray("time")
    val i=(0 until times.length()).firstOrNull { time.toEpochSecond()-times.getLong(it) in 0..3599 }
        ?: return "Нет данных на выбранное время"
    val lines=mutableListOf<String>()
    if(aqi) {
        fun n(k:String)=h.sample(k,i)?.let { String.format(ru,"%.1f",it) } ?: "—"
        lines+="AQI (Европа)  ${h.sample("european_aqi",i)?.roundToInt().number()}"
        lines+="PM2.5  ${n("pm2_5")} · PM10  ${n("pm10")} мкг/м³"
    }
    if(pollen) {
        val values=pollenNames.mapNotNull { (k,name) ->
            h.sample("${k}_pollen",i)?.let { "$name ${String.format(ru,"%.1f",it)}" }
        }
        lines+=if(values.isEmpty()) "Пыльца: нет данных для района или даты"
            else "Пыльца, зёрен/м³\n"+values.joinToString(" · ")
    }
    return lines.joinToString("\n")
}

internal fun storm(kp:Double)=if(kp<5) "ниже порога бури" else "магнитная буря G${(kp.toInt()-4).coerceIn(1,5)}"

private fun planetary(zone:ZoneId):String {
    val list=JSONArray(OpenMeteo.get("https://services.swpc.noaa.gov/products/noaa-planetary-k-index.json"))
    for(i in list.length()-1 downTo 0) {
        val row=list.optJSONObject(i)
        val fields=list.optJSONArray(i)
        val kp=(row?.finite("Kp") ?: fields?.optDouble(1))?.takeIf { it in 0.0..9.0 } ?: continue
        val date=row?.optString("time_tag") ?: fields?.optString(0) ?: continue
        val t=LocalDateTime.parse(date.take(19).replace(' ','T')).atZone(ZoneOffset.UTC).withZoneSameInstant(zone)
        return "Kp ${String.format(ru,"%.2f",kp)} · ${storm(kp)}\nС ${stamp.format(t)} · время города"
    }
    error("Kp")
}

internal fun distanceKm(city:City,lat:Double,lon:Double):Double {
    val a=sin(Math.toRadians(lat-city.lat)/2).pow(2)+cos(Math.toRadians(lat))*cos(Math.toRadians(city.lat))*
        sin(Math.toRadians(lon-city.lon)/2).pow(2)
    return 12742*asin(sqrt(a.coerceIn(0.0,1.0)))
}

private fun earthquakes(city:City,zone:ZoneId):String {
    val list=JSONObject(OpenMeteo.get("https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/2.5_day.geojson")).getJSONArray("features")
    val items=(0 until list.length()).mapNotNull { i ->
        val event=list.getJSONObject(i)
        val point=event.getJSONObject("geometry").getJSONArray("coordinates")
        val km=distanceKm(city,point.getDouble(1),point.getDouble(0)).roundToInt()
        val p=event.getJSONObject("properties")
        val mag=p.finite("mag") ?: return@mapNotNull null
        val t=Instant.ofEpochMilli(p.getLong("time")).atZone(zone)
        km to "M${String.format(ru,"%.1f",mag)} · $km км · ${stamp.format(t)}\n${p.optString("place","")}"
    }
    return items.sortedBy { it.first }.take(3).joinToString("\n\n") { it.second }.ifEmpty { "Нет зарегистрированных событий" }
}

@Composable
private fun Entry(title:String,text:String) {
    val c=MaterialTheme.colorScheme
    Surface(shape=RoundedCornerShape(16.dp),color=c.surface,modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal=15.dp,vertical=10.dp)) {
            Text(title,color=c.primary,fontSize=13.sp)
            Text(text,color=c.onSurface,fontSize=15.sp,lineHeight=21.sp)
        }
    }
}

@Composable
private fun <T:Any> Remote(title:String,load:()->T,format:(T)->String) {
    var value by remember { mutableStateOf<T?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        failed=false
        try { value=withContext(Dispatchers.IO) { load() } }
        catch(e:CancellationException) { throw e }
        catch(_:Exception) { failed=true }
    }
    Entry(title,if(failed) "Не удалось получить данные" else value?.let(format) ?: "Загрузка…")
    if(failed) TextButton({attempt++}) { Text("Повторить") }
}

@Composable
fun ExtraData(f:Features,city:City,data:Forecast,slots:List<Slot>,cursor:State<Int>,u:Units,demo:Boolean) {
    val last=if(demo) Feature.UV else Feature.QUAKES
    if(f.enabled.none { it==Feature.TREND || it in Feature.LUNAR..last }) return
    // Leave network requests and card heights intact while the cards are off screen.
    // Reconnect to the live cursor as soon as any part enters the scroll viewport.
    var frozen by remember(cursor) { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxWidth().onGloballyPositioned {
        if(!it.boundsInWindow().isEmpty) frozen=null
        else if(frozen==null) frozen=cursor.value
    },verticalArrangement=Arrangement.spacedBy(7.dp)) {
        ExtraCards(f,city,data,slots.getOrNull(frozen ?: cursor.value) ?: Slot(data.now),u,demo)
    }
}

@Composable
private fun ExtraCards(f:Features,city:City,data:Forecast,current:Slot,u:Units,demo:Boolean) {
    val w=current.w
    val t=w.time
    val label=w.format("dd.MM HH:mm")
    if(Feature.TREND in f) {
        val trends=listOf(3,6,12).joinToString("   ") { h ->
            val delta=data.pressureDelta(t,h,u)
            "$h ч "+when { delta==null -> "—"; delta>0 -> "↑$delta"; delta<0 -> "↓${-delta}"; else -> "→0" }
        }
        Entry("Давление · ${u.pressureLabel} · $label",trends)
    }
    if(Feature.LUNAR in f) Entry("Луна · $label",remember(t,city) {
        runCatching { lunarSummary(t,city) }.getOrDefault("Нет данных")
    })
    if(Feature.DAY in f) {
        val minutes=w.sun?.minutes
        val prev=data.byDate[t.toLocalDate().minusDays(1)]?.firstOrNull()?.sun?.minutes
        Entry("Световой день · ${w.format("dd.MM")}",if(minutes==null) "—" else
            "${minutes/60} ч ${minutes%60} мин"+if(prev==null) "" else " · ${if(minutes>prev) "+" else ""}${minutes-prev} мин за сутки")
    }
    val details=buildList {
        if(Feature.UV in f) add((if(current.day) "Максимальный УФ" else "УФ")+"  ${w.uv.number()}")
        if(Feature.SNOW in f) add("Снег  ${u.reading(Metric.SNOW,current)}")
        if(Feature.SOIL in f) add("Почва  ${u.temp(w.soil).deg()}")
    }
    if(details.isNotEmpty()) Entry(label,details.joinToString("  ·  "))
    if(demo) return
    val aqi=Feature.AIR in f
    val pollen=Feature.POLLEN in f
    key(city,data.now.time) {
        if(aqi || pollen) key(aqi,pollen) {
            Remote("Воздух · CAMS / Open-Meteo · $label",{air(city,aqi,pollen)}) { airText(it,t,aqi,pollen) }
        }
        if(Feature.KP in f) Remote("Последний планетарный индекс · NOAA SWPC",{planetary(t.zone)}) {it}
        if(Feature.QUAKES in f) Remote("Ближайшие за сутки · M ≥ 2,5 · USGS",{earthquakes(city,t.zone)}) {it}
    }
}
