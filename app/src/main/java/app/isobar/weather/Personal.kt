package app.isobar.weather

import androidx.compose.material3.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.time.*
import kotlin.math.*

internal data class Advice(val source:ForecastModel,val count:Int,val bias:Double,val archive:Boolean)
internal val factors=listOf(Field.TEMP,Field.SKY,Field.RAIN,Field.WIND)
internal val ForecastModel.agency get()=when(this) {
    ForecastModel.AUTO -> "Подбор Open-Meteo без учёта вашего рейтинга"
    ForecastModel.GFS -> "NOAA · США"
    ForecastModel.ECMWF -> "Европейский центр прогнозов · IFS"
    ForecastModel.ICON -> "DWD · Германия"
    ForecastModel.GEM -> "Канада"
    ForecastModel.ARPEGE -> "Météo-France · Франция"
    ForecastModel.MET -> "MET Norway · комбинированная модель"
}
internal data class PersonalResult(val forecast:Forecast,val current:Map<Field,Advice>,
    val hours:Map<Long,Map<Field,Advice>>,val mixed:Boolean)

internal data class Origin(val name:String,val details:String)
internal fun origin(base:ForecastModel,personal:PersonalResult?,slot:Slot?,mode:Int):Origin {
    fun normal()=Origin(base.label,"${base.label} · ${base.agency}"+
        if(mode!=0) "\nДля этого времени используется основная модель." else "")
    if(personal==null || slot==null) return normal()
    val w=slot.w
    val start=w.time.toEpochSecond()
    val midnight=w.time.toLocalDate().atStartOfDay(w.time.zone)
    val current=w===personal.forecast.now
    val ids=mutableSetOf<ForecastModel>()
    var applied=false
    fun names(f:Field):String {
        val times=when {
            current -> listOf(start)
            slot.day && (f==Field.TEMP || f==Field.WIND) -> {
                val date=w.time.toLocalDate()
                val today=personal.forecast.byDate[date].orEmpty()
                val next=personal.forecast.byDate[date.plusDays(1)].orEmpty()
                val samples=if(f==Field.TEMP) today.filter { it.time.hour>=6 && it.temp!=null } +
                    next.filter { it.time.hour<6 && it.temp!=null }
                else today.filter { it.time.hour in 6..17 && it.speed!=null }
                samples.map { it.time.toEpochSecond() }.ifEmpty { listOf(start) }
            }
            f==Field.RAIN -> (1..slot.span).map { (if(slot.day) midnight.toEpochSecond() else start)+3600L*it }
            else -> listOf(start)
        }
        return times.map { t ->
            val a=(if(current) personal.current else personal.hours[t])?.get(f)
            if(a!=null) applied=true
            (a?.source ?: base).also { ids.add(it) }
        }.distinct().joinToString(" / ") { it.label }
    }
    val lines=factors.joinToString("\n") { "${it.label}: ${names(it)}" }
    if(!applied) return normal()
    val name=if(ids.size==1) ids.first().label else "MIX"
    return Origin("★ $name","★ ${if(personal.mixed) "Комбинация" else "Подбор по температуре"} · по истории города\n$lines\nОсновная модель: ${base.label}")
}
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
    var mode by remember(model.personalRevision) { mutableIntStateOf(db.options.getInt("personal:$key",0)) }
    var adjust by remember { mutableStateOf(db.options.getBoolean("adjust:$key",false)) }
    Text("Прогноз на главном экране",style=MaterialTheme.typography.titleMedium)
    listOf("Обычный прогноз" to "Основная модель: ${model.selectedModel.label}. Open-Meteo выбирает по своим правилам.",
        "Лучшая модель" to "Для каждого времени берём модель с наименьшей ошибкой температуры в вашем городе.",
        "Комбинированный прогноз" to "Подбираем отдельно температуру, облачность, осадки и ветер.").forEachIndexed { i,(title,hint) ->
        Surface(Modifier.fillMaxWidth().clickable {
            mode=i;db.options.edit().putInt("personal:$key",i).apply();model.personalRevision++
        },shape=MaterialTheme.shapes.medium,color=if(mode==i) MaterialTheme.colorScheme.primary.copy(alpha=.14f) else MaterialTheme.colorScheme.onSurface.copy(alpha=.05f)) {
            Column(Modifier.padding(12.dp)) {
                Text((if(mode==i) "● " else "○ ")+title,color=MaterialTheme.colorScheme.primary)
                Text(hint,fontSize=13.sp,lineHeight=17.sp)
            }
        }
    }
    if(mode>0) {
        Text("До 48 ч · загружаются все включённые модели. Без лидера, для уведомлений и виджетов — ${model.selectedModel.label}.",fontSize=13.sp)
        if(selected=="#") Toggle("Поправка по термометру (до ±3 °C)",adjust) {
            adjust=it;db.options.edit().putBoolean("adjust:$key",it).apply();model.personalRevision++
        }
    }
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
        Text("${f.label}: "+(a?.let { "${it.source.label} · ${it.count}"+if(it.archive) " · архив" else "" }
            ?: if(f==Field.RAIN && selected!="#") "нужны личные отметки" else "нет явного лидера"))
    }
    Text("Нужны две модели, 30 общих замеров за 7 разных дней и более. При достаточных данных учитываем сезон и шестичасовой интервал. Для осадков нужно 5 мокрых наблюдений.")
    best[Field.TEMP]?.let { a ->
        Button({model.refresh(mode=a.source)},enabled=!model.loading && model.selectedModel!=a.source) {
            Text("Выбрать ${a.source.label} основной")
        }
    }
    if(mode>0 && selected=="#" && adjust) best[Field.TEMP]?.let { Text("Поправка: ${(-it.bias).coerceIn(-3.0,3.0).fmt()} °C") }
    AccuracyHelp("Почему выбраны эти модели?","Сравниваем одинаковые часы. Для температуры и ветра важна средняя ошибка, для неба — совпадения, для осадков — попадания с учётом пропусков и ложных тревог. Учитываем сезон и время суток, если выборка достаточна.","personal")
}

@Composable
internal fun personalForecast(model:ScreenModel,enabled:Boolean):PersonalResult? {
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
    val result by produceState<PersonalResult?>(null,city,original,reports,models,model.comparing,model.personalRevision) {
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
            var current=emptyMap<Field,Advice>()
            val hours=mutableMapOf<Long,Map<Field,Advice>>()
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
                val thermal=sample(Field.TEMP)?.takeIf { it.temp!=null }
                val base=if(mode==1) thermal ?: return w else w
                val wet=if(mode==2) sample(Field.RAIN)?.takeIf { it.mm!=null } else null
                val sky=if(mode==2) sample(Field.SKY)?.takeIf { it.clouds!=null } else null
                val wind=if(mode==2) sample(Field.WIND)?.takeIf { it.speed!=null } else null
                if(thermal==null && wet==null && sky==null && wind==null) return w
                val used=if(mode==1) factors.associateWith { choices.getValue(Field.TEMP) }
                    else choices.filterKeys { when(it) {
                        Field.TEMP -> thermal!=null
                        Field.RAIN -> wet?.mm!=null
                        Field.WIND -> wind?.speed!=null
                        Field.SKY -> sky?.clouds!=null
                        else -> false
                    } }
                if(w===original.now) current=used else if(used.isNotEmpty()) hours[w.time.toEpochSecond()]=used
                val correction=if(adjust) choices[Field.TEMP]?.bias?.coerceIn(-3.0,3.0) ?: 0.0 else 0.0
                val code=wet?.code ?: base.code
                return base.copy(temp=thermal?.temp?.minus(correction) ?: w.temp,feels=thermal?.feels ?: base.feels,
                    clouds=sky?.clouds ?: base.clouds,mm=wet?.mm ?: base.mm,chance=wet?.chance ?: base.chance,
                    code=if(code in 0..3) sky?.code?.takeIf { it in 0..3 } ?: code else code,
                    speed=wind?.speed ?: base.speed,direction=wind?.direction ?: base.direction,gust=wind?.gust ?: base.gust)
            }
            val forecast=Forecast(combine(original.now),original.hours.map(::combine))
            PersonalResult(forecast,current,hours,mode==2).takeIf { current.isNotEmpty() || hours.isNotEmpty() }
        }
    }
    return result
}
