package app.isobar.weather

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*

@Composable
fun AlertDialogContent(model: ScreenModel,data: Forecast?,rules: Rules,units: Units,
                       close: ()->Unit,save: (Rules)->Unit) {
    val prefs=model.prefs
    val context=LocalContext.current
    val colors=MaterialTheme.colorScheme
    var draft by remember { mutableStateOf(rules) }
    var enabled by remember { mutableStateOf(prefs.getBoolean("alerts",false)) }
    var plan by remember { mutableStateOf(Schedule.decode(prefs.getString("schedule",null))) }
    val needsPermission=enabled || plan.daily || plan.status
    var error by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf(rules) }
    val warnings=remember(data,active) { data?.warnings(active).orEmpty() }
    if(!editing) {
        AlertDialog(onDismissRequest=close,containerColor=colors.surface,
            title={ Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Предупреждения",Modifier.weight(1f),fontSize=19.sp)
                IconButton({ draft=active; error=""; enabled=prefs.getBoolean("alerts",false)
                    plan=Schedule.decode(prefs.getString("schedule",null)).forFavorites(model.favorites); editing=true }) {
                    Icon(Icons.Default.Settings,"Настройки предупреждений",tint=colors.primary)
                }
            } },
            text={ Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(data==null) Text("Прогноз недоступен")
                else {
                    if(warnings.isEmpty()) Text(if(active.levels.none { it>=0 }) "Предупреждения выключены" else "По доступным данным предупреждений нет.")
                    warnings.forEach { HorizontalDivider(); Text(it.text(units),color=colors.onSurface) }
                }
            } },confirmButton={ TextButton(close) { Text("Закрыть") } })
        return
    }
    fun commit() {
        if(!model.demoMode) {
            if(!enabled && !plan.daily && plan.from==plan.until) plan=plan.copy(from=-1)
            if(needsPermission && !context.alertAccess(enabled,plan)) {
                error="Разрешите уведомления в настройках Android или выключите фоновую проверку."
                return
            }
            if(!context.scheduleAlerts(enabled,plan)) {
                error="Android не смог запланировать проверку."
                return
            }
            prefs.edit().putString("rules",draft.encode()).putBoolean("alerts",enabled)
                .putString("schedule",plan.encode()).apply()
            if(plan.status && data!=null) context.showTemperature(data,model.city,units,model.updated)
            save(draft)
        }
        active=draft
        editing=false
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if(it) commit() else error="Разрешение не получено. Можно оставить только сводку в приложении."
    }
    AlertDialog(onDismissRequest={editing=false},containerColor=colors.surface,
        title={ Text("Пороги и уведомления",fontSize=21.sp) },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                if(model.demoMode) Text("Только до закрытия окна")
                HorizontalDivider()
                if(!model.demoMode) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Уведомлять об опасностях",Modifier.weight(1f),color=colors.onSurface)
                        Switch(enabled,{ enabled=it; error="" })
                    }
                    Toggle("Температура в строке состояния",plan.status) { plan=plan.copy(status=it) }
                    @Composable fun timer(label:String,value:Int,default:Int,change:(Int)->Unit) {
                        Toggle(label,value>=0) { change(if(it) default else -1) }
                        if(value>=0) HourPicker(value,change)
                    }
                    timer("Утром на сегодня",plan.morning,7) { plan=plan.copy(morning=it) }
                    timer("Вечером на завтра",plan.evening,20) { plan=plan.copy(evening=it) }
                    if(enabled || plan.daily) {
                        timer("Тихие часы · с",plan.from,22) { plan=plan.copy(from=it) }
                        if(plan.from>=0) {
                            Text("До",fontSize=13.sp)
                            HourPicker(plan.until) { plan=plan.copy(until=it) }
                        }
                        val extra=model.favorites.filter { it.key!=model.city.key }
                        if(extra.isNotEmpty()) Text("Кроме текущего города · до 5",color=colors.primary)
                        extra.forEach { city ->
                            Toggle(city.name,city.key in plan.extra) {
                                if(!it || plan.extra.size<5) plan=plan.copy(extra=if(it) plan.extra+city.key else plan.extra-city.key)
                            }
                        }
                    }
                    Text("Расписание по часам телефона, прогноз по времени города. Android может задержать проверку. Сводка пропускается через 3 часа. В строке состояния — только текущий город.",fontSize=13.sp,lineHeight=17.sp)
                    HorizontalDivider()
                    Text("Пороги предупреждений",color=colors.primary)
                }
                Risk.entries.forEach { risk ->
                    val level=draft.level(risk)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(risk.title,Modifier.weight(1f),color=colors.onSurface)
                        Switch(level>=0,{ draft=draft.set(risk,if(it) maxOf(0,Rules().level(risk)) else -1) })
                    }
                    if(level>=0 && risk.thresholds.isNotEmpty()) {
                        val custom=draft.custom[risk]
                        Choices(risk.thresholds.map { risk.label(it,units) },if(custom==null) level else -1) { draft=draft.set(risk,it) }
                        var writing by remember(risk) { mutableStateOf(false) }
                        TextButton({writing=!writing}) { Text(if(custom!=null) "Свой порог: ${risk.label(custom,units)}" else "Свой порог…") }
                        if(writing) {
                            var raw by remember { mutableStateOf(custom?.toString().orEmpty()) }
                            val n=raw.replace(',','.').toDoubleOrNull()
                            val unit=when(risk) {
                                Risk.WET -> "мм"
                                Risk.DROP -> "гПа"
                                Risk.WIND -> "м/с"
                                else -> "°C"
                            }
                            OutlinedTextField(raw,{raw=it.take(8)},label={Text("Значение, $unit")},singleLine=true)
                            Text("Диапазон ${risk.range()} $unit",fontSize=12.sp)
                            TextButton({draft=draft.copy(custom=draft.custom+(risk to n!!)); writing=false},
                                enabled=n!=null && n in risk.range()) { Text("Применить порог") }
                        }
                    }
                }
                Text("Мороз — до порога включительно. Жара, осадки, ветер и падение давления — от порога. Расчёт по прогнозу, без официальных экстренных оповещений.",fontSize=13.sp)
            }
        },
        dismissButton={ TextButton({editing=false}) { Text("Отмена") } },
        confirmButton={
            Column {
                val invalidQuiet=(enabled || plan.daily) && plan.from==plan.until
                if(invalidQuiet) Text("Начало и конец тихих часов должны отличаться.",color=colors.error,fontSize=13.sp)
                else if(error.isNotEmpty()) Text(error,color=colors.error,fontSize=13.sp)
                TextButton({
                    if(!model.demoMode && needsPermission && Build.VERSION.SDK_INT>=33 && !context.alertAccess(enabled,plan))
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else commit()
                },enabled=model.demoMode || ((!enabled || draft.levels.any { it>=0 }) && !invalidQuiet)) {
                    Text(if(model.demoMode) "Применить" else "Сохранить")
                }
            }
        })
}

@Composable
private fun HourPicker(hour:Int,change:(Int)->Unit) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
        OutlinedButton({change((hour+23)%24)}) { Text("−") }
        Text("${hour.toString().padStart(2,'0')}:00")
        OutlinedButton({change((hour+1)%24)}) { Text("+") }
    }
}
