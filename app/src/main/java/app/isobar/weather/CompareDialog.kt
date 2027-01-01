package app.isobar.weather

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment

internal fun Forecast.match(target: Slot?, hourly: Boolean, mode: Mode, step: Int, period: Int,
                            fixedDay:Boolean=false): Slot? {
    if (target==null) return Slot(now)
    if(fixedDay) return atHour(target.w.time,target.span)
    if(target.day) {
        val date=target.w.time.toLocalDate()
        val today=now.time.toLocalDate()
        if(hourly || date.toEpochDay()-today.toEpochDay() !in mode.firstDay.toLong() until period.toLong()) return null
        return daySlot(date)
    }
    return timeline(hourly,mode,step,period).firstOrNull(target::sameInterval)
}

@Composable
internal fun CompareDialog(model: ScreenModel,current: Slot?,hourly: Boolean,mode: Mode,step: Int,period: Int,units: Units,
                  provider:Origin,fixedDay:Boolean,close: ()->Unit, choose: (ForecastModel)->Unit) {
    val colors=MaterialTheme.colorScheme
    val target=current
    var expanded by remember(model.city) { mutableStateOf<ForecastModel?>(null) }
    val title=when {
        target==null -> "Сейчас"
        target.day -> target.w.format("d MMMM · день / ночь")
        else -> target.w.format("d MMM · HH:mm") + " · ${target.span} ч"
    }
    AlertDialog(onDismissRequest=close,containerColor=colors.surface,
        title={
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Сравнить прогнозы",Modifier.weight(1f),fontSize=20.sp)
                IconButton({model.compare(force=true)},enabled=!model.loading && !model.comparing) {
                    Icon(Icons.Default.Refresh,"Обновить все модели",tint=colors.primary)
                }
            }
        },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("${model.city.name} · $title",color=colors.primary)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(provider.fullMode,fontWeight=FontWeight.SemiBold)
                        Text("Источник: ${provider.name}",color=colors.primary)
                    }
                    Explain(provider.fullMode,listOf(modeHelp.getOrElse(provider.mode) { modeHelp.first() },
                        provider.details,provider.context).filter { it.isNotBlank() }.joinToString("\n\n"))
                }
                if(model.comparing) LinearProgressIndicator(Modifier.fillMaxWidth())
                model.availableModels().forEach { option ->
                    val active=option==model.selectedModel
                    val used=option in provider.sources
                    val open=expanded==option
                    val report=model.reports[option]
                    val slot=remember(report,target,hourly,mode,step,period,fixedDay) {
                        report?.forecast?.match(target,hourly,mode,step,period,fixedDay)
                    }
                    Column(Modifier.fillMaxWidth().background(
                        (if(used) colors.primary else colors.onSurface).copy(alpha=if(used) .12f else .05f),
                        RoundedCornerShape(14.dp)).clickable { expanded=if(open) null else option }.padding(12.dp)) {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            Text(option.label+if(open) " ▴" else " ▾",Modifier.weight(1f),
                                color=if(used) colors.primary else colors.onSurface,fontWeight=FontWeight.Bold)
                            if(slot!=null) Text(units.temp(slot.w.temp).deg() + if(slot.day) " / ${units.temp(slot.night).deg()}" else "",
                                fontWeight=FontWeight.Bold,color=colors.onSurface)
                        }
                        val tags=listOfNotNull(if(active) "Основная" else null,
                            if(used && (!active || provider.sources.size>1)) "В прогнозе" else null,
                            report?.let { (if(it.fresh()) "Обновлено " else "Устарело · ")+(it.stamp/1000).local(it.forecast.now.time.zone) })
                        if(tags.isNotEmpty()) Text(tags.joinToString(" · "),color=if(used) colors.primary else colors.onSurfaceVariant,
                            fontSize=12.sp,lineHeight=16.sp)
                        if(slot==null) Text(if(model.comparing && report==null) "Загрузка…" else "Нет данных для периода")
                        if(open) {
                            Spacer(Modifier.height(8.dp))
                            Text(option.agency,fontWeight=FontWeight.SemiBold)
                            slot?.w?.let { w ->
                                Text("Ветер ${units.windText(w.speed)} · влажность ${w.humidity.number()}% · осадки ${units.rainText(w.mm)}",fontSize=13.sp)
                            }
                            if(report!=null) {
                                val last=report.forecast.hours.lastOrNull { it.temp!=null }
                                if(target==null) Text("Данные на ${report.forecast.now.format("dd.MM HH:mm")}",fontSize=13.sp)
                                if(!report.fresh()) Text("Устарело · исключено из подбора")
                                last?.let { Text("Температура до ${it.format("dd.MM HH:mm")}",fontSize=13.sp) }
                            }
                            if(!active) {
                                if(provider.mode!=0) Text("Режим подбора сохранится.",fontSize=12.sp,color=colors.onSurfaceVariant)
                                OutlinedButton({choose(option)},enabled=!model.loading,modifier=Modifier.fillMaxWidth()) {
                                    Text("Сделать основной")
                                }
                            }
                        }
                    }
                }
            }
        },confirmButton={ TextButton(close) { Text("Закрыть") } })
}

@Composable
internal fun Agreement(model:ScreenModel,target:Slot?,hourly:Boolean,mode:Mode,step:Int,period:Int,units:Units,fixedDay:Boolean) {
    LaunchedEffect(model.city,model.updated,model.loading) { if(!model.loading) model.compare() }
    val reports=model.reports
    val models=model.availableModels()
    val range=remember(reports,models,target,hourly,mode,step,period,fixedDay) {
        models.mapNotNull { m -> reports[m]?.takeIf { it.fresh() }?.forecast?.match(target,hourly,mode,step,period,fixedDay)?.w?.temp }
    }
    if(range.size<2) return
    val low=range.min();val high=range.max()
    val level=when { high-low<=2 -> "высокое";high-low<=WIDE_SPREAD -> "среднее";else -> "низкое" }
    Text("Согласие моделей (${range.size}): $level · ${units.temp(low).deg()}…${units.temp(high).deg()}"+if(target?.day==true) " днём" else "",
        fontSize=13.sp,color=MaterialTheme.colorScheme.primary)
}
