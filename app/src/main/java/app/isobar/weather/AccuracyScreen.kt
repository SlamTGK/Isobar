package app.isobar.weather

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
internal fun Strip(labels:List<String>,selected:Int,change:(Int)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { i,s -> FilterChip(i==selected,{change(i)},{ Text(s) }) }
    }
}

@Composable
internal fun AccuracyHelp(title:String,body:String,page:String="accuracy") {
    var show by remember { mutableStateOf(false) }
    val uri=LocalUriHandler.current
    TextButton({show=true}) { Text("ⓘ  $title") }
    if(show) AlertDialog({show=false},title={Text(title)},text={Text(body)},confirmButton={
        TextButton({show=false}) {Text("Понятно")}
    },dismissButton={TextButton({runCatching { uri.openUri("https://github.com/SlamTGK/Isobar/blob/main/docs/help/$page.md") }}) {Text("Справка ↗")}})
}

@Composable
internal fun AccuracyPanel(model:ScreenModel,units:Units,result:PersonalResult?,seed:Weather?=null,exitQuick:(()->Unit)?=null) {
    val city=model.city
    val db=Journal.get(model.getApplication())
    val zone=model.data?.now?.time?.zone ?: ZoneId.systemDefault()
    val models=model.availableModels()
    var rows by remember(city) { mutableStateOf(emptyList<Point>()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(exitQuick!=null) }
    var tab by remember { mutableIntStateOf(if(exitQuick!=null) 1 else 0) }
    var previous by remember { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var lead by remember { mutableIntStateOf(6) }
    val pref="station:${city.key}"
    var station by remember(city) { mutableStateOf(db.options.getString(pref,"").orEmpty()) }
    val sites=remember(rows) { stations(rows,epoch()) }
    val site=sites.find { it.id==station } ?: sites.firstOrNull()
    val selected=if(station=="#") "#" else site?.id
    val days=remember(city) { mutableIntStateOf(30) }
    val field=remember(city,lead<0,selected) { mutableStateOf<Field?>(Field.TEMP) }
    val scope=rememberCoroutineScope()
    fun close() { if(tab==3) tab=previous else { open=false;exitQuick?.invoke() } }
    fun settings() { previous=tab;tab=3 }
    fun update() { revision++;model.personalRevision++ }
    fun archive() {
        val id=site?.id ?: return
        busy=true
        scope.launch {
            status="Загружаем архив…"
            try {
                val missing=withContext(Dispatchers.IO) { db.archive(city,id,models) }
                if(station!="#") { lead=-24;tab=0 }
                status=if(missing==0) "Архив загружен" else "Пропущено периодов: $missing из 5"
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { status="Архив не загружен полностью. Попробуйте позже." }
            finally { busy=false;update() }
        }
    }
    LaunchedEffect(city,model.comparing,model.reports) {
        if(model.comparing) return@LaunchedEffect
        val reports=model.reports.filterKeys { it in models }
        status="Обновляем наблюдения…"
        try {
            withContext(Dispatchers.IO) { db.collect(city,reports) }
            status=""
        } catch(e:CancellationException) { throw e }
        catch(_:Exception) { status="Наблюдения не обновлены. Показаны сохранённые данные." }
        update()
    }
    LaunchedEffect(city,revision) {
        rows=withContext(Dispatchers.IO) { runCatching { db.read(city) }.getOrDefault(emptyList()) }
    }
    if(exitQuick==null) {
        Button({open=true},Modifier.fillMaxWidth()) { Text("Точность прогнозов  ›") }
        Text("Выбор по рейтингу города: Точность прогнозов → Подбор",fontSize=12.sp,lineHeight=16.sp)
        HorizontalDivider()
    }
    if(!open) return
    val colors=MaterialTheme.colorScheme
    Dialog({close()},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(horizontal=14.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Text(if(tab==3) "Сбор данных" else "Точность прогнозов",Modifier.weight(1f).padding(top=10.dp),fontSize=19.sp)
                    if(tab!=3) IconButton({ settings() }) {Icon(Icons.Default.Settings,"Настройки точности")}
                    IconButton({close()}) { Icon(Icons.Default.Close,if(tab==3) "Назад" else "Закрыть") }
                }
                Text(city.name,color=colors.primary)
                if(tab!=3) Row(Modifier.fillMaxWidth()) {
                    listOf("Обзор","Наблюдения","Подбор").forEachIndexed { i,label ->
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
                        else if(tab==3) {
                            CollectionSettings(model,db)
                            Text("Архив температур · 24 и 48 ч",fontSize=18.sp)
                            Text("Прошлые расчёты отдельных моделей и замеры NOAA за месяц. Автоматический выбор Open-Meteo в архив не входит.")
                            Button({archive()},enabled=site!=null && !busy) { Text("Загрузить архив · ${site?.id?.drop(1) ?: "нет станции"}") }
                        } else {
                            if(tab==0) Strip(listOf("На телефоне","Архив"),if(lead<0) 1 else 0) {
                                lead=if(it==1) { if(abs(lead)==48) -48 else -24 } else abs(lead)
                            }
                            Text(if(tab==2) "По каким данным подбирать · 30 дней" else "Сравнить с",fontSize=13.sp)
                            val ids=listOf("","#")+sites.map { it.id }
                            Strip(listOf("Станция","Мои отметки")+sites.map { it.id.drop(1) },ids.indexOf(station)) {
                                station=ids[it];db.options.edit().putString(pref,station).apply();model.personalRevision++
                            }
                            if(selected!="#") Text(site?.let { "${it.id.drop(1)} · ${it.km?.fmt() ?: "—"} км · METAR ${it.t.local(zone)}"+
                                if(epoch()-it.t>10800) " · устарела" else "" } ?: "Нет станции в радиусе 25 км. Можно вести свои наблюдения.",fontSize=13.sp)
                            if(tab==2) PersonalPanel(model,rows,selected,zone,models,result)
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
    val fields=when { lead<0 -> listOf(Field.TEMP);selected=="#" -> Field.entries
        else -> listOf(Field.TEMP,Field.SKY,Field.WIND) }
    if(lead>=0) Strip(fields.map { it.label }+"Общий индекс",field?.let { fields.indexOf(it) } ?: fields.size) {field=fields.getOrNull(it)}
    Strip(listOf("За 7 дней","14 дней","30 дней"),listOf(7,14,30).indexOf(days)) { days=listOf(7,14,30)[it] }
    val metric=field
    val groups by produceState<List<List<Rank>>?>(null,rows,selected,lead,metric,models,days) {
        value=null
        value=withContext(Dispatchers.Default) {
            val now=epoch()
            val recent=rows.filter { it.t>=now-days*86400L }
            val obs=recent.filter { it.id==selected }
            (if(metric==null) weights.keys else listOf(metric)).map { ranking(recent,obs,lead,now,it,models) }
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
        Text(if(selected=="#") "Добавьте наблюдения для этого показателя. Прогноз должен быть сохранён заранее." else
            "Повторите проверку после срока прогноза или загрузите архив температуры за месяц.")
        if(selected!="#") Button(archive,enabled=canLoad) {Text("Загрузить историю")}
        TextButton(settings) { Text("Настроить сбор данных") }
    } else RatingCards(lists.first(),units,zone,model)
    AccuracyHelp("Как сравниваем","Берём общие часы моделей с данными. Срок на телефоне отсчитывается от загрузки с округлением вверх до часа. Допуск METAR ±15 мин, личные отметки ±30 мин. Осадки за час сверяем после его окончания. Одна отметка может пропустить краткий дождь.")
}
