package app.isobar.weather

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.*
import java.time.ZoneId

private val skies=listOf("Ясно","Малооблачно","Переменная","Пасмурно")
private val rains=listOf("Нет осадков","Морось","Дождь","Снег","Снег с дождём","Ледяной дождь","Град","Есть осадки")
private val levels=listOf("Слабые","Средние","Сильные")
private val phenomena=listOf("Туман","Гроза","Ветер ≥15 м/с","Метель")
private fun Point.label()=listOfNotNull(temp?.let { "$it °C" },sky?.let { skies[it] },rain?.let { rains[it] },
    strength?.let { levels[it-1] },wind?.let { "$it м/с" },flags?.let { f ->
        phenomena.filterIndexed { i,_ -> f and (1 shl i)!=0 }.joinToString().ifEmpty { "Без явлений" }
    },gust?.let { "Порывы $it м/с" },if(fullHour) "Осадки за завершённый час" else null,
    mm?.let { "$it мм" },if(suggested!=0) "По подсказке" else null).joinToString(" · ")

internal fun Point.validNote(now:Long)=id=="#" && t in 1..now && lead==0 &&
    (temp==null || temp in -100.0..70.0) && (sky==null || sky in skies.indices) &&
    (rain==null || rain in rains.indices) && (strength==null || (strength in 1..3 && (rain ?: 0)>0)) &&
    (wind==null || wind in 0.0..150.0) && (flags==null || flags in 0..15) &&
    (gust==null || gust in 0.0..150.0) && suggested in 0..3 &&
    (!fullHour || rain!=null && suggested and 2==0) &&
    (rainEnd==null || fullHour && rainEnd in t-3599..t && rainEnd>0) &&
    (mm==null || fullHour && mm in 0.0..2000.0 && (mm>0)==(rain!=0)) &&
    chance==null && km==null && listOfNotNull(temp,sky,rain,wind,flags,gust).isNotEmpty()

@Composable
internal fun Diary(model:ScreenModel,db:Journal,city:City,rows:List<Point>,zone:ZoneId,models:List<ForecastModel>,seed:Weather?,reload:()->Unit) {
    val resolver=LocalContext.current.contentResolver
    val scope=rememberCoroutineScope()
    var edit by remember { mutableStateOf<Point?>(null) }
    var remove by remember { mutableStateOf<Point?>(null) }
    var message by remember { mutableStateOf("") }
    var limit by remember { mutableIntStateOf(10) }
    val notes by produceState<List<Point>>(emptyList(),city,limit,db.revision.intValue) {
        value=withContext(Dispatchers.IO) { db.read(city,notes=limit+1) }
    }
    var preview by remember { mutableStateOf<List<Point>?>(null) }
    fun runIO(action:()->String) {
        scope.launch {
            message=try { withContext(Dispatchers.IO) { action() } }
            catch(e:CancellationException) { throw e } catch(_:Exception) { "Не удалось выполнить операцию" }
            reload()
        }
    }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(uri!=null) runIO {
            val list=JSONArray()
            val saved=db.read(city,notes=-1)
            saved.forEach { list.put("${it.t}|${it.encode()}") }
            val version=if(saved.any { it.rainEnd!=null }) 3 else 2
            val bytes=JSONObject().put("isobarDiary",version).put("city",city.key).put("notes",list).toString().toByteArray()
            require(bytes.size<=4194304)
            requireNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(bytes) }
            "Дневник сохранён"
        }
    }
    val load=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) scope.launch {
            preview=withContext(Dispatchers.IO) {
                runCatching {
                    val bytes=ByteArray(4194305)
                    var n=0
                    requireNotNull(resolver.openInputStream(uri)).use { input ->
                        while(n<bytes.size) {
                            val count=input.read(bytes,n,bytes.size-n)
                            if(count<=0) break
                            n+=count
                        }
                    }
                    require(n<bytes.size)
                    val json=JSONObject(String(bytes,0,n,Charsets.UTF_8))
                    require(json.getInt("isobarDiary") in 1..3 && json.getString("city")==city.key)
                    val list=json.getJSONArray("notes")
                    List(list.length()) { i ->
                        val s=list.getString(i)
                        val t=s.substringBefore('|').toLong()
                        val v=s.substringAfter('|')
                        Point.decode("#",t,0,epoch(),v).also { require(it.validNote(epoch())) }
                    }
                }.getOrNull()
            }
            message=if(preview==null) "Неверный файл или другой город" else ""
        }
    }
    var initial by remember { mutableStateOf(seed?.point(model.selectedModel,0,epoch())) }
    Text(edit?.let { "Правка · ${it.t.local(zone)}" } ?: if(initial!=null) "Проверьте небо и осадки. Температуру укажите только по термометру." else "Что сейчас за окном? Отметьте только известное.")
    key(edit) {
        var note by remember { mutableStateOf(edit ?: Point("#",epoch(),sky=initial?.sky,rain=initial?.rain,
            suggested=(if(initial?.sky!=null) 1 else 0)+(if(initial?.rain!=null) 2 else 0))) }
        var temp by remember { mutableStateOf(note.temp?.toString().orEmpty()) }
        var wind by remember { mutableStateOf(note.wind?.toString().orEmpty()) }
        var gust by remember { mutableStateOf(note.gust?.toString().orEmpty()) }
        var amount by remember { mutableStateOf(note.mm?.toString().orEmpty()) }
        if(note.suggested!=0) Text("Подсказанные небо и осадки останутся в дневнике. Для независимой проверки укажите их вручную.",fontSize=13.sp)
        Text("Облачность")
        WeatherChoices(model.data?.now,skies,listOf(0,1,2,3),note.sky) { note=note.copy(sky=it,suggested=note.suggested and 2) }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("Осадки")
            Explain("Как отметить осадки","Если сейчас сухо, выберите «Нет осадков». Если вы наблюдали весь прошлый час, включите пункт под значками. Например, в 14:20 это интервал 13:00–14:00. Количество в мм нужно только для проверки суммы и вероятности. Оставьте его пустым, если осадкомера нет.")
        }
        WeatherChoices(model.data?.now,rains,listOf(null,51,63,73,85,67,99,80),note.rain) {
            note=note.copy(rain=it,strength=null,suggested=note.suggested and 1,fullHour=it!=null && note.fullHour,
                rainEnd=if(it==null) null else note.rainEnd)
            amount=""
        }
        if(note.rain!=null && note.suggested and 2==0) {
            Toggle("Осадки за весь прошедший час",note.fullHour) {
                val end=if(it) model.data?.hourAtOrBefore(note.t) else null
                note=note.copy(fullHour=it,rainEnd=end?.takeIf { time -> time%3600!=0L })
                amount=""
            }
            if(note.fullHour) {
                val end=note.completedHour
                Text("${(end-3600).local(zone)} — ${end.local(zone)} · только осадки. Количество укажите по осадкомеру.",fontSize=13.sp)
                OutlinedTextField(amount,{amount=it},label={Text("Измерено, мм · необязательно")},singleLine=true)
            } else Text("Отметка «Сейчас» не подтверждает сухую погоду за весь час.",fontSize=13.sp)
        }
        if((note.rain ?: 0)>0) Strip(levels,(note.strength ?: 0)-1) {
            note=note.copy(strength=(it+1).takeUnless { i -> i==note.strength })
        }
        var more by remember { mutableStateOf(note.flags!=null || note.wind!=null || note.gust!=null) }
        TextButton({more=!more}) {Text("Ветер и другие явления "+if(more) "▴" else "▾")}
        if(more) {
        Text("Явления · выберите все наблюдаемые")
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TextButton({note=note.copy(flags=if(note.flags==0) null else 0)}) { Text(if(note.flags==0) "✓ Нет" else "Нет") }
            TextButton({note=note.copy(flags=null)}) { Text("Пропустить") }
        }
        phenomena.chunked(2).forEachIndexed { group,items ->
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                items.forEachIndexed { i,s ->
                    val mask=1 shl (group*2+i)
                    FilterChip((note.flags ?: 0) and mask!=0,{note=note.copy(flags=(note.flags ?: 0) xor mask)},{Text(s)})
                }
            }
        }
        OutlinedTextField(wind,{wind=it},label={Text("Ветер м/с")},singleLine=true)
        OutlinedTextField(gust,{gust=it},label={Text("Порывы м/с")},singleLine=true)
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            fun shift(by:Double) {
                temp=((temp.replace(',','.').toDoubleOrNull() ?: 0.0)+by).coerceIn(-100.0,70.0).fmt()
            }
            TextButton({shift(-.5)}) {Text("−",fontSize=22.sp)}
            OutlinedTextField(temp,{temp=it},Modifier.weight(1f),label={Text("Термометр °C")},singleLine=true)
            TextButton({shift(.5)}) {Text("+",fontSize=22.sp)}
        }
        val input=note.copy(temp=temp.replace(',','.').toDoubleOrNull(),wind=wind.replace(',','.').toDoubleOrNull(),
            mm=amount.replace(',','.').toDoubleOrNull(),gust=gust.replace(',','.').toDoubleOrNull())
        if(amount.isNotBlank() && (input.mm==null || input.mm !in 0.0..2000.0 || (input.mm>0)!=(input.rain!=0))) {
            Text(if(input.rain==0) "Для сухого часа укажите 0 мм или оставьте поле пустым."
                else "Укажите количество больше 0 мм или оставьте поле пустым.",color=MaterialTheme.colorScheme.error)
        }
        Row {
            Button({
                val t=edit?.t ?: if(input.fullHour) note.t else epoch()
                val p=input.copy(t=t,issued=epoch())
                val reports=model.reports
                runIO {
                    db.write(city,listOf(p),true)
                    val checks=listOf(Field.SKY,Field.RAIN,Field.TYPE,Field.TEMP,Field.WIND).filter { p.value(it)!=null &&
                        !(it.precip && (p.fullHour || p.suggested and 2!=0) || it==Field.SKY && p.suggested and 1!=0) &&
                        (it!=Field.TYPE || p.rain in 1..6) }
                    val matches=models.mapNotNull { m ->
                        val r=reports[m]?.takeIf { it.stamp/1000 in t-1800..t } ?: return@mapNotNull null
                        val w=r.forecast.now.point(m,0,r.stamp/1000)
                        if(kotlin.math.abs(w.t-t)>1800) return@mapNotNull null
                        if(checks.isEmpty() || checks.any { w.value(it)==null }) return@mapNotNull null
                        m.label to checks.all { f ->
                            kotlin.math.abs(w.value(f)!!-p.value(f)!!)<=if(f==Field.TEMP || f==Field.WIND) 2.0 else 0.0
                        }
                    }
                    "✓ Сохранено: ${p.label()}"+matches.groupBy({it.second},{it.first}).entries.joinToString("") {
                        "\n${if(it.key) "Совпало" else "Есть расхождения"}: ${it.value.joinToString()}"
                    }
                }
                note=Point("#",epoch());temp="";wind="";gust="";amount="";edit=null;initial=null
            },enabled=input.validNote(epoch()) && (temp.isBlank() || input.temp!=null) && (wind.isBlank() || input.wind!=null) &&
                (gust.isBlank() || input.gust!=null) && (amount.isBlank() || input.mm!=null)) { Text("Сохранить") }
            if(edit!=null) TextButton({edit=null}) {Text("Отмена")}
        }
    }
    if(message.isNotEmpty()) Text(message,color=MaterialTheme.colorScheme.primary)
    Text("Мои наблюдения · ${rows.count { it.id=="#" }} за выбранный период")
    Text("Файл JSON содержит координаты и отметки этого города.",fontSize=13.sp)
    Row {
        TextButton({save.launch("Isobar-diary.json")},enabled=notes.isNotEmpty()) {Text("Экспорт")}
        TextButton({load.launch(arrayOf("application/json","text/plain","application/octet-stream"))}) {Text("Импорт")}
    }
    preview?.let { list ->
        AlertDialog({preview=null},title={Text("Добавить отметки: ${list.size}?")},text={Text("Существующие отметки с тем же временем сохранятся.")},
            confirmButton={TextButton({runIO { db.write(city,list);"Импорт завершён" };preview=null}) {Text("Добавить")}})
    }
    remove?.let { p ->
        AlertDialog({remove=null},title={Text("Удалить отметку ${p.t.local(zone)}?")},confirmButton={
            TextButton({runIO { db.remove(city,p.t);"Удалено" };remove=null;if(edit==p) edit=null}) {Text("Удалить")}
        })
    }
    notes.take(limit).forEach { p ->
        HorizontalDivider()
        Text("${p.t.local(zone)} · ${p.label()}")
        Row {
            TextButton({edit=p}) {Text("Изменить ↑")}
            TextButton({remove=p}) {Text("Удалить")}
        }
    }
    if(limit<notes.size) TextButton({limit+=20}) { Text("Ещё") }
}

@Composable
private fun WeatherChoices(w:Weather?,labels:List<String>,codes:List<Int?>,selected:Int?,choose:(Int?)->Unit) {
    val colors=MaterialTheme.colorScheme
    labels.indices.chunked(4).forEach { group ->
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            group.forEach { i ->
                val icon=w?.copy(code=codes[i])
                Surface(Modifier.weight(1f).clickable { choose(if(i==selected) null else i) },
                    shape=MaterialTheme.shapes.small,color=if(i==selected) colors.primary.copy(alpha=.23f) else colors.onSurface.copy(alpha=.05f)) {
                    Column(Modifier.padding(vertical=7.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        if(icon?.code!=null) Canvas(Modifier.size(29.dp)) { symbol(icon,center,size.width,daily=true) }
                        else Text("—",Modifier.height(29.dp))
                        Text((if(i==selected) "✓ " else "")+labels[i],fontSize=12.sp,lineHeight=15.sp,textAlign=TextAlign.Center)
                    }
                }
            }
        }
    }
}
