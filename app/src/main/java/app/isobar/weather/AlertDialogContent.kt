package app.isobar.weather

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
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
    val warnings=remember(data,draft) { data?.warnings(draft).orEmpty() }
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
        } else close()
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if(it) commit() else error="Разрешение не получено. Можно оставить только сводку в приложении."
    }
    AlertDialog(onDismissRequest=close,containerColor=colors.surface,
        title={ Text("Предупреждения",fontSize=21.sp) },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text(if(model.demoMode) "Демопрогноз · 24 часа" else "${model.city.name} · ${model.selectedModel.label} · 24 часа",
                    color=colors.primary)
                if(data!=null) Text("От ${data.now.format("dd.MM HH:mm")} по времени города. Указаны начало и пик за сутки.",fontSize=13.sp)
                if(data==null) Text("Прогноз недоступен")
                else if(warnings.isEmpty()) Text("По доступным данным совпадений нет.")
                warnings.forEach { Text(it.text(units),color=colors.onSurface) }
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
        dismissButton={ if(!model.demoMode) TextButton(close) { Text("Отмена") } },
        confirmButton={
            Column {
                if(error.isNotEmpty()) Text(error,color=colors.error,fontSize=13.sp)
                TextButton({
                    if(!model.demoMode && enabled && Build.VERSION.SDK_INT>=33 && !context.alertAccess())
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else commit()
                },enabled=model.demoMode || !enabled || draft.levels.any { it>=0 }) {
                    Text(if(model.demoMode) "Закрыть" else "Сохранить")
                }
            }
        })
}
