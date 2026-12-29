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
    val hours:Map<Long,Map<Field,Advice>>,val mixed:Boolean,val filled:Set<Long> = emptySet())

internal fun ratingLead(seconds:Long):Int?=when {
    seconds !in -3600L..360*3600L -> null
    seconds<=12*3600 -> 6
    else -> ((seconds+12*3600-1)/86400).toInt()*24
}

// Keep original reports intact for comparison, verification and widgets.
internal fun extendForecast(original:Forecast,backup:Forecast?):PersonalResult {
    val start=original.now.time.withMinute(0).withSecond(0).withNano(0).toEpochSecond()
    val fill=backup?.hours.orEmpty().filter {
        val t=it.time.toEpochSecond()
        t>=start && it.temp!=null && original.byTime[t]?.temp==null
    }.associateBy { it.time.toEpochSecond() }
    val forecast=if(fill.isEmpty()) original else Forecast(original.now,
        (original.byTime+fill).values.sortedBy { it.time.toEpochSecond() })
    return PersonalResult(forecast,emptyMap(),emptyMap(),false,fill.keys)
}

internal fun PersonalResult.source(t:Long,field:Field,base:ForecastModel)=
    hours[t]?.get(field)?.source ?: if(t in filled) ForecastModel.AUTO else base

internal fun PersonalResult.periods(base:ForecastModel,field:Field):List<String> {
    val zone=forecast.now.time.zone
    val start=forecast.now.time.withMinute(0).withSecond(0).withNano(0).toEpochSecond()
    val end=forecast.now.time.toLocalDate().plusDays(15).atStartOfDay(zone).toEpochSecond()
    val lines=mutableListOf<String>()
    var from=start
    var last=start-3600
    var label=""
    fun finish() {
        if(label.isNotEmpty()) lines.add("${from.local(zone)} – ${(last+3600).local(zone)} · $label")
    }
    for(w in forecast.hours) {
        val stamp=w.time.toEpochSecond()
        val t=if(field==Field.RAIN) stamp-3600 else stamp
        if(t !in start until end) continue
        val next=when {
            when(field) { Field.TEMP -> w.temp;Field.WIND -> w.speed;Field.RAIN -> w.mm;else -> w.clouds }==null -> "нет данных"
            hours[stamp]?.get(field)!=null -> "★ ${source(stamp,field,base).label}"
            stamp in filled -> "Open-Meteo (дополнение)"
            else -> base.label
        }
        if(next!=label || t!=last+3600) { finish();from=t;label=next }
        last=t
    }
    finish()
    return lines
}

internal data class Origin(val mode:Int,val sources:Set<ForecastModel>,val details:String) {
    val name get()=sources.singleOrNull()?.label ?: "MIX"
    val shortMode get()=when(mode) { 1 -> "★ Лучшая"; 2 -> "★ Комбинация"; else -> "Обычный" }
    val fullMode get()=when(mode) { 1 -> "Лучшая модель"; 2 -> "Комбинированный прогноз"; else -> "Обычный прогноз" }
}
internal fun origin(base:ForecastModel,personal:PersonalResult?,slot:Slot?,mode:Int):Origin {
    fun normal()=Origin(mode,setOf(base),when {
        mode!=0 -> "Для этого времени нет доступного лидера. Используется основная модель."
        base==ForecastModel.AUTO -> "Данные выбирает Open-Meteo."
        else -> ""
    })
    if(personal==null || slot==null) return normal()
    val w=slot.w
    val start=w.time.toEpochSecond()
    val midnight=w.time.toLocalDate().atStartOfDay(w.time.zone)
    val current=w===personal.forecast.now
    val ids=mutableSetOf<ForecastModel>()
    var applied=false
    var extended=false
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
            if(!current && a==null && t in personal.filled) extended=true
            (if(current) a?.source ?: base else personal.source(t,f,base)).also { ids.add(it) }
        }.distinct().joinToString(" / ") { it.label }
    }
    val lines=factors.joinToString("\n") { "${it.label}: ${names(it)}" }
    if(!applied && !extended) return normal()
    val title=if(applied) {
        if(personal.mixed) "Подбор по показателям для этого города." else "Выбор по точности температуры в этом городе."
    } else ""
    val note=if(extended) "Недостающие часы дополнены данными Open-Meteo." else ""
    return Origin(mode,ids,listOf(title,note,if(ids.size>1) lines else "").filter { it.isNotEmpty() }.joinToString("\n"))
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

internal class Advisor(rows:List<Point>,selected:String?,private val models:List<ForecastModel>,private val now:Long) {
    private val byLead=rows.groupBy { it.lead }
    private val observations=rows.filter { it.id==selected }
    private val cache=mutableMapOf<Pair<Int,Field>,List<Rank>>()
    private fun ranks(lead:Int,f:Field)=cache.getOrPut(lead to f) {
        val points=byLead[lead].orEmpty()
        if(points.size<60) emptyList() else ranking(points,observations,lead,now,f,models)
    }
    fun choose(lead:Int,f:Field,target:ZonedDateTime):Advice? =
        advice(ranks(lead,f),target,false) ?: if(f==Field.TEMP && lead in listOf(24,48))
            advice(ranks(-lead,f),target,true) else null
}

@Composable
internal fun PersonalPanel(model:ScreenModel,rows:List<Point>,selected:String?,zone:ZoneId,models:List<ForecastModel>,result:PersonalResult?) {
    val db=Journal.get(model.getApplication())
    val key=model.city.key
    var lead by remember { mutableIntStateOf(24) }
    var mode by remember(model.personalRevision) { mutableIntStateOf(db.options.getInt("personal:$key",0)) }
    var adjust by remember { mutableStateOf(db.options.getBoolean("adjust:$key",false)) }
    Text("Прогноз на главном экране",style=MaterialTheme.typography.titleMedium)
    listOf("Обычный прогноз" to "Основная модель: ${model.selectedModel.label}. Без подбора по истории города.",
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
        Text("✓ Автоматический подбор включён. Настройки сохранены.",color=MaterialTheme.colorScheme.primary)
        Text("До 15 суток · загружаются все включённые модели. Без лидера, для уведомлений и виджетов — ${model.selectedModel.label}.",fontSize=13.sp)
        if(selected=="#") Toggle("Поправка по термометру (до ±3 °C)",adjust) {
            adjust=it;db.options.edit().putBoolean("adjust:$key",it).apply();model.personalRevision++
        }
    }
    if(model.selectedModel!=ForecastModel.AUTO) Text("Часы без температуры на графиках дополняет Open-Meteo, если данные доступны.",fontSize=13.sp)
    if(mode>0 || result?.filled?.isNotEmpty()==true) {
        Text("Источники на графиках",style=MaterialTheme.typography.titleMedium)
        var index by remember(mode) { mutableIntStateOf(0) }
        var expanded by remember { mutableStateOf(false) }
        if(mode==2) Strip(factors.map { it.label },index) { index=it;expanded=false }
        if(result==null || model.comparing || model.loading) Text("Обновляем прогноз…")
        else {
            val periods=remember(result,index,model.selectedModel) { result.periods(model.selectedModel,factors[index]) }
            if(mode>0 && periods.none { "★" in it }) Text("Для этих часов пока нет доступного лидера.",fontSize=13.sp)
            (if(expanded) periods else periods.take(4)).forEach { Text(it,fontSize=13.sp,lineHeight=17.sp) }
            if(periods.size>4) TextButton({expanded=!expanded}) { Text(if(expanded) "Свернуть" else "Все периоды (${periods.size})") }
        }
    }
    HorizontalDivider()
    val target=remember(lead,zone) { ZonedDateTime.now(zone).plusHours(lead.toLong()) }
    Text("Рекомендации · ${target.toEpochSecond().local(zone)}")
    Text("Срок ниже меняет только просмотр рекомендаций.",fontSize=13.sp)
    Strip(personalLeads.map(::leadLabel),personalLeads.indexOf(lead)) { lead=personalLeads[it] }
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
    if(mode>0 && selected=="#" && adjust) best[Field.TEMP]?.let { Text("Поправка: ${(-it.bias).coerceIn(-3.0,3.0).fmt()} °C") }
    AccuracyHelp("Почему выбраны эти модели?","Сравниваем одинаковые часы. Для температуры и ветра важна средняя ошибка, для неба — совпадения, для осадков — попадания с учётом пропусков и ложных тревог. Учитываем сезон и время суток, если выборка достаточна.","personal")
}

@Composable
internal fun personalForecast(model:ScreenModel,enabled:Boolean):PersonalResult? {
    val city=model.city
    val db=Journal.get(model.getApplication())
    val mode=remember(city,enabled,model.personalRevision) { if(enabled) db.options.getInt("personal:${city.key}",0) else 0 }
    val original=model.data
    if(original==null || model.demoMode) return null
    val primary=model.selectedModel
    val short=remember(original,primary) {
        val start=original.now.time.withMinute(0).withSecond(0).withNano(0).toEpochSecond()
        val end=original.now.time.toLocalDate().plusDays(15).atTime(6,0).atZone(original.now.time.zone).toEpochSecond()
        primary!=ForecastModel.AUTO && (start until end step 3600L).any { original.byTime[it]?.temp==null }
    }
    if(mode==0 && !short) return null
    val reports=model.reports
    val models=model.availableModels()
    LaunchedEffect(city,primary,model.updated,model.loading,mode,models) {
        if(!model.loading && !model.comparing) {
            if(mode>0) model.compare()
            else if(reports[ForecastModel.AUTO]?.fresh()!=true) model.overlay(ForecastModel.AUTO)
        }
    }
    val extended=remember(original,short,reports[ForecastModel.AUTO],model.updated) {
        extendForecast(original,reports[ForecastModel.AUTO]?.takeIf { short && it.fresh() }?.forecast)
    }
    if(mode==0) return extended
    LaunchedEffect(city,reports,model.comparing,models) {
        if(!model.comparing && reports.isNotEmpty()) withContext(Dispatchers.IO) {
            try {
                val active=reports.filterKeys { it in models }
                if(db.options.getBoolean("refresh",false)) db.collect(city,active)
                else db.write(city,snapshots(active))
            } catch(e:CancellationException) { throw e } catch(_:Exception) { /* offline */ }
        }
    }
    val result by produceState<PersonalResult?>(null,city,extended,reports,models,model.comparing,model.personalRevision,mode) {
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
                val lead=ratingLead(seconds) ?: return w
                val choices=decisions.getOrPut(Triple(lead,w.time.monthValue,w.time.hour/6)) {
                    (if(mode==1) listOf(Field.TEMP) else factors).mapNotNull { f -> advisor.choose(lead,f,w.time)?.let { f to it } }.toMap()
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
            val forecast=Forecast(combine(original.now),extended.forecast.hours.map(::combine))
            extended.copy(forecast=forecast,current=current,hours=hours,mixed=mode==2)
        }
    }
    return result ?: extended
}
