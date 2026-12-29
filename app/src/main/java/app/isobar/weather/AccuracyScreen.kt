package app.isobar.weather

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
fun AccuracyPanel(model:ScreenModel,units:Units) {
    val city=model.city
    val db=Journal.get(model.getApplication())
    val zone=model.data?.now?.time?.zone ?: ZoneId.systemDefault()
    val models=model.availableModels()
    var rows by remember(city) { mutableStateOf(emptyList<Point>()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var lead by remember { mutableIntStateOf(6) }
    var field by remember { mutableStateOf(Field.TEMP) }
    val key="station:${city.key}"
    var station by remember(city) { mutableStateOf(db.options.getString(key,"").orEmpty()) }
    val sites=remember(rows) { stations(rows,epoch()) }
    val site=sites.find { it.id==station } ?: sites.firstOrNull()
    val selected=if(station=="#") "#" else site?.id
    val scope=rememberCoroutineScope()
    LaunchedEffect(city,model.comparing,model.reports) {
        if(model.comparing) return@LaunchedEffect
        val reports=model.reports.filterKeys { it in models }
        status="Обновляем наблюдения…"
        try {
            withContext(Dispatchers.IO) { db.collect(city,reports) }
            status=""
        } catch(e:CancellationException) { throw e }
        catch(_:Exception) { status="Наблюдения не обновлены. Показаны сохранённые данные." }
        revision++;model.personalRevision++
    }
    LaunchedEffect(city,revision) {
        rows=withContext(Dispatchers.IO) { runCatching { db.read(city) }.getOrDefault(emptyList()) }
    }
    val ranks by produceState(emptyList<Rank>(),rows,selected,lead,field,models) {
        value=emptyList()
        value=withContext(Dispatchers.Default) { ranking(rows,rows.filter { it.id==selected },lead,epoch(),field,models) }
    }
    TextButton({open=true}) { Text("Точность прогнозов  ›") }
    val scale=if(units.fahrenheit) 1.8 else 1.0
    if(field==Field.TEMP && ranks.isNotEmpty()) Text("${if(lead<0) "Архив" else "Телефон"} · ${abs(lead)} ч · ${ranks.first().model.label} · ошибка ${(ranks.first().error*scale).fmt()} ${units.degrees}")
    if(status.isNotEmpty()) Text(status,fontSize=13.sp)
    HorizontalDivider()
    if(!open) return
    Dialog({open=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(horizontal=14.dp)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Text("Точность прогнозов",Modifier.padding(top=10.dp),fontSize=20.sp)
                    TextButton({open=false}) { Text("Закрыть") }
                }
                Text("${city.name} · 30 дней",color=MaterialTheme.colorScheme.primary)
                Row(Modifier.fillMaxWidth()) {
                    listOf("Рейтинг","За окном","Личный","Сбор").forEachIndexed { i,label ->
                        TextButton({tab=i},Modifier.weight(1f),contentPadding=PaddingValues(0.dp)) {
                            Text(label,fontSize=13.sp,color=if(i==tab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
                if(status.isNotEmpty()) Text(status,fontSize=13.sp)
                key(tab) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        if(tab==1) Diary(model,db,city,rows,zone,models) { revision++;model.personalRevision++ }
                        else if(tab==3) {
                            CollectionSettings(model,db)
                            Text("Архив температур · 24 и 48 ч",fontSize=18.sp)
                            Text("Загрузить прошлые расчёты Open-Meteo и замеры NOAA за месяц для выбранной станции. Без «Авто». Может занять минуту.")
                            Button({
                                busy=true
                                val id=site!!.id
                                scope.launch {
                                    status="Загружаем архив…"
                                    try {
                                        val missing=withContext(Dispatchers.IO) { db.archive(city,id,models) }
                                        station=id;lead=-24;field=Field.TEMP;tab=0
                                        status=if(missing==0) "Архив загружен" else "Архив частичный · пропущено периодов: $missing из 5"
                                    } catch(e:CancellationException) { throw e }
                                    catch(e:Exception) { status="Архив не загружен полностью (${e.javaClass.simpleName}). Попробуйте позже." }
                                    finally { busy=false;revision++;model.personalRevision++ }
                                }
                            },enabled=site!=null && !busy) { Text("Загрузить архив · ${site?.id?.drop(1) ?: "нет станции"}") }
                        } else {
                            val ids=listOf("","#")+sites.map { it.id }
                            Strip(listOf("Ближайшая","Мои отметки")+sites.map { it.id.drop(1) },ids.indexOf(station)) {
                                station=ids[it];db.options.edit().putString(key,station).apply();model.personalRevision++
                            }
                            if(selected!="#") Text(site?.let { "${it.id.drop(1)} · ${it.km?.fmt() ?: "—"} км · METAR ${it.t.local(zone)}"+
                                if(epoch()-it.t>10800) " · устарела" else "" } ?: "Нет станции в радиусе 25 км. Можно вести свои наблюдения.")
                            if(tab==2) PersonalPanel(model,rows,selected,zone,models)
                            else {
                                val terms=horizons+listOf(-24,-48)
                                if(lead<0) Text("Архив · ${-lead} ч · только температура")
                                Strip(terms.map { when { it==0 -> "Сейчас";it<0 -> "Архив ${-it} ч";else -> "$it ч" } },terms.indexOf(lead)) {
                                    lead=terms[it];if(lead<0) field=Field.TEMP
                                }
                                val fields=when { lead<0 -> listOf(Field.TEMP);selected=="#" -> Field.entries
                                    else -> listOf(Field.TEMP,Field.SKY,Field.WIND) }
                                LaunchedEffect(fields) { if(field !in fields) field=Field.TEMP }
                                Strip(fields.map { it.label },fields.indexOf(field)) { field=fields[it] }
                                RankingView(ranks,units,zone)
                                if(lead>=0) {
                                    val index by produceState<Composite?>(null,rows,lead,selected,models) {
                                        value=null
                                        value=withContext(Dispatchers.Default) {
                                            val obs=rows.filter { it.id==selected }
                                            composite(weights.keys.map { ranking(rows,obs,lead,epoch(),it,models) },zone)
                                        }
                                    }
                                    index?.let { result ->
                                        Text("Общий индекс · из 100",color=MaterialTheme.colorScheme.primary)
                                        if(result.scores.isEmpty()) Text("Для двух показателей нужны 30 общих замеров за 7 разных дней и минимум две модели.",fontSize=13.sp)
                                        else {
                                            Text(result.fields.joinToString { it.label })
                                            result.scores.forEach { (m,v) -> Text("${m.label} · ${v.fmt()}") }
                                        }
                                    }
                                }
                                Text("Сравниваем общие часы моделей с данными. Срок отсчитывается от загрузки с округлением вверх до часа. Допуск METAR ±15 мин, личные отметки ±30 мин. Осадки за час сверяем после его окончания. Одна отметка может пропустить краткий дождь.",fontSize=13.sp,lineHeight=17.sp)
                            }
                        }
                        Spacer(Modifier.height(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun RankingView(ranks:List<Rank>,units:Units,zone:ZoneId) {
    if(ranks.isEmpty()) { Text("Нет общих замеров. Сохраните наблюдение или откройте «Сбор» для загрузки архива.");return }
    val n=ranks.first().pairs.size
    Text("Общих замеров: $n"+if(n<30 || ranks.size<2) " · предварительно" else "")
    var chosen by remember(ranks) { mutableIntStateOf(0) }
    val color=MaterialTheme.colorScheme.primary
    ranks.forEachIndexed { i,r ->
        val k=if(units.fahrenheit) 1.8 else 1.0
        val label=when(r.field) {
            Field.TEMP -> "ошибка ${(r.error*k).fmt()} ${units.degrees} · смещение ${(r.bias*k).fmt()}°\n±1 °C: ${r.percent(1.0).fmt()}% · ±2 °C: ${r.percent(2.0).fmt()}%"
            Field.WIND -> "ошибка ${r.error.fmt()} м/с"
            Field.FOG,Field.STORM,Field.GALE,Field.RAIN,Field.BLIZZARD -> "совпало ${r.percent(0.0).fmt()}% · попаданий ${r.hits}\nПропусков ${r.missed} · ложных ${r.falseAlarm}"
            Field.CHANCE -> "Брайер ${String.format(ru,"%.3f",r.loss)} · меньше лучше"
            else -> "совпало ${r.percent(0.0).fmt()}%"
        }
        Text("${r.model.label} · $label",Modifier.fillMaxWidth().clickable { chosen=i }.padding(vertical=5.dp),
            color=if(i==chosen) color else MaterialTheme.colorScheme.onSurface,fontSize=14.sp,lineHeight=19.sp)
        HorizontalDivider()
    }
    val rank=ranks[chosen]
    if(rank.field!=Field.TEMP && rank.field!=Field.WIND) return
    val pairs=rank.pairs
    val step=if(rank.field==Field.TEMP) "°C" else "м/с"
    Text("${rank.model.label} · прогноз / факт ($step)")
    val ink=MaterialTheme.colorScheme.onSurface
    var cursor by remember(rank) { mutableIntStateOf(pairs.lastIndex) }
    if(pairs.size>1) {
        val low=pairs.minOf { min(it.actual,it.predicted) }
        val span=max(.1,pairs.maxOf { max(it.actual,it.predicted) }-low)
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            fun x(i:Int)=size.width*i/pairs.lastIndex
            fun y(v:Double)=size.height*(1-((v-low)/span).toFloat())
            for(i in 1..pairs.lastIndex) {
                val a=pairs[i-1];val b=pairs[i]
                drawLine(ink,Offset(x(i-1),y(a.actual)),Offset(x(i),y(b.actual)),2f)
                drawLine(color,Offset(x(i-1),y(a.predicted)),Offset(x(i),y(b.predicted)),3f)
            }
            drawLine(color,Offset(x(cursor),0f),Offset(x(cursor),size.height),2f)
        }
        Slider(cursor.toFloat(),{cursor=it.roundToInt()},valueRange=0f..pairs.lastIndex.toFloat())
    }
    val p=pairs[cursor]
    Text("${p.t.local(zone)} · ${p.predicted.fmt()} / ${p.actual.fmt()} · Δ ${p.delta.fmt()}")
}
