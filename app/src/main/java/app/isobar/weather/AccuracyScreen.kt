package app.isobar.weather

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.*

internal fun Long.local(zone:ZoneId)=Instant.ofEpochSecond(this).atZone(zone).format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))
internal fun Double.fmt()=String.format(ru,"%.1f",if(abs(this)<.05) 0.0 else this)

@Composable
private fun Readiness(model:ScreenModel,db:Journal,site:Point?,selected:String?,rows:List<Point>,zone:ZoneId,models:List<ForecastModel>) {
    var show by remember { mutableStateOf(false) }
    var lead by remember { mutableIntStateOf(0) }
    val reports=model.reports.filter { it.key in models && it.value.fresh() }
    val city=model.city
    val days=db.days(city)
    val target=reports[model.selectedModel]?.forecast?.now?.time
    val available=reports.values.count { target!=null && it.forecast.atCurrent(target)?.temp!=null }
    TextButton({show=!show}) { Text("Состояние подбора · сейчас $available из ${models.size} моделей "+if(show) "▴" else "▾") }
    if(!show) return
    val interval=db.options.getInt("interval",0)
    val last=db.options.getLong("success:${city.key}",0)
    Text("Свежие загрузки: ${reports.size} из ${models.size} · фон: "+if(interval>0) "каждые $interval ч" else "выключен")
    if(last>0) Text("Последний успешный сбор METAR: ${last.local(zone)}")
    if(site!=null && selected!="#") {
        Text(listOfNotNull(site.temp?.let { "${it.fmt()} °C" },site.wind?.let { "${it.fmt()} м/с" },
            site.sky?.let { listOf("Ясно","Малооблачно","Переменная облачность","Пасмурно").getOrNull(it) }).joinToString(" · "))
    }
    AccuracyHelp("Как читать состояние?","METAR — сводка аэропорта. Четыре буквы — код аэродрома. Выбираем станцию до 25 км с замером не старше 3 ч. В вашем районе погода может отличаться. Android может отложить сбор. Полосы показывают объём общей истории двух моделей, а не точность. Для решения дополнительно проверяются доступность данных, покрытие и устойчивость. Для осадков нужны пять мокрых интервалов за три даты и два эпизода.")
    Strip(horizons.map(::leadLabel),horizons.indexOf(lead)) { lead=horizons[it] }
    val source=activeSource(rows,selected.orEmpty(),epoch())
    if(source==null) { Text("Нет свежей станции для подбора.");return }
    val summary by produceState<List<Pair<String,Double>>>(emptyList(),rows,source,lead,models,days,db.revision.intValue) {
        value=emptyList()
        value=withContext(Dispatchers.IO) {
            val now=epoch()
            val local=if(lead==0) rows else db.read(city,days,lead,onlyLead=true)
            val archive by lazy { db.read(city,days,-lead,onlyLead=true) }
            factors.map { f ->
                val facts=Facts(rows.filter { it.id==source.reference(f) },f,now,lead==0)
                fun best(data:List<Point>,term:Int):List<Check> {
                    val pools=matches(data,facts,term,f,models,now-days*86400L).values.sortedByDescending { it.size }
                    val first=pools.firstOrNull().orEmpty()
                    return pools.drop(1).map { other -> first.values.filter { other[it.t]?.observed==it.observed } }
                        .maxByOrNull { it.size }.orEmpty()
                }
                fun progress(p:List<Check>)=minOf(1.0,p.size/30.0,p.map { it.t.date(zone) }.distinct().size/7.0)
                val phone=best(local,lead)
                val past=if(progress(phone)<1 && lead in listOf(24,48) && f!=Field.RAIN) best(archive,-lead) else emptyList()
                val useArchive=progress(past)>progress(phone)
                val p=if(useArchive) past else phone
                val suffix=if(useArchive) " · архив" else if(f==Field.RAIN) " · эпизодов ${p.wetEpisodes()}" else ""
                "${f.label}: ${p.size}/30 · дней ${p.map { it.t.date(zone) }.distinct().size}/7$suffix" to progress(p)*100
            }
        }
    }
    summary.forEach { (label,p) -> Text(label,fontSize=13.sp);Bar(p) }
}

@Composable
internal fun Strip(labels:List<String>,selected:Int,change:(Int)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { i,s -> FilterChip(i==selected,{change(i)},{ Text(s) }) }
    }
}

@Composable
internal fun AccuracyHelp(title:String,body:String) {
    var show by remember { mutableStateOf(false) }
    val uri=LocalUriHandler.current
    TextButton({show=true}) { Text("ⓘ  $title") }
    if(show) AlertDialog({show=false},title={Text(title)},text={Text(body,Modifier.verticalScroll(rememberScrollState()))},confirmButton={
        TextButton({show=false}) {Text("Понятно")}
    },dismissButton={TextButton({runCatching { uri.openUri("https://github.com/SlamTGK/Isobar/blob/main/docs/help/verification.md") }}) {Text("Справка ↗")}})
}

@Composable
internal fun AccuracyPanel(model:ScreenModel,units:Units,result:PersonalResult?,initialTab:Int,seed:Weather?,exit:()->Unit) {
    val city=model.city
    val db=Journal.get(model.getApplication())
    val zone=model.data?.now?.time?.zone ?: ZoneId.systemDefault()
    val models=model.availableModels()
    var rows by remember(city) { mutableStateOf(emptyList<Point>()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var tab by rememberSaveable { mutableIntStateOf(initialTab) }
    var previous by rememberSaveable { mutableIntStateOf(if(initialTab==4) -1 else 0) }
    var revision by remember { mutableIntStateOf(0) }
    var lead by remember { mutableIntStateOf(0) }
    val pref="station:${city.key}"
    var station by remember(city) { mutableStateOf(db.options.getString(pref,"").orEmpty()) }
    var filter by remember(city) { mutableStateOf(station) }
    val source=if((if(tab==4) previous else tab) in listOf(0,3)) filter else station
    val sites=remember(rows) { stations(rows,epoch()) }
    val site=if(source in listOf("","#","+")) sites.firstOrNull() else sites.find { it.id==source }
    val selected=when { source.isEmpty() -> site?.id;source=="+" && tab==3 -> site?.let { "+${it.id}" };source=="+" && tab==0 -> site?.id;else -> source }
    val days=remember(city) { mutableIntStateOf(db.days(city)) }
    val field=remember(city,lead<0,lead==0,selected) { mutableStateOf<Field?>(Field.TEMP) }
    val scope=rememberCoroutineScope()
    fun close() { if(tab==4 && previous>=0) tab=previous else exit() }
    fun settings() { previous=tab;tab=4 }
    fun update() { revision++;model.personalRevision++ }
    fun archive() {
        val id=site?.id ?: return
        busy=true
        scope.launch {
            status="Загружаем архив…"
            try {
                val missing=withContext(Dispatchers.IO) { db.archive(city,id,models) }
                filter=id;lead=-24;tab=0
                status=if(missing==0) "Архив загружен" else "Пропущено периодов: $missing из 5"
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { status="Архив не загружен полностью. Попробуйте позже." }
            finally { busy=false;update() }
        }
    }
    LaunchedEffect(city,model.comparing,model.reports,model.loading) {
        if(model.loading || model.comparing) return@LaunchedEffect
        val reports=model.reports.filterKeys { it in models }
        status="Обновляем наблюдения…"
        try {
            withContext(Dispatchers.IO) {
                db.collect(city,reports)
            }
            status=""
        } catch(e:CancellationException) { throw e }
        catch(_:Exception) { status="Наблюдения не обновлены. Показаны сохранённые данные." }
        revision++
    }
    val primary=model.selectedModel
    val reports=model.reports
    LaunchedEffect(city,primary,reports,model.comparing,model.personalRevision,db.revision.intValue,revision) {
        if(revision>0 && !model.comparing && db.options.getInt("personal:${city.key}",0)==0) {
            try { withContext(Dispatchers.IO) { db.calculate(city,reports.filterKeys { it in models },primary,0,true) } }
            catch(e:CancellationException) { throw e }
            catch(_:Exception) { status="Не удалось сохранить проверку режимов." }
        }
    }
    val period=if(tab==2) db.days(city) else days.intValue
    val requested=if(tab==0) lead else 0
    // Comparing models still records observations even without the full accuracy dialog.
    if(initialTab<0) return
    LaunchedEffect(city,revision,db.revision.intValue,period,requested) {
        rows=withContext(Dispatchers.IO) { runCatching { db.read(city,period,requested) }.getOrDefault(emptyList()) }
    }
    val colors=MaterialTheme.colorScheme
    Dialog({close()},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(horizontal=14.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Text(if(tab==4) "Сбор данных" else "Точность прогнозов",Modifier.weight(1f).padding(top=10.dp),fontSize=19.sp)
                    if(tab!=4) IconButton({ settings() }) {Icon(Icons.Default.Settings,"Настройки точности")}
                    IconButton({close()}) {
                        if(tab==4 && previous>=0) Icon(Icons.Default.KeyboardArrowLeft,"Назад")
                        else Icon(Icons.Default.Close,"Закрыть")
                    }
                }
                Text(city.name,color=colors.primary)
                if(tab!=4) Row(Modifier.fillMaxWidth()) {
                    listOf("Обзор","Дневник","Подбор","Польза").forEachIndexed { i,label ->
                        Column(Modifier.weight(1f)) {
                            TextButton({tab=i},Modifier.fillMaxWidth(),contentPadding=PaddingValues(0.dp)) {
                                Text(label,fontSize=13.sp,color=if(i==tab) colors.primary else colors.onSurface)
                            }
                            HorizontalDivider(thickness=2.dp,color=if(i==tab) colors.primary else colors.outlineVariant)
                        }
                    }
                }
                if(status.isNotEmpty()) Text(status,fontSize=13.sp)
                key(tab) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        if(tab==1) Diary(model,db,city,rows,zone,models,seed) { update() }
                        else if(tab==4) {
                            CollectionSettings(model,db)
                            Text("Архив · 24 и 48 ч",fontSize=18.sp)
                            Text("Температура, ветер и облачность за месяц. Автоматический выбор Open-Meteo в архив не входит.")
                            Button({archive()},enabled=site!=null && !busy) { Text("Загрузить архив · ${site?.id?.drop(1) ?: "нет станции"}") }
                            HistoryBackup(db) { update() }
                        } else {
                            if(tab==0) Strip(listOf("На телефоне","Архив"),if(lead<0) 1 else 0) {
                                lead=if(it==1) { if(abs(lead)==48) -48 else -24 } else abs(lead)
                            }
                            Text(if(tab==2) "По каким данным подбирать · $period дней" else "Сравнить с · только просмотр",fontSize=13.sp)
                            val combined=tab==2 || tab==3
                            val ids=listOf("","#")+ (if(combined) listOf("+") else emptyList()) +sites.map { it.id }
                            Strip(ids.map { when(it) { "" -> "Станция";"#" -> "Мои отметки";"+" -> "Станция + мои";else -> it.drop(1) } },
                                ids.indexOf(if(!combined && source=="+") "" else source)) {
                                if(tab==2) {
                                    station=ids[it];db.options.edit().putString(pref,station).apply();model.personalRevision++
                                } else filter=ids[it]
                            }
                            if(source=="+" && combined) Text("Ближайшая станция — температура и ветер. Ваши отметки — небо и осадки. В «Лучшей модели» все поля выбираются по температуре.",fontSize=13.sp)
                            if(selected!="#") Text(site?.let { "${it.siteName()} · ${it.km?.fmt() ?: "—"} км · METAR ${it.t.local(zone)}"+
                                if(epoch()-it.t>10800) " · устарела" else "" } ?: if(source.isNotEmpty()) "Станция ${source.drop(1)} недоступна. Выберите другую." else "Нет станции в радиусе 25 км. Можно вести свои наблюдения.",fontSize=13.sp)
                            if(tab==2) {
                                Readiness(model,db,site,selected,rows,zone,models)
                                PersonalPanel(model,rows,selected,zone,models,result)
                            }
                            else if(tab==3) BenefitPanel(model,db,rows,selected,zone,days,revision)
                            else {
                                val terms=if(lead<0) listOf(-24,-48) else listOf(0,6,24,48,1,3)+personalLeads.drop(3)
                                Text("Прогноз на",fontSize=13.sp)
                                Strip(terms.map(::leadLabel),terms.indexOf(lead)) { lead=terms[it] }
                                Overview(model,rows,selected,lead,models,zone,units,days,field,site!=null && !busy,{archive()},{settings()})
                            }
                        }
                        Spacer(Modifier.height(64.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Overview(model:ScreenModel,rows:List<Point>,selected:String?,lead:Int,models:List<ForecastModel>,
                     zone:ZoneId,units:Units,period:MutableState<Int>,indicator:MutableState<Field?>,
                     canLoad:Boolean,archive:()->Unit,settings:()->Unit) {
    var days by period
    var field by indicator
    val fields=when { lead<0 -> listOf(Field.TEMP,Field.SKY,Field.WIND)
        selected=="#" -> Field.entries.filter { lead!=0 || it!=Field.AMOUNT && it!=Field.CHANCE }
        else -> listOf(Field.TEMP,Field.SKY,Field.WIND,Field.GUST)+
            if(lead==0) listOf(Field.RAIN,Field.TYPE,Field.LEVEL) else listOf(Field.RAIN,Field.AMOUNT,Field.CHANCE) }
    Strip(fields.map { it.label }+"Общий индекс",field?.let { fields.indexOf(it) } ?: fields.size) {field=fields.getOrNull(it)}
    Strip(historyPeriods.map { "$it дней" },historyPeriods.indexOf(days)) { days=historyPeriods[it] }
    val metric=field
    val groups by produceState<List<List<Rank>>?>(null,rows,selected,lead,metric,models,days) {
        value=null
        value=withContext(Dispatchers.Default) {
            val now=epoch()
            val recent=rows.filter { it.t>=now-days*86400L }
            val obs=recent.filter { it.id==selected }
            (if(metric==null) weights.keys else listOf(metric)).map { ranking(recent,obs,lead,now,it,models,days) }
        }
    }
    val lists=groups ?: return
    if(metric==null) {
        val index=remember(lists) { composite(lists,zone) }
        AccuracyHelp("Общий индекс · из 100","Объединяет доступные показатели. Для каждого нужны две модели, 30 общих замеров за семь разных дней и для событий — пять положительных случаев.")
        if(index.scores.isEmpty()) Text("Нужно минимум два показателя с достаточной историей.")
        else {
            Text(index.fields.joinToString { it.label })
            index.scores.forEachIndexed { i,(m,v) -> Text("${i+1}. ${m.label} · ${v.fmt()}");Bar(v) }
        }
    } else if(lists.firstOrNull().isNullOrEmpty()) {
        Text("Пока недостаточно данных",style=MaterialTheme.typography.titleMedium)
        Text(if(selected=="#") "Добавьте наблюдения для этого показателя. Прогноз должен быть сохранён заранее."
            else if(metric.precip && lead==0) "Для текущих осадков нужны явные сообщения METAR о погоде или CAVOK. Пустые поля пропускаем."
            else if(metric.precip) "Нужна часовая сумма METAR. Многие станции её не передают. Можно использовать дневник." else
            "Повторите проверку после срока прогноза или загрузите архив на 24 и 48 часов.")
        if(selected!="#" && !metric.precip && metric!=Field.GUST) Button(archive,enabled=canLoad) {Text("Загрузить историю")}
        TextButton(settings) { Text("Настроить сбор данных") }
    } else {
        if(metric==Field.TEMP && selected!=null) ComparisonChart(lists.first(),model,selected,lead,days,zone,rows)
        val split=metric==Field.TEMP && selected!=null && Feature.CONDITIONS in Features.decode(model.prefs.getString("features",null))
        val wet=if(split) remember(rows,selected) { rows.wetObservations(requireNotNull(selected)) } else null
        RatingCards(lists.first(),units,zone,model,lead,wet)
    }
    if(metric!=null) Coverage(rows,selected,lead,metric,models,days)
    AccuracyHelp("Как сравниваем","В обзоре — строго общие часы. В подборе сначала исключаем редкие источники. Срок на телефоне отсчитывается от загрузки с округлением вверх до часа. Допуск METAR ±15 мин, личные отметки ±30 мин. Для сухого часа нужна отметка за весь интервал, для вероятности — количество осадков. Подсказанные ответы о небе и осадках не участвуют в рейтинге.")
}
