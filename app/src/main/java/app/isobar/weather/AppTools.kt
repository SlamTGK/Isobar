package app.isobar.weather

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

private const val REPO="https://github.com/SlamTGK/Isobar"

internal fun newerVersion(remote:String,installed:String):Boolean {
    fun parts(value:String)=value.removePrefix("v").substringBefore("-").split('.').map { it.toInt() }
    val a=parts(remote)
    val b=parts(installed)
    for(i in 0 until maxOf(a.size,b.size)) {
        val x=a.getOrElse(i) { 0 }
        val y=b.getOrElse(i) { 0 }
        if(x!=y) return x>y
    }
    return '-' in installed
}

@Composable
fun AboutDialog(close:()->Unit) {
    val context=LocalContext.current
    val uri=LocalUriHandler.current
    val scope=rememberCoroutineScope()
    val version=remember { context.packageManager.getPackageInfo(context.packageName,0).versionName.orEmpty() }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val c=MaterialTheme.colorScheme
    fun open(link:String) {
        runCatching { uri.openUri(link) }.onFailure { result="Не удалось открыть ссылку" }
    }
    AlertDialog(close,containerColor=c.surface,title={
        Row(verticalAlignment=Alignment.CenterVertically) {
            Image(painterResource(R.drawable.isobar),null,Modifier.size(54.dp))
            Column(Modifier.padding(start=14.dp)) {
                Text("Изобара")
                Text("Версия $version · SlamTGK",fontSize=14.sp,color=c.primary)
            }
        }
    },text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Прогноз погоды без рекламы. Открытый исходный код · MIT.",fontSize=14.sp)
            Spacer(Modifier.height(10.dp))
            Button({
                busy=true
                scope.launch {
                    try {
                        val latest=withContext(Dispatchers.IO) {
                            JSONObject(OpenMeteo.get("https://api.github.com/repos/SlamTGK/Isobar/releases/latest")).getString("tag_name")
                        }
                        result=if(newerVersion(latest,version)) "Доступна версия $latest" else "Новых версий нет · последний релиз $latest"
                    } catch(e:CancellationException) { throw e }
                    catch(_:Exception) { result="GitHub недоступен. Попробуйте позже." }
                    finally { busy=false }
                }
            },Modifier.fillMaxWidth(),enabled=!busy) { Text(if(busy) "Проверяем…" else "Проверить обновления") }
            if(result.isNotBlank()) Text(result,fontSize=14.sp,color=c.primary)
            Spacer(Modifier.height(12.dp))
            val help="$REPO/blob/main/docs/help"
            listOf("Справка" to "$help/README.md","Графики" to "$help/guide.md",
                "GitHub" to REPO,"Релизы" to "$REPO/releases/latest",
                "Telegram" to "https://t.me/slamtgk","4PDA" to "https://4pda.to/forum/index.php?showtopic=1132625")
                .chunked(2).forEachIndexed { i,links ->
                Row(Modifier.fillMaxWidth().padding(bottom=6.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    links.forEach { (name,url) ->
                        Surface(Modifier.weight(1f).clickable { open(url) },shape=MaterialTheme.shapes.medium,
                            color=if(i==0) c.primary.copy(alpha=.14f) else c.onSurface.copy(alpha=.06f)) {
                            Row(Modifier.heightIn(min=48.dp).padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(name,color=if(i==0) c.primary else c.onSurface,fontSize=14.sp)
                                    if(name=="Telegram") Text("@slamtgk",fontSize=12.sp,lineHeight=14.sp,color=c.onSurfaceVariant)
                                }
                                Text("↗",color=c.primary)
                            }
                        }
                    }
                }
            }
            TextButton({open("$REPO/blob/main/PRIVACY.md")}) { Text("Конфиденциальность ↗") }
            var sources by remember { mutableStateOf(false) }
            TextButton({sources=!sources}) { Text("Источники данных "+if(sources) "▴" else "▾") }
            if(sources) {
                listOf("© Open-Meteo · CC BY 4.0" to "https://open-meteo.com/",
                    "Наблюдения · NOAA METAR" to "https://aviationweather.gov/",
                    "Луна · commons-suncalc" to "https://github.com/shred/commons-suncalc").forEach { (name,url) ->
                    TextButton({open(url)}) { Text("$name ↗") }
                }
            }
        }
    },confirmButton={ TextButton(close) { Text("Закрыть") } })
}

@Composable
fun StyleProfiles(style:Appearance,load:(Appearance)->Unit) {
    val prefs=LocalContext.current.getSharedPreferences("weather",0)
    var index by remember { mutableIntStateOf(0) }
    var saved by remember(index) { mutableStateOf(prefs.getString("profile$index",null)) }
    Text("Профили стиля и единиц",color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=13.sp)
    Choices(listOf("Профиль 1","Профиль 2","Профиль 3"),index) { index=it }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
        TextButton({ saved=style.encode();prefs.edit().putString("profile$index",saved).apply() }) {
            Text(if(saved==null) "Записать" else if(saved==style.encode()) "Записано ✓" else "Перезаписать")
        }
        TextButton({load(Appearance.decode(saved))},enabled=saved!=null) { Text("Применить") }
    }
}

private fun Context.chartIntent(data:Forecast,title:String,hourly:Boolean,units:Units,dark:Boolean,palette:Int):Intent {
    val plot=widgetBitmap(if(hourly) WidgetKind.HOURS else WidgetKind.DAYS,title,data,
        data.now.time.toInstant().toEpochMilli(),units,WidgetStyle(100,dark,palette))
    val image=Bitmap.createBitmap(plot.width,plot.height+150,Bitmap.Config.ARGB_8888)
    val c=Canvas(image)
    c.drawColor(if(dark) 0xff091523.toInt() else 0xffeaf1fa.toInt())
    val p=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color=if(dark) 0xff72e3cc.toInt() else 0xff00695c.toInt()
        textSize=38f
    }
    val range=if(hourly) "24 часа" else "7 дней"
    c.drawText("Изобара    /    ${data.now.format("d MMMM")}    /    $range · ${units.degrees}",36f,55f,p)
    c.drawBitmap(plot,0f,80f,null)
    p.textSize=29f
    c.drawText("Данные © Open-Meteo · CC BY 4.0    /    open-meteo.com",36f,image.height-24f,p)
    val dir=File(cacheDir,"shared").apply { mkdirs() }
    dir.listFiles()?.filter { System.currentTimeMillis()-it.lastModified()>86400000 }?.forEach { it.delete() }
    val file=File.createTempFile("Isobar-",".png",dir)
    file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
    val uri=FileProvider.getUriForFile(this,"$packageName.shares",file)
    return Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM,uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

@Composable
fun ShareButton(model:ScreenModel,data:Forecast,hourly:Boolean,units:Units,dark:Boolean,palette:Int) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    TextButton({
        busy=true
        val title="${model.city.name} · ${model.selectedModel.label}"
        scope.launch {
            try {
                val intent=withContext(Dispatchers.IO) { context.chartIntent(data,title,hourly,units,dark,palette) }
                context.startActivity(Intent.createChooser(intent,"Поделиться прогнозом"))
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { Toast.makeText(context,"Не удалось отправить прогноз",Toast.LENGTH_SHORT).show() }
            finally { busy=false }
        }
    },Modifier.fillMaxWidth(),enabled=!busy) {
        Icon(Icons.Default.Share,null,Modifier.size(18.dp))
        Text(if(hourly) "   Поделиться · 24 часа" else "   Поделиться · 7 дней")
    }
}
