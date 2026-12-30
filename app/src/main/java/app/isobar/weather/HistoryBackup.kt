package app.isobar.weather

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.io.*
import java.util.zip.*

private const val HEADER="Isobar history 1"
private val tables=listOf("history","trials")
private val columns=listOf(6,10)

internal fun validateHistoryRow(table:Int,r:List<String>,now:Long) {
    require(r.size==columns[table])
    val coord=r[0].split(',')
    require(coord.size==2 && coord[0].toDouble() in -90.0..90.0 && coord[1].toDouble() in -180.0..180.0)
    val id=r[1]
    val models=ForecastModel.entries.map { it.name }
    val station=id=="#" || id.matches(Regex("@[A-Z0-9]{3,5}"))
    val lead=r[3].toInt()
    val t=r[if(table==0) 2 else 4].toLong()
    val issued=r[if(table==0) 4 else 5].toLong()
    require(t in 1..now+17*86400 && issued in 1..now+300)
    if(table==0) {
        require(if(station) lead==0 else id in models && (lead in horizons || lead in listOf(-24,-48)))
        require(r[5].length<=512)
        val p=Point.decode(id,t,lead,issued,r[5])
        if(id=="#") require(p.validNote(now))
        require((p.sky ?: 0) in 0..3 && (p.rain ?: 0) in 0..7 && (p.instantRain ?: 0) in 0..7)
        require((p.temp ?: 0.0) in -150.0..100.0 && (p.wind ?: 0.0) in 0.0..300.0)
    } else {
        require((station || id.matches(Regex("\\+@[A-Z0-9]{3,5}"))) && r[2] in models)
        require(lead in verificationLeads && r[6]=="1" && r[7].toInt() in -1..3)
        require(r[8].length<=4096)
        val values=r[8].split('|')
        require(values.size==strategies.size)
        for(v in values) {
            val e=EstimateValue.decode(v)
            require(v==e.encode() || "$v,"==e.encode())
            require((e.temp ?: 0.0) in -150.0..100.0 && (e.wind ?: 0.0) in 0.0..300.0 &&
                (e.sky ?: 0) in 0..3 && (e.wet ?: 0) in 0..1 && (e.peak ?: 0) in 0..13 &&
                (e.spread ?: 0.0) in 0.0..250.0)
        }
    }
}

internal fun readHistory(input:InputStream,accept:(Int,List<String>)->Unit) {
    val now=epoch()
    DataInputStream(GZIPInputStream(input.buffered())).use { data ->
        require(data.readUTF()==HEADER)
        var count=0
        var length=0L
        while(true) {
            val table=data.readUnsignedByte()
            if(table==255) break
            require(table in tables.indices && ++count<=5_000_000)
            val row=List(columns[table]) { data.readUTF() }
            length+=row.sumOf { it.length.toLong() }
            require(length<=1_000_000_000)
            validateHistoryRow(table,row,now)
            accept(table,row)
        }
        require(data.readInt()==count && data.read()==-1)
    }
}

private fun Journal.exportHistory(output:OutputStream):Int {
    var count=0
    val db=readableDatabase
    DataOutputStream(GZIPOutputStream(output.buffered())).use { data ->
        data.writeUTF(HEADER)
        db.beginTransaction()
        try {
            tables.forEachIndexed { i,name ->
                db.rawQuery("SELECT * FROM $name",null).use { c ->
                    while(c.moveToNext()) {
                        data.writeByte(i)
                        repeat(columns[i]) { data.writeUTF(c.getString(it)) }
                        count++
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        data.writeByte(255)
        data.writeInt(count)
    }
    return count
}

private fun Journal.restoreHistory(input:InputStream):Int {
    val db=writableDatabase
    var added=0
    db.beginTransaction()
    try {
        db.compileStatement("INSERT OR IGNORE INTO history VALUES(?,?,?,?,?,?)").use { h ->
            db.compileStatement("INSERT OR IGNORE INTO trials VALUES(?,?,?,?,?,?,?,?,?,?)").use { v ->
                readHistory(input) { table,row ->
                    val st=if(table==0) h else v
                    row.forEachIndexed { i,s -> st.bindString(i+1,s) }
                    if(st.executeInsert()!=-1L) added++
                }
            }
        }
        db.setTransactionSuccessful()
    } finally { db.endTransaction() }
    revision.intValue++
    trialRevision.intValue++
    return added
}

@Composable
internal fun HistoryBackup(db:Journal,reload:()->Unit) {
    val resolver=LocalContext.current.contentResolver
    val scope=rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun run(block:()->String) {
        busy=true
        scope.launch {
            try {
                message=withContext(Dispatchers.IO) { block() }
                reload()
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { message="Не удалось обработать файл. Проверьте формат и свободное место." }
            finally { busy=false }
        }
    }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
        if(uri!=null) run {
            val n=requireNotNull(resolver.openOutputStream(uri,"wt")).use { db.exportHistory(it) }
            "Сохранено записей: $n"
        }
    }
    val load=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) run {
            val n=requireNotNull(resolver.openInputStream(uri)).use { db.restoreHistory(it) }
            "Добавлено записей: $n"
        }
    }
    Text("Копия истории точности",style=MaterialTheme.typography.titleMedium)
    Text("Все города: координаты, дневники, прогнозы, наблюдения и решения. Файл без шифрования. Храните его в безопасном месте. Восстановление добавляет пропущенные записи, сохраняя имеющиеся. Настройки сохраняются отдельно.")
    Row {
        TextButton({save.launch("Isobar-history.gz")},enabled=!busy) { Text("Сохранить") }
        TextButton({load.launch(arrayOf("*/*"))},enabled=!busy) { Text("Восстановить") }
    }
    if(busy) LinearProgressIndicator() else if(message.isNotBlank()) Text(message)
}
