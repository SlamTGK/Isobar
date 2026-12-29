package app.isobar.weather

import android.content.*
import android.database.sqlite.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import org.json.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.*

internal class Journal private constructor(context:Context):SQLiteOpenHelper(context,"accuracy.db",null,1) {
    companion object {
        private var instance:Journal?=null
        @Synchronized fun get(c:Context)=instance ?: Journal(c.applicationContext).also { instance=it }
    }
    private val old=context.getSharedPreferences("scores",0)
    val options=context.getSharedPreferences("accuracy",0)
    val network=Mutex()
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE history(city TEXT,id TEXT,t INTEGER,lead INTEGER,issued INTEGER,v TEXT,PRIMARY KEY(city,id,lead,t))")
        db.execSQL("CREATE INDEX expires ON history(t)")
    }
    override fun onUpgrade(db:SQLiteDatabase,from:Int,to:Int)=Unit

    private fun migrate(city:City) {
        val key=city.key
        if(!old.contains("f$key") && !old.contains("o$key")) return
        val f=old.getStringSet("f$key",null).orEmpty().mapNotNull {
            val a=it.split('|')
            runCatching { Point(a[0],a[2].toLong(),a[3].toInt(),a[1].toLong(),a[4].toDouble()) }.getOrNull()
        }
        val o=old.getStringSet("o$key",null).orEmpty().mapNotNull {
            val a=it.split('|')
            runCatching { Point("@"+a[0],a[1].toLong(),temp=a[2].toDouble(),km=a[3].toDouble()) }.getOrNull()
        }
        write(city,f+o)
        old.edit().remove("f$key").remove("o$key").remove(key).apply()
    }
    fun write(city:City,rows:List<Point>,replace:Boolean=false) {
        val db=writableDatabase
        db.beginTransaction()
        try {
            db.delete("history","t<? AND id!='#'",arrayOf((epoch()-MONTH).toString()))
            val conflict=if(replace) "REPLACE" else "IGNORE"
            db.compileStatement("INSERT OR $conflict INTO history VALUES(?,?,?,?,?,?)").use { st ->
                for(p in rows) {
                    st.bindString(1,city.key);st.bindString(2,p.id);st.bindLong(3,p.t)
                    st.bindLong(4,p.lead.toLong());st.bindLong(5,p.issued);st.bindString(6,p.encode())
                    st.executeInsert()
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun remove(city:City,t:Long)=writableDatabase.delete("history","city=? AND id='#' AND t=?",arrayOf(city.key,t.toString()))
    fun read(city:City):List<Point> {
        migrate(city)
        return readableDatabase.rawQuery("SELECT id,t,lead,issued,v FROM history WHERE city=? AND (t>=? OR id='#') ORDER BY t",
            arrayOf(city.key,(epoch()-MONTH).toString())).use { c ->
            buildList { while(c.moveToNext()) add(Point.decode(c.getString(0),c.getLong(1),c.getInt(2),c.getLong(3),c.getString(4))) }
        }
    }
    suspend fun collect(city:City,reports:Map<ForecastModel,Report>) {
        write(city,snapshots(reports))
        network.withLock {
            val k="last:${city.key}"
            val now=epoch()
            if(now-options.getLong(k,0) in 0..1799) return
            val dx=(.25/cos(Math.toRadians(city.lat))).coerceIn(.25,180.0)
            val box=listOf(max(-90.0,city.lat-.25),max(-180.0,city.lon-dx),min(90.0,city.lat+.25),
                min(180.0,city.lon+dx)).joinToString(",") { String.format(java.util.Locale.US,"%.3f",it) }
            write(city,metar(city,"bbox=$box&hours=48"),true)
            options.edit().putLong(k,now).apply()
        }
    }
    suspend fun archive(city:City,station:String,models:List<ForecastModel>)=network.withLock {
        val id=station.removePrefix("@")
        require(id.matches(Regex("[A-Z0-9]{3,5}")))
        val base=Instant.now().atZone(ZoneOffset.UTC).withMinute(0).withSecond(0)
        var missing=0
        val fmt=DateTimeFormatter.ofPattern("yyyyMMdd_HHmm",java.util.Locale.US)
        for(i in 0..4) {
            currentCoroutineContext().ensureActive()
            val args="ids=$id&hours=144&date=${base.minusDays(i*6L).format(fmt)}"
            val rows=try { metar(city,args) } catch(_:java.io.IOException) {
                delay(1800)
                try { metar(city,args) } catch(_:java.io.IOException) { emptyList() }
            }
            if(rows.isEmpty()) missing++ else write(city,rows,true)
            delay(1200)
        }
        val modes=models.filter { it!=ForecastModel.AUTO }
        val prefix="temperature_2m_previous_day"
        val url="https://previous-runs-api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}"+
            "&hourly=${prefix}1,${prefix}2&models=${modes.joinToString(","){it.api}}&timeformat=unixtime"+
            "&start_date=${base.minusDays(30).toLocalDate()}&end_date=${base.toLocalDate()}"
        val hourly=JSONObject(OpenMeteo.get(url)).getJSONObject("hourly")
        val times=hourly.getJSONArray("time")
        val points=buildList {
            for(m in modes) for(day in 1..2) {
                val a=hourly.optJSONArray("$prefix${day}_${m.api}") ?: continue
                for(i in 0 until times.length()) {
                    val t=times.getLong(i)
                    val v=a.optDouble(i)
                    if(v.isFinite() && t in epoch()-MONTH..epoch()) add(Point(m.name,t,-day*24,t-day*86400L,v))
                }
            }
        }
        require(points.isNotEmpty())
        write(city,points,true)
        missing
    }
}

private fun metar(city:City,args:String):List<Point> {
    val a=JSONArray(OpenMeteo.get("https://aviationweather.gov/api/data/metar?format=json&$args").ifBlank { "[]" })
    return (0 until a.length()).mapNotNull {
        val r=a.getJSONObject(it)
        val km=distanceKm(city,r.optDouble("lat"),r.optDouble("lon"))
        val temp=r.optDouble("temp")
        if(km !in 0.0..25.0 || !temp.isFinite()) return@mapNotNull null
        val sky=when(r.optString("cover")) { "CLR","SKC" -> 0;"FEW" -> 1;"SCT","BKN" -> 2;"OVC" -> 3;else -> null }
        val wind=r.optDouble("wspd").takeIf { it.isFinite() }?.times(.514444)
        Point("@"+r.getString("icaoId"),r.getLong("obsTime"),temp=temp,km=km,sky=sky,wind=wind)
    }
}

internal fun stations(rows:List<Point>,now:Long)=rows.filter { it.id.startsWith("@") && it.t<=now }
    .groupBy { it.id }.values.map { group -> group.maxBy { it.t } }
    .sortedWith(compareBy<Point> { now-it.t>3*3600 }.thenBy { it.km })
