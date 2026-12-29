package app.isobar.weather

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.time.*
import kotlin.math.*

internal data class Advice(val source:ForecastModel,val count:Int,val bias:Double,val archive:Boolean)
internal val factors=listOf(Field.TEMP,Field.SKY,Field.RAIN,Field.WIND)
internal fun advice(ranks:List<Rank>,target:ZonedDateTime,archive:Boolean):Advice? {
    if(ranks.size<2) return null
    val zone=target.zone
    fun day(t:Long)=Instant.ofEpochSecond(t).atZone(zone)
    fun season(t:ZonedDateTime)=t.monthValue%12/3
    val dates=ranks.first().pairs.map { day(it.t) }
    fun enough(indices:List<Int>)=indices.size>=30 && indices.map { dates[it].toLocalDate() }.distinct().size>=7
    val all=dates.indices.toList()
    if(!enough(all)) return null
    val seasonal=all.filter { season(dates[it])==season(target) }.takeIf(::enough) ?: all
    val hours=seasonal.filter { dates[it].hour/6==target.hour/6 }.takeIf(::enough) ?: seasonal
    val local=ranks.map { r -> Rank(r.model,hours.map { r.pairs[it] },r.field) }.sortedBy { it.loss }
    val first=local.first()
    if(first.field==Field.RAIN && first.hits+first.missed<5) return null
    if(abs(first.loss-local[1].loss)<1e-6) return null
    return Advice(first.model,hours.size,first.bias,archive)
}

internal class Advisor(private val rows:List<Point>,private val selected:String?,private val models:List<ForecastModel>,private val now:Long) {
    private val cache=mutableMapOf<Pair<Int,Field>,List<Rank>>()
    private fun ranks(lead:Int,f:Field)=cache.getOrPut(lead to f) {
        ranking(rows,rows.filter { it.id==selected },lead,now,f,models)
    }
    fun choose(lead:Int,f:Field,target:ZonedDateTime):Advice? =
        advice(ranks(lead,f),target,false) ?: if(f==Field.TEMP && lead in listOf(24,48))
            advice(ranks(-lead,f),target,true) else null
}

@Composable
internal fun PersonalPanel(model:ScreenModel,rows:List<Point>,selected:String?,zone:ZoneId,models:List<ForecastModel>) {
    val db=Journal.get(model.getApplication())
    val key=model.city.key
    var lead by remember { mutableIntStateOf(24) }
    val target=remember(lead) { ZonedDateTime.now(zone).plusHours(lead.toLong()) }
    Text("Рекомендации · ${target.toEpochSecond().local(zone)}")
    Strip(listOf("6 ч","24 ч","48 ч"),listOf(6,24,48).indexOf(lead)) { lead=listOf(6,24,48)[it] }
    val best by produceState<Map<Field,Advice>>(emptyMap(),rows,selected,lead,models) {
        value=emptyMap()
        value=withContext(Dispatchers.Default) {
            val advisor=Advisor(rows,selected,models,epoch())
            factors.mapNotNull { f -> advisor.choose(lead,f,target)?.let { f to it } }.toMap()
        }
    }
    factors.forEach { f ->
        val a=best[f]
        Text("${f.label}: "+(a?.let { "${it.source.label} · ${it.count}"+if(it.archive) " · архив" else "" } ?: "нет явного лидера"))
    }
    Text("Нужны две модели, 30 общих замеров за 7 разных дней и более. При достаточных данных учитываем сезон и шестичасовой интервал. Для осадков нужно 5 мокрых наблюдений.")
    best[Field.TEMP]?.let { a ->
        Button({model.refresh(mode=a.source)},enabled=!model.loading && model.selectedModel!=a.source) {
            Text("Выбрать ${a.source.label} основной")
        }
    }
    HorizontalDivider()
    var mode by remember { mutableIntStateOf(db.options.getInt("personal:$key",0)) }
    var adjust by remember { mutableStateOf(db.options.getBoolean("adjust:$key",false)) }
    Text("Главный экран · до 48 часов")
    Strip(listOf("Выкл.","Автовыбор","Комбинация"),mode) {
        mode=it;db.options.edit().putInt("personal:$key",it).apply();model.personalRevision++
    }
    if(mode>0) {
        Text("После обновления загружаются доступные модели. Автовыбор использует лидера температуры, комбинация — лидеров по показателям. При нехватке данных остаётся исходный прогноз.")
        if(selected=="#") Toggle("Поправка по термометру (до ±3 °C)",adjust) {
            adjust=it;db.options.edit().putBoolean("adjust:$key",it).apply();model.personalRevision++
        }
        Text("Относится к графикам приложения. Для виджетов и уведомлений остаётся основная модель.")
    }
}

@Composable
internal fun personalForecast(model:ScreenModel,enabled:Boolean):Forecast? {
    val city=model.city
    val db=Journal.get(model.getApplication())
    val mode=remember(city,enabled,model.personalRevision) { if(enabled) db.options.getInt("personal:${city.key}",0) else 0 }
    val original=model.data
    if(mode==0 || original==null) return null
    LaunchedEffect(city,model.updated,model.loading,mode) { if(!model.loading) model.compare() }
    val reports=model.reports
    val models=model.availableModels()
    LaunchedEffect(city,reports,model.comparing) {
        if(!model.comparing && reports.isNotEmpty()) withContext(Dispatchers.IO) {
            try {
                val active=reports.filterKeys { it in models }
                if(db.options.getBoolean("refresh",false)) db.collect(city,active)
                else db.write(city,snapshots(active))
            } catch(e:CancellationException) { throw e } catch(_:Exception) { /* offline */ }
        }
    }
    val result by produceState<Forecast?>(null,city,original,reports,models,model.comparing,model.personalRevision) {
        value=null
        if(model.comparing) return@produceState
        value=withContext(Dispatchers.Default) {
            val rows=runCatching { db.read(city) }.getOrNull() ?: return@withContext null
            val now=epoch()
            val sites=stations(rows,now)
            val station=db.options.getString("station:${city.key}","").orEmpty().takeIf { s -> s=="#" || sites.any { it.id==s } }
                ?: sites.firstOrNull()?.id ?: return@withContext null
            val adjust=station=="#" && db.options.getBoolean("adjust:${city.key}",false)
            val fresh=reports.filter { it.key in models && it.value.fresh() }
            val advisor=Advisor(rows,station,fresh.keys.toList(),now)
            val decisions=mutableMapOf<Triple<Int,Int,Int>,Map<Field,Advice>>()
            var applied=false
            fun combine(w:Weather):Weather {
                val seconds=w.time.toEpochSecond()-now
                if(seconds !in -3600L..172800L) return w
                val lead=when { seconds<=12*3600 -> 6;seconds<=36*3600 -> 24;else -> 48 }
                val choices=decisions.getOrPut(Triple(lead,w.time.monthValue,w.time.hour/6)) {
                    factors.mapNotNull { f -> advisor.choose(lead,f,w.time)?.let { f to it } }.toMap()
                }
                fun sample(f:Field):Weather? {
                    val fc=fresh[choices[f]?.source]?.forecast ?: return null
                    return if(w===original.now) fc.now else fc.byTime[w.time.toEpochSecond()]
                }
                val thermal=sample(Field.TEMP)
                val base=if(mode==1) thermal ?: return w else w
                val wet=if(mode==2) sample(Field.RAIN) else null
                val sky=if(mode==2) sample(Field.SKY) else null
                val wind=if(mode==2) sample(Field.WIND) else null
                if(thermal==null && wet==null && sky==null && wind==null) return w
                applied=true
                val correction=if(adjust) choices[Field.TEMP]?.bias?.coerceIn(-3.0,3.0) ?: 0.0 else 0.0
                val code=wet?.code ?: base.code
                return base.copy(temp=thermal?.temp?.minus(correction) ?: w.temp,feels=thermal?.feels ?: base.feels,
                    clouds=sky?.clouds ?: base.clouds,mm=wet?.mm ?: base.mm,chance=wet?.chance ?: base.chance,
                    code=if(code in 0..3) sky?.code?.takeIf { it in 0..3 } ?: code else code,
                    speed=wind?.speed ?: base.speed,direction=wind?.direction ?: base.direction,gust=wind?.gust ?: base.gust)
            }
            Forecast(combine(original.now),original.hours.map(::combine)).takeIf { applied }
        }
    }
    return result
}
