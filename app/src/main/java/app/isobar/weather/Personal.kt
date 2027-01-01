package app.isobar.weather

import androidx.compose.material3.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.time.*
import kotlin.math.*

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
    val hours:Map<Long,Map<Field,Advice>>,val mixed:Boolean,val filled:Set<Long> = emptySet(),
    val reasons:Map<Long,Map<Field,String>> = emptyMap(),val currentReasons:Map<Field,String> = emptyMap(),
    val factSource:String="",val problem:String="",val contexts:Map<Long,String> = emptyMap(),val currentContext:String="")

internal fun ratingLead(seconds:Long):Int?=when {
    seconds !in -3600L..360*3600L -> null
    seconds<=0 -> 0
    seconds<=2*3600 -> 1
    seconds<=4*3600 -> 3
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
            hours[stamp]?.get(field)!=null -> "★ ${hours[stamp]?.get(field)?.label}"
            stamp in filled -> "Open-Meteo (дополнение)"
            else -> base.label
        }
        if(next!=label || t!=last+3600) { finish();from=t;label=next }
        last=t
    }
    finish()
    return lines
}

internal data class Origin(val mode:Int,val sources:Set<ForecastModel>,val details:String,val context:String="") {
    val name get()=sources.singleOrNull()?.label ?: "MIX"
    val shortMode get()=when(mode) { 1 -> "★ Лучшая"; 2 -> "★ Комбинация"; 3 -> "★ Умный"; else -> "Обычный" }
    val fullMode get()=modeTitles.getOrElse(mode) { modeTitles.first() }
}
internal fun origin(base:ForecastModel,personal:PersonalResult?,slot:Slot?,mode:Int):Origin {
    fun normal()=Origin(mode,setOf(base),when {
        mode!=0 -> personal?.problem?.takeIf { it.isNotBlank() } ?: "Для этого времени нет доступного лидера. Используется основная модель."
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
        return times.flatMap { t ->
            val a=(if(current) personal.current else personal.hours[t])?.get(f)
            if(a!=null) applied=true
            if(!current && a==null && t in personal.filled) extended=true
            (a?.contributors?.keys ?: setOf(if(current) base else personal.source(t,f,base))).also { ids.addAll(it) }
        }.distinct().joinToString(" / ") { it.label }
    }
    val lines=factors.joinToString("\n") { "${it.label}: ${names(it)}" }
    val reasons=if(current) personal.currentReasons else personal.reasons[start]
    val explain=if(mode>0 && !slot.day) factors.mapNotNull { f ->
        val reason=if(!current && f==Field.RAIN) personal.reasons[start+3600]?.get(f) else reasons?.get(f)
        reason?.let { it to f.label }
    }.groupBy({it.first},{it.second}).entries.joinToString("\n") { (reason,labels) ->
        if(labels.size==factors.size) reason else "${labels.joinToString()}: $reason"
    } else ""
    if(!applied && !extended && explain.isEmpty()) return normal()
    val title=if(applied) {
        if(mode==3) "Умный прогноз · по истории города." else if(personal.mixed) "Подбор по показателям для этого города." else "Выбор по точности температуры в этом городе."
    } else ""
    val note=if(extended) "Недостающие часы дополнены данными Open-Meteo." else ""
    val background=if(current) base else if(start in personal.filled) ForecastModel.AUTO else base
    val extras=if(personal.mixed && applied) "Влажность, давление и прочие поля: ${background.label}." else ""
    if(extras.isNotEmpty()) ids.add(background)
    val context=when { current -> personal.currentContext;slot.day -> "";else -> personal.contexts[start].orEmpty() }
    return Origin(mode,ids,listOf(title,personal.factSource,personal.problem,note,if(ids.size>1) lines else "",extras,explain)
        .filter { it.isNotEmpty() }.joinToString("\n"),context)
}

@Composable
internal fun Explain(title:String,body:String) {
    var open by remember(title) { mutableStateOf(false) }
    IconButton({open=true},Modifier.semantics { contentDescription="Справка: $title" }) {
        Text("?",color=MaterialTheme.colorScheme.primary,fontSize=20.sp)
    }
    if(open) AlertDialog({open=false},title={Text(title)},text={
        Text(body,Modifier.verticalScroll(rememberScrollState()))
    },confirmButton={TextButton({open=false}) { Text("Понятно") }})
}
internal val modeHelp=listOf(
    "Показывает выбранную основную модель. Open-Meteo сам выбирает источники. Если в прогнозе не хватает часов, их по возможности дополняет Open-Meteo.",
    "Сравниваем температуру с наблюдениями в вашем городе. Если у лидера есть устойчивое преимущество перед основной моделью, берём у него весь прогноз этого часа, включая ветер и осадки. Когда у основной ещё нет истории, нужен явный победитель среди остальных.",
    "Для каждого часа отдельно выбираем температуру, облачность, ветер и осадки. Например, температуру может дать ICON, ветер — GFS. MIX означает несколько источников. Для осадков нужны ваши отметки или часовые суммы станции. Если данных мало, берём основной прогноз.",
    "Экспериментальный режим. Температуру объединяем из нескольких проверенных прогнозов. Более точные и свежие получают больший вес, влияние крайних значений ограничиваем относительно медианы. Для ветра, облачности и осадков действуют правила комбинации. История не гарантирует улучшения. Результат проверяйте во вкладке «Польза»."
)

@Composable
internal fun PersonalPanel(model:ScreenModel,rows:List<Point>,selected:String?,zone:ZoneId,models:List<ForecastModel>,result:PersonalResult?) {
    val db=Journal.get(model.getApplication())
    val key=model.city.key
    var lead by remember { mutableIntStateOf(24) }
    var mode by remember(model.personalRevision) { mutableIntStateOf(db.options.getInt("personal:$key",0)) }
    var adjust by remember { mutableStateOf(db.options.getBoolean("adjust:$key",false)) }
    Text("Прогноз на главном экране",style=MaterialTheme.typography.titleMedium)
    if(mode==0) Text("Чтобы включить подбор, выберите один из трёх режимов ниже. Пока данных мало, останется основная модель.",fontSize=13.sp,lineHeight=18.sp)
    val hints=listOf("Основная модель: ${model.selectedModel.label}.","Весь прогноз у лидера по температуре.",
        "Свой источник для каждого показателя.","Объединяет температуры нескольких моделей · эксперимент")
    modeTitles.forEachIndexed { i,title ->
        Surface(Modifier.fillMaxWidth().clickable {
            mode=i;db.options.edit().putInt("personal:$key",i).apply();model.personalRevision++
        },shape=MaterialTheme.shapes.medium,color=if(mode==i) MaterialTheme.colorScheme.primary.copy(alpha=.14f) else MaterialTheme.colorScheme.onSurface.copy(alpha=.05f)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(12.dp)) {
                    Text((if(mode==i) "● " else "○ ")+title,color=MaterialTheme.colorScheme.primary)
                    Text(hints[i],fontSize=13.sp,lineHeight=17.sp)
                }
                Explain(title,modeHelp[i])
            }
        }
    }
    if(mode>0) {
        Text("✓ Автоматический подбор включён. Настройки сохранены.",color=MaterialTheme.colorScheme.primary)
        Text("До 15 суток · загружаются все включённые модели. Без лидера, для уведомлений и виджетов — ${model.selectedModel.label}.",fontSize=13.sp)
        if(selected=="#" || selected=="+") {
            Toggle("Поправка по термометру (до ±3 °C)",adjust) {
                adjust=it;db.options.edit().putBoolean("adjust:$key",it).apply();model.personalRevision++
            }
            AccuracyHelp("Как действует поправка?","В совместном режиме сравниваем термометр со станцией (±15 минут, 30 пар за 7 дат), в личном — с моделью. Поправку применяем к подобранной температуре. Чем меньше дней, тем слабее поправка.")
        }
    }
    if(model.selectedModel!=ForecastModel.AUTO) Text("Часы без температуры на графиках дополняет Open-Meteo, если данные доступны.",fontSize=13.sp)
    var details by remember { mutableStateOf(false) }
    TextButton({details=!details}) { Text("Источники и рекомендации "+if(details) "▴" else "▾") }
    if(!details) return
    if(mode>0 || result?.filled?.isNotEmpty()==true) {
        Text("Источники на графиках",style=MaterialTheme.typography.titleMedium)
        var index by remember(mode) { mutableIntStateOf(0) }
        var expanded by remember { mutableStateOf(false) }
        if(mode>=2) Strip(factors.map { it.label },index) { index=it;expanded=false }
        if(result==null || model.comparing || model.loading) Text("Обновляем прогноз…")
        else {
            val periods=remember(result,index,model.selectedModel) { result.periods(model.selectedModel,factors[index]) }
            if(result.problem.isNotEmpty()) Text(result.problem,fontSize=13.sp)
            else if(mode>0 && periods.none { "★" in it }) Text("Для этих часов пока нет доступного лидера.",fontSize=13.sp)
            (if(expanded) periods else periods.take(4)).forEach { Text(it,fontSize=13.sp,lineHeight=17.sp) }
            if(periods.size>4) TextButton({expanded=!expanded}) { Text(if(expanded) "Свернуть" else "Все периоды (${periods.size})") }
        }
    }
    HorizontalDivider()
    val target=remember(lead,zone,model.updated,model.data) {
        val forecast=model.data
        if(forecast==null) ZonedDateTime.now(zone).plusHours(lead.toLong())
        else if(lead==0) forecast.now.time
        else Instant.ofEpochSecond(forecast.leadTime(epoch(),lead)).atZone(zone)
    }
    Text("Рекомендации · ${target.toEpochSecond().local(zone)}")
    Text("Срок ниже меняет только просмотр рекомендаций.",fontSize=13.sp)
    Strip(horizons.map(::leadLabel),horizons.indexOf(lead)) { lead=horizons[it] }
    val reports=model.reports
    val primary=model.selectedModel
    val city=model.city
    val best by produceState<Pick?>(null,rows,selected,target,models,reports,mode,adjust,model.personalRevision) {
        value=null
        value=withContext(Dispatchers.IO) {
            val now=epoch()
            val fresh=reports.filter { it.key in models && it.value.fresh() }
            val base=fresh[primary]?.forecast ?: return@withContext null
            val extended=extendForecast(base,fresh[ForecastModel.AUTO]?.forecast)
            val engine=ForecastEngine(extended,primary,fresh,rows,activeSource(rows,selected.orEmpty(),now),
                now,adjust && (selected=="#" || selected=="+"),db.days(city)) { term -> db.read(city,db.days(city),term,onlyLead=true) }
            val w=if(lead==0) base.now else extended.forecast.byTime[target.toEpochSecond()] ?: return@withContext null
            if(engine.issue.isEmpty()) engine.frame(w).pick(if(mode==0) 2 else mode) else null
        }
    }
    if(mode==0) Text("Для примера показан комбинированный режим.",fontSize=13.sp)
    if(best==null) Text(result?.problem?.ifBlank { null } ?: "Пока нет расчёта для этого срока.")
    best?.reasons?.forEach { (f,s) ->
        Text("${f.label}: $s",fontSize=14.sp)
    }
    best?.context?.takeIf { it.isNotBlank() }?.let { AccuracyHelp("Какие данные вошли в расчёт?",it) }
    if(mode==3) AccuracyHelp("Что означают проценты у моделей?","Это доли участия в расчёте температуры. Например, при весах 60% и 40% прогнозы +10 и +15 °C дадут +12 °C. Сначала ограничиваем крайние значения. Близкие копии одной модели учитываем один раз. Вес не показывает вероятность верного прогноза.")
    AccuracyHelp("Когда меняется источник?","Нужны две модели, 30 общих проверок за 7 дней. Редкие модели ждут накопления истории. Учитываем время суток, свежесть истории и сезон. Для смены лидера проверяем выигрыш в обеих половинах периода и при повторной выборке блоками дней. Для температуры нужен выигрыш от 0,2 °C. Для осадков нужны сухие интервалы и минимум пять мокрых за три разных дня. Архив на 24 и 48 ч помогает при нехватке данных телефона.")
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
    // produceState retains its old value until the new coroutine starts. Never
    // display another city's or model's result during that first composition.
    return key(city.key,primary,mode,model.updated) {
        val result by produceState<PersonalResult?>(null,extended,reports,models,model.comparing,model.personalRevision,db.revision.intValue) {
            value=null
            if(model.comparing) return@produceState
            value=withContext(Dispatchers.IO) {
                val active=reports.filterKeys { it in models }
                try {
                    db.rememberReports(city,active)
                    if(db.options.getBoolean("refresh",false)) db.collect(city,active)
                    else db.write(city,snapshots(active))
                } catch(e:CancellationException) { throw e } catch(_:Exception) { /* use saved observations */ }
                ensureActive()
                try { db.calculate(city,active,primary,mode,true,extended) }
                catch(e:CancellationException) { throw e }
                catch(_:Exception) { extended.copy(problem="Не удалось рассчитать подбор. Показана основная модель.") }
            }
        }
        result ?: extended
    }
}
