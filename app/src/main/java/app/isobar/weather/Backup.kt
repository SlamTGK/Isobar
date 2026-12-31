package app.isobar.weather

import android.content.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.JSONObject

private val strings=setOf("name","lat","lon","region","favorites","forecastModel","metric","appearance",
    "features","graphLayers","order:h","order:d","widgets","rules","schedule","profile0","profile1","profile2")
private val integers=mapOf("mode" to Mode.entries.indices.toList(),"hours" to hourPeriods,"days" to dayPeriods,
    "step" to listOf(0,1,2,3,4,5,6,8,12))
private val booleans=setOf("hourly","dark","alerts")
private val keys=strings+integers.keys+booleans+setOf("h","d")

// Versions before 1.2 stored only the first fields of these settings.
internal fun validSetting(key:String,value:String):Boolean {
    fun matches(encoded:String,separator:Char,legacySize:Int)=
        value==encoded || value==encoded.split(separator).take(legacySize).joinToString(separator.toString())
    return when(key) {
        "forecastModel" -> ForecastModel.entries.any { it.api==value }
        "metric" -> Metric.entries.any { it.name==value }
        "order:h","order:d" -> parseRows(value).joinToString("")==value
        "features" -> Features.decode(value).encode()==value
        "graphLayers" -> GraphLayer.decode(value).joinToString(",")==value
        "appearance","profile0","profile1","profile2" -> matches(Appearance.decode(value).encode(),':',9)
        "rules" -> matches(Rules.decode(value).encode(),',',5)
        "widgets" -> matches(WidgetStyle.decode(value).encode(),':',4)
        "schedule" -> Schedule.decode(value).let { it.encode()==value && (!it.daily || it.from!=it.until) }
        else -> true
    }
}

private fun SharedPreferences.backup():String {
    val values=JSONObject(all.filterKeys { it in keys })
    values.put("name",place().name).put("lat",place().lat.toString()).put("lon",place().lon.toString())
    return JSONObject().put("isobar",1).put("settings",values).toString(2)
}

internal fun validateBackup(text:String):JSONObject {
    val root=JSONObject(text)
    require(root.get("isobar")==1)
    val v=root.getJSONObject("settings")
    for(key in v.keys()) {
        val x=v.get(key)
        require(when(key) {
            in booleans -> x is Boolean
            in integers -> x is Int && x in integers.getValue(key)
            "h","d" -> x is Int && x in 0..4095
            in strings -> x is String && (key=="favorites" || x.length<=4096 && validSetting(key,x))
            else -> false
        })
    }
    require(v.getString("name").isNotBlank() && v.getString("lat").toDouble() in -90.0..90.0 &&
        v.getString("lon").toDouble() in -180.0..180.0)
    val cities=parseCities(v.getString("favorites"))
    require(cities.distinctBy { it.key }.size==cities.size)
    if(v.has("schedule")) {
        val plan=Schedule.decode(v.getString("schedule")).forFavorites(cities)
        require(!v.optBoolean("alerts") || plan.from!=plan.until)
        v.put("schedule",plan.encode())
    }
    return v
}

private fun Context.restore(prefs:SharedPreferences,v:JSONObject) {
    val edit=prefs.edit()
    for(key in prefs.all.keys) if(key in keys || key.startsWith("cache") || key.startsWith("updated") ||
        key.startsWith("widgetStamp") || key.startsWith("widgetCache")) edit.remove(key)
    for(key in v.keys()) when(val x=v.get(key)) {
        is String -> edit.putString(key,x)
        is Boolean -> edit.putBoolean(key,x)
        is Int -> edit.putInt(key,x)
    }
    val s=Schedule.decode(v.optString("schedule"))
    val alerts=v.optBoolean("alerts")
    if(!alertAccess(alerts,s) || !scheduleAlerts(alerts,s)) {
        scheduleAlerts(false,Schedule())
        edit.putBoolean("alerts",false).putString("schedule",s.copy(morning=-1,evening=-1,status=false).encode())
    }
    edit.apply()
    stopAccuracy()
    updateWidgets(true)
    startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
}

@Composable
fun BackupDialog(model:ScreenModel,close:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(uri!=null) scope.launch {
            message=withContext(Dispatchers.IO) {
                runCatching {
                    val json=model.prefs.backup()
                    validateBackup(json)
                    val bytes=json.toByteArray()
                    require(bytes.size<=1024*1024)
                    requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use { it.write(bytes) }
                    "Копия сохранена"
                }.getOrDefault("Не удалось записать файл")
            }
        }
    }
    val load=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) scope.launch {
            preview=withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                        val b=ByteArray(1024*1024+1)
                        var total=0
                        while(total<b.size) {
                            val n=input.read(b,total,b.size-total)
                            if(n<=0) break
                            total+=n
                        }
                        require(total<b.size)
                        validateBackup(String(b,0,total,Charsets.UTF_8))
                    }
                }.getOrNull()
            }
            message=if(preview==null) "Не удалось прочитать копию Изобары. Настройки сохранены." else ""
        }
    }
    AlertDialog(close,containerColor=MaterialTheme.colorScheme.surface,title={Text("Резервная копия")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            val v=preview
            if(v==null) {
                Text("В файл JSON попадут сохранённые настройки, профили и города с координатами. Файл не зашифрован. Храните его в надёжном месте.")
                Text("Кэш, история точности и привязки виджетов к рабочему столу не переносятся.",fontSize=13.sp)
                Button({save.launch("Isobar-${java.time.LocalDate.now()}.json")},Modifier.fillMaxWidth()) { Text("Создать копию") }
                OutlinedButton({load.launch(arrayOf("*/*"))},Modifier.fillMaxWidth()) { Text("Восстановить из файла") }
            } else {
                Text("Город: ${v.getString("name")} · в избранном: ${parseCities(v.getString("favorites")).size}")
                Text("Заменить настройки и города? Приложение перезапустится. Если Android разрешает уведомления, восстановится и их расписание.")
                Button({context.restore(model.prefs,v)},enabled=!model.loading && !model.comparing) { Text("Заменить и перезапустить") }
            }
            if(message.isNotBlank()) Text(message,color=MaterialTheme.colorScheme.primary)
        }
    },confirmButton={TextButton(close) { Text(if(preview==null) "Закрыть" else "Отмена") }})
}
