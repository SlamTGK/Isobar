package app.isobar.weather

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import java.time.ZoneId

@Composable
internal fun Coverage(rows:List<Point>,selected:String?,lead:Int,metric:Field,models:List<ForecastModel>,days:Int) {
    var show by remember { mutableStateOf(false) }
    TextButton({show=!show}) {Text(if(show) "Скрыть покрытие ▴" else "Сколько проверок у каждой модели? ▾")}
    if(!show) return
    val lines by produceState<List<String>>(emptyList(),rows,selected,lead,metric,models,days) {
        value=withContext(Dispatchers.Default) {
            val now=epoch()
            val facts=Facts(rows.filter { it.id==selected },metric,now,lead==0)
            val pairs=matches(rows,facts,lead,metric,models,now-days*86400L)
            val max=pairs.values.maxOfOrNull { it.size } ?: 0
            models.map { m ->
                val count=pairs[m].orEmpty().size
                val total=rows.count { it.id==m.name && it.lead==lead }
                "${m.label}: $count из $total"+when {
                    total==0 -> " · нет прогнозов"
                    count<30 || count<max*.6 -> " · мало проверок"
                    else -> ""
                }
            }
        }
    }
    Text("Проверки / сохранённые прогнозы до пересечения часов. Пропуски возможны и у станции.",fontSize=13.sp)
    lines.forEach { Text(it,fontSize=13.sp) }
}

private data class Evaluation(val stats:List<Performance>,val total:Int,val pending:Int,val first:Long?)

@Composable
internal fun BenefitPanel(model:ScreenModel,db:Journal,rows:List<Point>,selected:String?,zone:ZoneId,
                          period:MutableIntState,revision:Int) {
    val primary=model.selectedModel
    val city=model.city
    var days by period
    var lead by remember { mutableIntStateOf(24) }
    var metric by remember(lead,selected) { mutableStateOf(Field.TEMP) }
    val fields=factors
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("Помог ли подбор?",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
        Explain("Помог ли подбор?","Варианты рассчитываем заранее на одних данных. Каждый сравниваем с обычным прогнозом для тех же часов, включая возврат к основной модели. Положительный выигрыш означает меньшую ошибку. «Медиана» — середина отсортированных температур для контроля.")
    }
    Text("Основная: ${primary.label} · с момента начала записи",fontSize=13.sp)
    if(!db.options.getBoolean("verify",true)) Text("Запись выключена в настройках точности. Доступна сохранённая история.")
    Strip(historyPeriods.map { "$it дней" },historyPeriods.indexOf(days)) { days=historyPeriods[it] }
    val terms=verificationLeads
    Strip(terms.map(::trialLabel),terms.indexOf(lead)) { lead=terms[it] }
    if(lead<DAY_HIGH) Strip(fields.map { it.label },fields.indexOf(metric)) { metric=fields[it] }
    else Text("Завтрашний день 06–18 или следующая ночь 18–06. Нужны замеры за каждый час. При равенстве берём первый час.",fontSize=13.sp)
    if(lead==0) Text("Текущая оценка: проверяем только замеры, сделанные после получения данных.",fontSize=13.sp)
    if(selected==null) { Text("Выберите источник наблюдений.");return }
    if(selected.startsWith("+")) Text(if(selected.reference(metric)=="#") "Проверка по вашим отметкам" else "Проверка по станции",fontSize=13.sp)
    val evaluation by produceState<Evaluation?>(null,rows,selected,primary,days,lead,metric,revision,db.trialRevision.intValue) {
        value=null
        value=withContext(Dispatchers.IO) {
            val trials=db.trialRows(city,selected,primary,lead,days)
            val now=epoch()
            val waiting=trials.map { row ->
                if(row.lead<DAY_HIGH) row.t else intervalHours(java.time.Instant.ofEpochSecond(row.t).atZone(zone)).last()+3600
            }.filter { it>now }
            Evaluation(verify(trials,rows,selected,metric,now,zone),trials.size-waiting.size,waiting.size,waiting.minOrNull())
        }
    }
    val data=evaluation ?: return
    Text("Срок наступил: ${data.total} · ожидают: ${data.pending}",fontSize=13.sp)
    if(data.stats.isEmpty()) {
        Text(data.first?.let { "Ближайшая проверка после ${it.local(zone)}." } ?: "Пока нет сопоставимых наблюдений.")
        Text("Откройте сравнение моделей при наличии свежей станции или выберите «Мои отметки» в подборе. Для регулярной проверки включите сбор через шестерёнку. Архив прошлых прогнозов не содержит решений приложения.",fontSize=14.sp)
    }
    for(s in data.stats) key(s.index) {
        val e=s.evidence
        val n=s.result.pairs.size
        val number=metric.numeric
        val unit=when(metric) { Field.TEMP -> "°C";Field.WIND -> "м/с";else -> "пунктов" }
        fun display(x:Double)=(if(number) x else 100*x).fmt()
        fun score(r:Rank)=if(number) "${display(r.error)} $unit" else if(!r.hasScore) "—" else "${display(1-r.loss)} из 100"
        val status=when {
            n<30 || e.days<7 -> "Мало данных"
            metric.event && (s.result.hits+s.result.missed<5 || s.result.wetEpisodes<2 ||
                s.result.pairs.filter { it.actual==1.0 }.map { it.t.date(zone) }.distinct().size<3) -> "Мало эпизодов осадков"
            e.stable -> "Устойчивое преимущество"
            e.gain<=-metric.threshold() && e.high<0 -> "Основная точнее"
            else -> "Разница неубедительна"
        }
        Surface(Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.medium,
            color=MaterialTheme.colorScheme.primary.copy(alpha=.08f)) {
            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                Text(strategies[s.index],color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.titleMedium)
                Text("${if(number) "Ошибка" else "Балл"}: ${score(s.result)} · основная ${score(s.baseline)}")
                Text(if(s.result.hasScore && s.baseline.hasScore) "$status · выигрыш ${display(e.gain)} $unit"
                    else "Нет событий для сравнения баллов",fontSize=14.sp)
                Text("Проверено $n из ${data.total} · дней ${e.days} · выиграно дней ${e.wins}",fontSize=13.sp)
                var details by remember { mutableStateOf(false) }
                TextButton({details=!details}) {Text(if(details) "Свернуть" else "Подробности")}
                if(details) {
                    if(e.days>=7 && s.result.hasScore && s.baseline.hasScore) Text("Диапазон выигрыша по блокам дней: ${display(e.low)}…${display(e.high)} $unit")
                    Text("Изменилось значений: ${s.changes} из $n"+(s.gainOnChanges?.let { " · выигрыш на заменах ${display(it)} $unit" } ?: ""))
                    if(s.index in 1..3) Text("Режим был выбран при расчёте на экране: ${s.shownCount} из $n")
                    if(number) {
                        Text("В пределах ±1 / ±2 / ±3 $unit: "+(1..3).joinToString(" / ") { "${s.result.percent(it.toDouble()).fmt()}%" })
                        Text("В 90% проверок ошибка до ${s.result.pairs.p90().fmt()} $unit")
                        s.timing?.let { Text("Средняя ошибка времени экстремума: ${it.fmt()} ч") }
                        s.bySpread.forEach { (level,checks) ->
                            Text("Разброс $level: средняя ошибка ${checks.map { kotlin.math.abs(it.delta) }.average().fmt()} °C · ${checks.size} проверок",fontSize=13.sp)
                        }
                    } else if(metric==Field.RAIN) Text("Эпизодов осадков ${s.result.wetEpisodes} · попаданий ${s.result.hits} · пропусков ${s.result.missed} · ложных ${s.result.falseAlarm}")
                }
            }
        }
    }
    AccuracyHelp("Насколько устойчив результат?","Проверяем выигрыш в обеих половинах периода и в 200 повторных выборках блоков из двух соседних дней. Показываем центральные 90% оценок. Это ориентир по прошлым данным. Для неба баллы учитывают размер расхождения, для осадков — пропуски и ложные тревоги.")
}
