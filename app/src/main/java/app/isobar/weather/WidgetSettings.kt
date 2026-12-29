package app.isobar.weather

import android.appwidget.AppWidgetManager
import android.content.ComponentName

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog

@Composable
fun WidgetSettings(model:ScreenModel,units:Units,close:()->Unit) {
    val context=LocalContext.current
    val prefs=model.prefs
    val manager=remember { AppWidgetManager.getInstance(context) }
    val canPin=remember { manager.isRequestPinAppWidgetSupported }
    val placed=remember { context.widgets().flatMap { (k,ids) -> ids.map { k to it } } }
    var instance by remember { mutableStateOf<Int?>(null) }
    var style by remember(instance) { mutableStateOf(prefs.widgetStyle(instance ?: -1)) }
    var kind by remember { mutableStateOf(WidgetKind.DAYS) }
    val colors=MaterialTheme.colorScheme
    Dialog(onDismissRequest=close) {
        Surface(shape=MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(14.dp)) {
                Text("Виджеты",fontSize=21.sp,modifier=Modifier.padding(start=4.dp))
                Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    if(placed.isNotEmpty()) {
                        Text("Настроить",color=colors.primary)
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            FilterChip(instance==null,{instance=null},{Text("Общие")})
                            placed.forEach { (k,id) ->
                                FilterChip(instance==id,{instance=id;kind=k},{Text("${k.title} · №$id")},Modifier.padding(start=5.dp))
                            }
                        }
                    }
                    if(instance==null) WidgetKind.entries.chunked(3).forEach { row ->
                        Choices(row.map { it.title },row.indexOf(kind)) { kind=row[it] }
                    }
                    val preview=remember(kind,style,model.data,model.city,model.updated,units) {
                        widgetBitmap(kind,model.city.name,model.data,model.updated,units,style).asImageBitmap()
                    }
                    Box(Modifier.fillMaxWidth().background(if(style.dark) Color(0xff50677e) else Color(0xffced9e3),
                        MaterialTheme.shapes.large).padding(5.dp),contentAlignment=Alignment.Center) {
                        Image(preview,"Предпросмотр",Modifier.widthIn(max=kind.width.dp).fillMaxWidth()
                            .aspectRatio(kind.width.toFloat()/kind.height))
                        if(kind==WidgetKind.CLOCK && model.data!=null) Text(model.data!!.now.format("HH:mm"),
                            Modifier.align(Alignment.CenterStart).fillMaxWidth(.5f),textAlign=androidx.compose.ui.text.style.TextAlign.Center,
                            fontSize=25.sp,color=if(style.dark) Color.White else Color.Black)
                    }
                    if(instance!=null) {
                        Text("Пример на данных главного экрана",fontSize=12.sp)
                        Text("Город",color=colors.primary)
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            FilterChip(style.city.isEmpty(),{style=style.copy(city="")},{Text("Текущий")})
                            model.favorites.forEach { city ->
                                FilterChip(style.city==city.key,{style=style.copy(city=city.key)},{Text(city.name)},Modifier.padding(start=4.dp))
                            }
                        }
                        Text("Модель",color=colors.primary)
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            FilterChip(style.model.isEmpty(),{style=style.copy(model="")},{Text("Основная")})
                            model.availableModels().forEach { mode ->
                                FilterChip(style.model==mode.api,{style=style.copy(model=mode.api)},{Text(mode.label)},Modifier.padding(start=4.dp))
                            }
                        }
                    }
                    if(kind in listOf(WidgetKind.HOURS,WidgetKind.GRAPH,WidgetKind.STRIP))
                        Choices(hourPeriods.map { "$it ч" },hourPeriods.indexOf(style.hours)) { style=style.copy(hours=hourPeriods[it]) }
                    if(kind==WidgetKind.LONG || kind==WidgetKind.STATION)
                        Choices(listOf("10 дней","15 дней"),if(style.days==10) 0 else 1) { style=style.copy(days=10+it*5) }
                    if(kind==WidgetKind.GRAPH)
                        Choices(listOf("Темп.","Давл.","Ветер","Влажн."),widgetMetrics.indexOf(style.metric)) { style=style.copy(metric=widgetMetrics[it]) }
                    Text(if(instance==null) "Общие настройки" else "Виджет №$instance",color=colors.primary,fontSize=14.sp)
                    Choices(listOf("Тёмный фон","Светлый фон"),if(style.dark) 0 else 1) { style=style.copy(dark=it==0) }
                    Text("Непрозрачность фона",fontSize=13.sp)
                    val levels=listOf(0,50,85,100)
                    Choices(levels.map { "$it%" },levels.indexOf(style.opacity)) { style=style.copy(opacity=levels[it]) }
                    Text("Цвет линии",fontSize=13.sp)
                    Choices(listOf("Мята","Янтарь","Сирень","Коралл"),style.palette) { style=style.copy(palette=it) }
                    if(instance==null) {
                    Text("Обновлять примерно каждые",fontSize=13.sp)
                    Choices(listOf("30 мин","1 ч","3 ч","6 ч"),WidgetStyle.periods.indexOf(style.minutes)) {
                        style=style.copy(minutes=WidgetStyle.periods[it])
                    }
                    Text(if(canPin) "После добавления выберите виджет по номеру, чтобы задать свой город, модель и оформление."
                        else "Удерживайте свободное место на рабочем столе → Виджеты → Изобара.",
                        fontSize=13.sp,lineHeight=17.sp,color=colors.onSurfaceVariant)
                    if(canPin) TextButton({
                        manager.requestPinAppWidget(ComponentName(context,providers.getValue(kind)),null,null)
                    },Modifier.fillMaxWidth(),enabled=style==WidgetStyle.decode(prefs.getString("widgets",null))) {
                        Text("Добавить на рабочий стол")
                    }
                    } else TextButton({
                        prefs.edit().remove("instance:$instance").remove("widgetMetric:$instance").apply()
                        context.updateWidgets(true)
                        close()
                    }) { Text("Вернуть общие настройки") }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(close) { Text("Отмена") }
                    Button({
                        val edit=prefs.edit().putString(instance?.let { "instance:$it" } ?: "widgets",style.encode())
                        instance?.let { edit.remove("widgetMetric:$it") }
                        edit.apply()
                        context.updateWidgets(true)
                        close()
                    }) { Text("Сохранить") }
                }
            }
        }
    }
}
