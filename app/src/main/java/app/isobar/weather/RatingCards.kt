package app.isobar.weather

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import java.time.*
import kotlin.math.*
import kotlinx.coroutines.*

@Composable
internal fun Bar(percent:Double) {
    val color=MaterialTheme.colorScheme.primary
    Box(Modifier.fillMaxWidth().height(5.dp).background(color.copy(alpha=.14f))) {
        Box(Modifier.fillMaxWidth((percent/100).coerceIn(0.0,1.0).toFloat()).fillMaxHeight().background(color))
    }
}

internal fun Rank.quality()=when(field) {
    Field.TEMP,Field.WIND,Field.GUST,Field.AMOUNT -> percent(2.0)
    Field.SKY,Field.CHANCE,Field.RAIN,Field.FOG,Field.STORM,Field.GALE,Field.BLIZZARD -> (1-loss)*100
    else -> percent(0.0)
}

@Composable
internal fun RatingCards(data:List<Rank>,units:Units,zone:ZoneId,model:ScreenModel,lead:Int,wet:Set<Long>?=null) {
    val field=data.first().field
    val numeric=field.numeric
    var sort by remember(field) { mutableIntStateOf(0) }
    var tolerance by remember(field) { mutableIntStateOf(2) }
    fun score(r:Rank)=if(field==Field.TEMP) r.percent(tolerance.toDouble()) else r.quality()
    val ranks=remember(data,sort,tolerance) { if(sort==0) data else data.sortedByDescending { score(it) } }
    val first=ranks.first()
    val n=first.pairs.size
    val days=remember(first,zone) { first.pairs.map { Instant.ofEpochSecond(it.t).atZone(zone).toLocalDate() }.distinct().size }
    val event=field in listOf(Field.RAIN,Field.FOG,Field.GALE,Field.STORM,Field.BLIZZARD)
    val ready=n>=30 && days>=7 && ranks.size>=2 && (!event || first.hits+first.missed>=5)
    val tie=ranks.drop(1).firstOrNull()?.let { if(sort==0) abs(it.loss-first.loss)<field.threshold() else abs(score(it)-score(first))<1.0 }==true
    val unit=when(field) {Field.TEMP -> units.degrees;Field.AMOUNT -> "мм";else -> "м/с"}
    val factor=if(field==Field.TEMP && units.fahrenheit) 1.8 else 1.0
    val limit=if(field==Field.TEMP) "$tolerance °C" else "2 $unit"
    val colors=MaterialTheme.colorScheme
    var expanded by remember(ranks) { mutableStateOf<ForecastModel?>(null) }
    if(numeric) Strip(listOf("По ошибке","По попаданиям"),sort) {sort=it}
    if(field==Field.TEMP) Strip((1..5).map { "±$it °C" },tolerance-1) { tolerance=it+1 }
    Surface(Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.medium,color=colors.primary.copy(alpha=.10f)) {
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(when {
                !ready -> "Предварительные результаты"
                tie -> "Лидеры близки по результату"
                else -> "${first.model.label} · " + when {
                    !numeric -> "лучший балл за период"
                    sort==0 -> "наименьшая ошибка"
                    else -> "чаще в пределах ±$limit"
                }
            },style=MaterialTheme.typography.titleMedium,color=colors.primary)
            Text("Проверено: $n · дней с замерами: $days",fontSize=13.sp)
            if(!ready) {
                Bar(100*min(n/30.0,days/7.0))
                Text(when {
                    ranks.size<2 -> "Нужны данные ещё одной модели"
                    n<30 || days<7 -> "До оценки: замеров ${max(0,30-n)}, дней ${max(0,7-days)}"
                    else -> "Нужно 5 наблюдений события, сейчас ${first.hits+first.missed}"
                },fontSize=13.sp)
            } else if(!tie) {
                if(numeric) Text("Средняя ошибка ${(first.error*factor).fmt()} $unit")
                if(model.selectedModel!=first.model) TextButton({model.refresh(mode=first.model)},enabled=!model.loading) {
                    Text("Выбрать ${first.model.label} основной")
                }
            }
        }
    }
    AccuracyHelp(when { numeric -> "Попадания в ±$limit"; event -> "Успешные прогнозы события";field==Field.CHANCE -> "Балл вероятности";field==Field.SKY -> "Балл облачности";else -> "Точные совпадения" },
        when {
            numeric -> "Полосы показывают долю ошибок не более $limit. Средняя ошибка учитывает размер каждого промаха. Нажмите модель для подробностей. Галочка у основной модели."
            event -> "Попадания делятся на сумму попаданий, пропусков и ложных тревог. Дни без события не завышают балл. Без событий оценка предварительная."
            field==Field.CHANCE -> "Проверяем превышение 0,1 мм за завершённый час. Балл = 100 × (1 − оценка Брайера). Чем ближе вероятность к реальному исходу, тем выше балл."
            field==Field.SKY -> "При совпадении даём 100 баллов, при ошибке на 1, 2 или 3 категории — 65, 25 или 0. Неопределённые наблюдения исключаем."
            field==Field.LEVEL || field==Field.TYPE -> "Совпадение среди часов, где есть данные о виде или силе. Пропуски самих осадков смотрите в показателе «Осадки»."
            else -> "Доля точных совпадений с выбранным источником наблюдений."
        })
    ranks.forEachIndexed { i,r ->
        val chosen=expanded==r.model
        val pct=score(r)
        Column(Modifier.fillMaxWidth().clickable { expanded=if(chosen) null else r.model }.padding(vertical=7.dp)) {
            Row {
                Text("${i+1}. ${r.model.label}"+if(r.model==model.selectedModel) " ✓" else "",Modifier.weight(1f))
                if(numeric) Text("${(r.error*factor).fmt()} $unit   ",color=colors.onSurfaceVariant)
                Text((when {
                    event && r.hits+r.missed+r.falseAlarm==0 -> "—"
                    field==Field.CHANCE || field==Field.SKY -> "${pct.fmt()}/100"
                    else -> "${pct.fmt()}%"
                })+if(chosen) " ▴" else " ▾",color=colors.primary)
            }
            Spacer(Modifier.height(6.dp))
            Bar(pct)
        }
        if(chosen) {
            Text(r.model.agency,color=colors.primary)
            if(numeric) {
                Text("Средняя ошибка ${(r.error*factor).fmt()} $unit")
                Text(if(abs(r.bias*factor)<.05) "Без заметного смещения" else
                    "В среднем ${if(r.bias>0) "завышает" else "занижает"} на ${(abs(r.bias)*factor).fmt()} $unit")
                if(field==Field.TEMP) Text((1..3).joinToString(" · ") { "±$it °C: ${r.percent(it.toDouble()).fmt()}%" })
                if(field==Field.TEMP && n>=30) {
                    val parts=r.pairs.chunked((n+1)/2)
                    Text("Средняя ошибка · первая → вторая половина проверок: "+parts.joinToString(" → ") { part ->
                        (part.map { abs(it.delta) }.average()*factor).fmt()+" $unit"
                    })
                }
                Text("В 90% проверок ошибка до ${(r.pairs.p90()*factor).fmt()} $unit")
                if(wet!=null && field==Field.TEMP) {
                    val groups=remember(r,zone,wet) { r.pairs.byConditions(zone,wet) }
                    Text("Температура · ошибка и смещение",color=colors.primary)
                    Text("Плюс — прогноз завышен, минус — занижен. Группы по местному времени и фактической погоде. Осадки — по сообщению станции в момент замера или отметке дневника, в том числе за прошедший час.",fontSize=13.sp)
                    groups.forEach { group ->
                        val sign=if(group.bias*factor>=.05) "+" else ""
                        val flag=if(group.count<30 || group.dates<7) " · мало данных" else ""
                        Text("${group.title}: ${(group.mae*factor).fmt()} $unit · $sign${(group.bias*factor).fmt()} $unit\n"+
                            "Проверок: ${group.count} · дней: ${group.dates}$flag",fontSize=14.sp)
                    }
                }
                Chart(r,zone)
            } else if(event) {
                Text("Попаданий ${r.hits} · пропусков ${r.missed} · ложных ${r.falseAlarm}\nВсе совпадения: ${r.percent(0.0).fmt()}%")
                if(field==Field.RAIN) Text("Эпизодов осадков: ${r.wetEpisodes}. Разделяем их только по подтверждённым сухим интервалам.")
            }
            else if(field==Field.CHANCE) {
                Text("Брайер: ${String.format(ru,"%.3f",r.loss)}")
                remember(r,lead) { probabilityBaseline(r.pairs,lead) }?.let { (forecast,history) ->
                    Text(String.format(ru,"После 10 прошлых замеров: модель %.3f · частота осадков %.3f. Меньше лучше.",forecast,history))
                }
            }
            if(model.selectedModel!=r.model) TextButton({model.refresh(mode=r.model)},enabled=!model.loading) {Text("Выбрать ${r.model.label} основной")}
            HorizontalDivider()
        }
    }
}

@Composable
internal fun ComparisonChart(ranks:List<Rank>,model:ScreenModel,source:String,lead:Int,days:Int,zone:ZoneId,rows:List<Point>) {
    var show by remember { mutableStateOf(false) }
    TextButton({show=!show}) { Text("Прогноз и реальность "+if(show) "▴" else "▾") }
    if(!show) return
    val db=Journal.get(model.getApplication())
    val city=model.city
    val primary=model.selectedModel
    val extra by produceState<Map<String,Map<Long,Double>>>(emptyMap(),rows,lead,source,primary,days,db.trialRevision.intValue) {
        value=withContext(Dispatchers.IO) {
            val now=epoch()
            val result=mutableMapOf<String,Map<Long,Double>>()
            if(lead>=0) {
                val trials=db.trialRows(city,source,primary,lead,days)
                val smart=verify(trials,rows,source,Field.TEMP,now,zone).find { it.index==3 }
                if(smart!=null) result["Умный"]=smart.result.pairs.associate { it.t to it.predicted }
                if(source.startsWith("@")) {
                    val joint=db.trialRows(city,"+$source",primary,lead,days)
                    val combined=verify(joint,rows,"+$source",Field.TEMP,now,zone).find { it.index==3 }
                    if(combined!=null) result["Умный · совместный"]=combined.result.pairs.associate { it.t to it.predicted }
                }
            }
            val other=if(source=="#") stations(rows,now).firstOrNull()?.id else "#"
            if(other!=null) {
                val obs=rows.filter { it.id==other && it.temp!=null && it.issued<=now }.sortedBy { it.t }
                if(obs.isNotEmpty()) result[if(other=="#") "Термометр" else other.drop(1)]=ranks.first().pairs.mapNotNull { p ->
                    nearest(obs,p.t,if(other=="#") 1800 else 900)?.let { p.t to it.temp!! }
                }.toMap()
            }
            result
        }
    }
    var index by remember(ranks) { mutableIntStateOf(0) }
    Strip(ranks.map { it.model.label },index) { index=it }
    if(Feature.MAE in Features.decode(model.prefs.getString("features",null))) {
        val daysWithChecks=remember(ranks,index,zone) {
            ranks[index].pairs.groupBy { it.t.date(zone) }.toSortedMap().mapValues { (_,checks) ->
                checks.map { abs(it.delta) }.average() to checks.size
            }.entries.toList()
        }
        if(daysWithChecks.isNotEmpty()) {
            var day by remember(daysWithChecks) { mutableIntStateOf(daysWithChecks.lastIndex) }
            val (date,summary)=daysWithChecks[day]
            Text("Средняя абсолютная ошибка · $date · ${summary.first.fmt()} °C · проверок: ${summary.second}",fontSize=13.sp)
            val peak=daysWithChecks.maxOf { it.value.first }.coerceAtLeast(.1)
            val tint=MaterialTheme.colorScheme.primary
            Canvas(Modifier.fillMaxWidth().height(72.dp).pointerInput(daysWithChecks) {
                detectTapGestures { day=(it.x*daysWithChecks.size/size.width).toInt().coerceIn(daysWithChecks.indices) }
            }) {
                val width=size.width/daysWithChecks.size
                daysWithChecks.forEachIndexed { i,item ->
                    val h=max(1f,(size.height*item.value.first/peak).toFloat())
                    drawRect(tint.copy(alpha=if(i==day) 1f else .45f),Offset(width*(i+.1f),size.height-h),Size(width*.8f,h))
                }
            }
            Text("Только дни с проверками. Нажмите столбец для выбора даты.",fontSize=12.sp)
        }
    }
    val options=remember(ranks,index,extra) {
        extra+ranks.filterIndexed { i,_ -> i!=index }.associate { r -> r.model.label to r.pairs.associate { it.t to it.predicted } }
    }
    var enabled by remember(options) { mutableStateOf(options.keys.take(2)) }
    Text("Дополнительные линии · до трёх",fontSize=13.sp)
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        options.keys.forEach { name ->
            FilterChip(name in enabled,{ enabled=if(name in enabled) enabled-name else (enabled+name).takeLast(3) },{Text(name)})
        }
    }
    if(lead>=0 && extra.keys.none { it.startsWith("Умный") }) Text("Проверенных расчётов «Умного» для этого источника пока нет.",fontSize=13.sp)
    Chart(ranks[index],zone,options.filterKeys { it in enabled },ranks[index].model.label)
}

@Composable
private fun Chart(rank:Rank,zone:ZoneId,extra:Map<String,Map<Long,Double>> = emptyMap(),name:String="Прогноз") {
    var full by remember { mutableStateOf(false) }
    var delta by remember { mutableStateOf(false) }
    var days by remember { mutableIntStateOf(7) }
    val all=rank.pairs
    val list=remember(rank,days) { all.filter { it.t>all.last().t-days*86400L } }
    var index by remember(list) { mutableIntStateOf(list.lastIndex) }
    var zoom by remember(list) { mutableFloatStateOf(1f) }
    val colors=MaterialTheme.colorScheme
    val unit=when(rank.field) { Field.TEMP -> "°C";Field.AMOUNT -> "мм";else -> "м/с" }
    val body:@Composable ()->Unit={
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton({delta=!delta}) { Text(if(delta) "К прогнозу" else "Отклонения") }
            TextButton({full=!full}) { Text(if(full) "Свернуть" else "На весь экран") }
        }
        val periods=listOf(1,3)+historyPeriods
        Strip(listOf("24 ч","3 дня")+historyPeriods.map { "$it дней" },periods.indexOf(days)) { days=periods[it];zoom=1f }
        if(delta) Text("Выше нуля — завышение · $unit",fontSize=13.sp)
        else Row { Text("● $name  ",color=colors.primary);Text("● Факт · $unit") }
        val palette=listOf(Color(0xffda8740),Color(0xffa47ee8),Color(0xffde617e))
        val count=(list.size/zoom).roundToInt().coerceIn(min(2,list.size),list.size)
        val start=(index-count/2).coerceIn(0,list.size-count)
        val points=list.subList(start,start+count)
        val bound=if(delta) max(1.0,ceil(points.maxOf { abs(it.delta) })) else 0.0
        val other=extra.values.flatMap { values -> points.mapNotNull { values[it.t] } }
        val low=if(delta) -bound else floor(min(points.minOf { min(it.predicted,it.actual) },other.minOrNull() ?: Double.MAX_VALUE))
        val high=if(delta) bound else max(low+1,ceil(max(points.maxOf { max(it.predicted,it.actual) },other.maxOrNull() ?: -Double.MAX_VALUE)))
        val first=points.first().t
        val duration=max(1L,points.last().t-first)
        Row(Modifier.fillMaxWidth().height(if(full) 280.dp else 160.dp)) {
            Column(Modifier.fillMaxHeight(),verticalArrangement=Arrangement.SpaceBetween) {
                listOf(high,(low+high)/2,low).forEach { Text(it.fmt()+" ",fontSize=11.sp) }
            }
            Canvas(Modifier.weight(1f).fillMaxHeight()
                .pointerInput(first,duration,list) {
                    detectTapGestures { pos ->
                        val t=first+(duration*pos.x/size.width).toLong()
                        index=list.indices.minBy { abs(list[it].t-t) }
                    }
                }.pointerInput(list) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed=false)
                        do {
                            val e=awaitPointerEvent()
                            if(e.changes.size>=2) {
                                zoom=(zoom*e.calculateZoom()).coerceIn(1f,max(1f,list.size/2f))
                                e.changes.forEach { it.consume() }
                            }
                        } while(e.changes.any { it.pressed })
                    }
                }) {
                fun x(p:Check)=(p.t-first).toFloat()/duration*size.width
                fun y(v:Double)=((high-v)/(high-low)*size.height).toFloat()
                for(i in 0..4) {
                    val yy=size.height*i/4
                    drawLine(colors.onSurface.copy(alpha=.22f),Offset(0f,yy),Offset(size.width,yy))
                }
                points.forEachIndexed { i,p ->
                    if(delta) {
                        val c=when { abs(p.delta)<=1 -> Color(0xff39b881);abs(p.delta)<=2 -> Color(0xffe0a537);else -> Color(0xffe15a58) }
                        drawLine(c,Offset(x(p),y(0.0)),Offset(x(p),y(p.delta)),(size.width/count*.7f).coerceIn(1f,18f))
                    } else if(i>0) {
                        val prev=points[i-1]
                        drawLine(colors.onSurface,Offset(x(prev),y(prev.actual)),Offset(x(p),y(p.actual)),2f)
                        drawLine(colors.primary,Offset(x(prev),y(prev.predicted)),Offset(x(p),y(p.predicted)),3f)
                    }
                }
                val p=list[index]
                if(!delta) extra.values.forEachIndexed { j,values ->
                    points.forEachIndexed { i,q ->
                        values[q.t]?.let { v ->
                            val point=Offset(x(q),y(v))
                            drawCircle(palette[j],2f,point)
                            if(i>0) points[i-1].let { prev -> values[prev.t]?.let {
                                drawLine(palette[j],Offset(x(prev),y(it)),point,2f)
                            } }
                        }
                    }
                }
                drawLine(colors.primary,Offset(x(p),0f),Offset(x(p),size.height),2f)
                drawCircle(colors.primary,4.dp.toPx(),Offset(x(p),y(if(delta) p.delta else p.predicted)))
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(first.local(zone),fontSize=12.sp);Text(points.last().t.local(zone),fontSize=12.sp)
        }
        if(list.size>1) Slider(index.toFloat(),{index=it.roundToInt()},valueRange=0f..list.lastIndex.toFloat())
        val p=list[index]
        Text("${p.t.local(zone)} · Δ ${p.delta.fmt()} $unit\nПрогноз ${p.predicted.fmt()} · факт ${p.actual.fmt()}")
        if(!delta) extra.entries.forEachIndexed { j,(label,values) ->
            Text("● $label: ${values[p.t]?.fmt() ?: "—"} $unit",color=palette[j])
        }
    }
    if(full) Dialog({full=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                Text(rank.model.label);body();Spacer(Modifier.height(64.dp))
            }
        }
    } else body()
}
