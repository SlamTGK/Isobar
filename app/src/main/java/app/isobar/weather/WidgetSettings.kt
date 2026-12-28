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
    var style by remember { mutableStateOf(WidgetStyle.decode(prefs.getString("widgets",null))) }
    var kind by remember { mutableStateOf(WidgetKind.DAYS) }
    val colors=MaterialTheme.colorScheme
    Dialog(onDismissRequest=close) {
        Surface(shape=MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(14.dp)) {
                Text("Виджеты",fontSize=21.sp,modifier=Modifier.padding(start=4.dp))
                Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Choices(listOf("2×2 Сейчас","4×2 Часы","4×3 Дни"),kind.ordinal) { kind=WidgetKind.entries[it] }
                    val preview=remember(kind,style,model.data,model.city,model.updated,units) {
                        widgetBitmap(kind,model.city.name,model.data,model.updated,units,style).asImageBitmap()
                    }
                    Box(Modifier.fillMaxWidth().background(if(style.dark) Color(0xff50677e) else Color(0xffced9e3),
                        MaterialTheme.shapes.large).padding(5.dp),contentAlignment=Alignment.Center) {
                        Image(preview,"Предпросмотр",Modifier.widthIn(max=kind.width.dp).fillMaxWidth()
                            .aspectRatio(kind.width.toFloat()/kind.height))
                    }
                    Text("Общие настройки",color=colors.primary,fontSize=14.sp)
                    Choices(listOf("Тёмный фон","Светлый фон"),if(style.dark) 0 else 1) { style=style.copy(dark=it==0) }
                    Text("Непрозрачность фона",fontSize=13.sp)
                    val levels=listOf(0,50,85,100)
                    Choices(levels.map { "$it%" },levels.indexOf(style.opacity)) { style=style.copy(opacity=levels[it]) }
                    Text("Цвет линии",fontSize=13.sp)
                    Choices(listOf("Мята","Янтарь","Сирень","Коралл"),style.palette) { style=style.copy(palette=it) }
                    Text("Обновлять примерно каждые",fontSize=13.sp)
                    Choices(listOf("30 мин","1 ч","3 ч","6 ч"),WidgetStyle.periods.indexOf(style.minutes)) {
                        style=style.copy(minutes=WidgetStyle.periods[it])
                    }
                    Text(if(canPin) "Все виджеты используют выбранный город, основную модель и сохранённое оформление."
                        else "Удерживайте свободное место на рабочем столе → Виджеты → Изобара. Город и модель общие.",
                        fontSize=13.sp,lineHeight=17.sp,color=colors.onSurfaceVariant)
                    if(canPin) TextButton({
                        manager.requestPinAppWidget(ComponentName(context,providers.getValue(kind)),null,null)
                    },Modifier.fillMaxWidth(),enabled=style==WidgetStyle.decode(prefs.getString("widgets",null))) {
                        Text("Добавить на рабочий стол")
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(close) { Text("Отмена") }
                    Button({
                        prefs.edit().putString("widgets",style.encode()).apply()
                        context.updateWidgets(true)
                        close()
                    }) { Text("Сохранить") }
                }
            }
        }
    }
}
