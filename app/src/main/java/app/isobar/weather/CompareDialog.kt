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
                  provider:String,close: ()->Unit, choose: (ForecastModel)->Unit) {
    val colors=MaterialTheme.colorScheme
    val target=current?.takeUnless { it.w==model.data?.now }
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
                Text(provider,fontSize=14.sp,lineHeight=19.sp)
                if(model.comparing) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(Feature.ACCURACY in Features.decode(model.prefs.getString("features",null))) AccuracyPanel(model,units,result)
                model.availableModels().forEach { option ->
                    val active=option==model.selectedModel
                    val report=model.reports[option]
                    val slot=remember(report,target,hourly,mode,step,period) {
                        report?.forecast?.match(target,hourly,mode,step,period)
                    }
                    Column(Modifier.fillMaxWidth().background(
                        (if(active) colors.primary else colors.onSurface).copy(alpha=if(active) .14f else .05f),
                        RoundedCornerShape(14.dp)).clickable { choose(option) }.padding(12.dp)) {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            Text((if(active) "✓ " else "") + when(option) {
                                ForecastModel.AUTO -> "Open-Meteo"
                                ForecastModel.GFS -> "GFS · NOAA"
                                ForecastModel.ECMWF -> "ECMWF · IFS"
                                ForecastModel.ICON -> "ICON · DWD"
                                ForecastModel.GEM -> "GEM · Канада"
                                ForecastModel.ARPEGE -> "ARPEGE · Франция"
                                ForecastModel.MET -> "MET.no · смесь"
                            },color=if(active) colors.primary else colors.onSurface,fontWeight=FontWeight.Bold)
                            if(slot!=null) Text(units.temp(slot.w.temp).deg() + if(slot.day) " / ${units.temp(slot.night).deg()}" else "",
                                fontWeight=FontWeight.Bold,color=colors.onSurface)
                        }
                        report?.forecast?.hours?.lastOrNull { it.temp!=null }?.let {
                            Text("Температура до ${it.format("dd.MM HH:mm")}",fontSize=12.sp,color=colors.onSurfaceVariant)
                        }
                        if(slot==null) Text(if(model.comparing && report==null) "Загрузка…" else "Нет данных для периода")
                        else {
                            val w=slot.w
                            Text("${units.windText(w.speed)}  ·  ${w.humidity.number()}%  ·  ${units.rainText(w.mm)}",fontSize=14.sp)
                            val stamp=Instant.ofEpochMilli(report!!.stamp).atZone(w.time.zone)
                            val label=if(target==null) "${w.format("dd.MM HH:mm")} · " else ""
                            Text(label+"Обновлено "+stamp.format(DateTimeFormatter.ofPattern("dd.MM HH:mm")),
                                fontSize=11.sp,color=colors.onSurfaceVariant)
                        }
                    }
                }
                Text("Нажатие меняет основную модель. Локальный подбор настраивается отдельно. Open-Meteo выбирает по своим правилам.",
                    fontSize=12.sp,lineHeight=16.sp)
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
