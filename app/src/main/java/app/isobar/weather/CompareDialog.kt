package app.isobar.weather

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.format.DateTimeFormatter

internal fun Forecast.match(target: Slot?, hourly: Boolean, mode: Mode, step: Int, period: Int): Slot? {
    if (target==null) return Slot(now)
    return timeline(hourly,mode,step,period).firstOrNull(target::sameInterval)
}

@Composable
internal fun CompareDialog(model: ScreenModel,current: Slot?,hourly: Boolean,mode: Mode,step: Int,period: Int,units: Units,result:PersonalResult?,
                  provider:Origin,close: ()->Unit, choose: (ForecastModel)->Unit) {
    val colors=MaterialTheme.colorScheme
    val target=current
    var expanded by remember(model.city) { mutableStateOf<ForecastModel?>(null) }
    val title=when {
        target==null -> "Сейчас"
        target.day -> target.w.format("d MMMM · день / ночь")
        else -> target.w.format("d MMM · HH:mm") + " · ${target.span} ч"
    }
    LaunchedEffect(model.city.key) { model.compare() }
    AlertDialog(onDismissRequest=close,containerColor=colors.surface,
        title={ Text("Сравнить прогнозы",fontSize=21.sp) },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("${model.city.name} · $title",color=colors.primary)
                Column {
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                        Text("Режим: ${provider.fullMode}",Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
                        Explain(provider.fullMode,modeHelp.getOrElse(provider.mode) { modeHelp.first() })
                    }
                    Text("Используется: ${provider.name}",color=colors.primary)
                    Text("Основная модель: ${model.selectedModel.label}")
                }
                if(model.comparing && provider.mode!=0) Text("Проверяем доступные модели…",fontSize=13.sp)
                else if(provider.details.isNotEmpty()) {
                    val lines=provider.details.lines()
                    if(lines.size<=2) Text(provider.details,fontSize=13.sp,lineHeight=18.sp,color=colors.onSurfaceVariant)
                    else {
                        Text(lines.first(),fontSize=13.sp,color=colors.onSurfaceVariant)
                        AccuracyHelp("Почему выбран этот прогноз?",provider.details)
                    }
                }
                if(model.comparing) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if(provider.context.isNotEmpty()) AccuracyHelp("Какие данные вошли в расчёт?",provider.context)
                TextButton({model.compare(force=true)},enabled=!model.loading && !model.comparing) { Text("Обновить все модели") }
                if(Feature.ACCURACY in Features.decode(model.prefs.getString("features",null))) AccuracyPanel(model,units,result)
                Text("Нажмите на модель для подробностей",fontSize=12.sp,lineHeight=16.sp,color=colors.onSurfaceVariant)
                model.availableModels().forEach { option ->
                    val active=option==model.selectedModel
                    val used=option in provider.sources
                    val open=expanded==option
                    val report=model.reports[option]
                    val slot=remember(report,target,hourly,mode,step,period) {
                        report?.forecast?.match(target,hourly,mode,step,period)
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
                        if(active || used) Text(listOfNotNull(if(active) "Основная" else null,
                            if(used) (if(target==null) "Используется сейчас" else "В прогнозе") else null).joinToString(" · "),
                            color=colors.primary,fontSize=12.sp,lineHeight=16.sp)
                        if(slot==null) Text(if(model.comparing && report==null) "Загрузка…" else "Нет данных для периода")
                        else {
                            val w=slot.w
                            Text("💨 ${units.windText(w.speed)}   💧 ${w.humidity.number()}%   🌧 ${units.rainText(w.mm)}",fontSize=13.sp,lineHeight=18.sp)
                        }
                        val last=report?.forecast?.hours?.lastOrNull { it.temp!=null }
                        last?.let { Text("Прогноз до ${it.format("d MMMM")}",fontSize=12.sp,lineHeight=16.sp,color=colors.onSurfaceVariant) }
                        if(open) {
                            Spacer(Modifier.height(8.dp))
                            Text(option.agency,fontWeight=FontWeight.SemiBold)
                            Text("💨 Ветер · 💧 Влажность · 🌧 Осадки",fontSize=12.sp,lineHeight=17.sp)
                            if(report!=null) {
                                val stamp=Instant.ofEpochMilli(report.stamp).atZone(report.forecast.now.time.zone)
                                if(target==null) Text("Данные на ${report.forecast.now.format("dd.MM HH:mm")}",fontSize=13.sp)
                                Text("Загружено ${stamp.format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))}",fontSize=13.sp)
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
internal fun Agreement(model:ScreenModel,target:Slot?,hourly:Boolean,mode:Mode,step:Int,period:Int,units:Units) {
    LaunchedEffect(model.city,model.updated,model.loading) { if(!model.loading) model.compare() }
    val reports=model.reports
    val models=model.availableModels()
    val range=remember(reports,models,target,hourly,mode,step,period) {
        models.mapNotNull { m -> reports[m]?.takeIf { it.fresh() }?.forecast?.match(target,hourly,mode,step,period)?.w?.temp }
    }
    if(range.size<2) return
    val low=range.min();val high=range.max()
    val level=when { high-low<=2 -> "высокое";high-low<=5 -> "среднее";else -> "низкое" }
    Text("Согласие моделей (${range.size}): $level · ${units.temp(low).deg()}…${units.temp(high).deg()}"+if(target?.day==true) " днём" else "",
        fontSize=13.sp,color=MaterialTheme.colorScheme.primary)
}
