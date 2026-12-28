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
    var error by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf(rules) }
    val warnings=remember(data,active) { data?.warnings(active).orEmpty() }
    if(!editing) {
        AlertDialog(onDismissRequest=close,containerColor=colors.surface,
            title={ Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Предупреждения",Modifier.weight(1f),fontSize=19.sp)
                IconButton({ draft=active; error=""; enabled=prefs.getBoolean("alerts",false); editing=true }) {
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
            if(enabled && !context.alertAccess()) {
                error="Разрешите уведомления в настройках Android или выключите фоновую проверку."
                return
            }
            if(!context.scheduleAlerts(enabled)) {
                error="Android не смог запланировать проверку."
                return
            }
            prefs.edit().putString("rules",draft.encode()).putBoolean("alerts",enabled).apply()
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
                        Text("Уведомления",Modifier.weight(1f),color=colors.onSurface)
                        Switch(enabled,{ enabled=it; error="" })
                    }
                    Text("Проверять выбранный город и модель примерно раз в час. Android может задержать проверку.",fontSize=13.sp)
                }
                Risk.entries.forEach { risk ->
                    val level=draft.level(risk)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(risk.title,Modifier.weight(1f),color=colors.onSurface)
                        Switch(level>=0,{ draft=draft.set(risk,if(it) Rules().level(risk) else -1) })
                    }
                    if(level>=0 && risk.thresholds.isNotEmpty()) {
                        Choices(risk.thresholds.map { risk.label(it,units) },level) { draft=draft.set(risk,it) }
                    }
                }
                Text("Температура — до порога включительно, осадки и ветер — от порога. Расчёт по прогнозу, без официальных экстренных оповещений.",fontSize=13.sp)
            }
        },
        dismissButton={ TextButton({editing=false}) { Text("Отмена") } },
        confirmButton={
            Column {
                if(error.isNotEmpty()) Text(error,color=colors.error,fontSize=13.sp)
                TextButton({
                    if(!model.demoMode && enabled && Build.VERSION.SDK_INT>=33 && !context.alertAccess())
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else commit()
                },enabled=model.demoMode || !enabled || draft.levels.any { it>=0 }) {
                    Text(if(model.demoMode) "Применить" else "Сохранить")
                }
            }
        })
}
