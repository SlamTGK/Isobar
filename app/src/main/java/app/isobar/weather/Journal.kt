package app.isobar.weather

import android.content.*
import android.database.sqlite.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import org.json.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.*

internal class Journal private constructor(context:Context):SQLiteOpenHelper(context,"accuracy.db",null,2) {
    companion object {
        private var instance:Journal?=null
        @Synchronized fun get(c:Context)=instance ?: Journal(c.applicationContext).also { instance=it }
    }
    private val old=context.getSharedPreferences("scores",0)
    val options=context.getSharedPreferences("accuracy",0)
    val network=Mutex()
    val revision=androidx.compose.runtime.mutableIntStateOf(0)
    val trialRevision=androidx.compose.runtime.mutableIntStateOf(0)
    private val processing=Mutex()
    // Shared only inside this process. Keep one city so background jobs and a
    // comparison opened immediately afterwards do not download the same runs.
    private var cacheCity=""
    private val recent=mutableMapOf<ForecastModel,Report>()
    @Synchronized fun rememberReports(city:City,reports:Map<ForecastModel,Report>) {
        if(cacheCity!=city.key) { recent.clear();cacheCity=city.key }
        for((m,r) in reports) if(r.fresh() && r.stamp>(recent[m]?.stamp ?: 0)) recent[m]=r
    }
    @Synchronized fun cached(city:City,m:ForecastModel)=recent[m]?.takeIf { city.key==cacheCity && it.fresh() }
    fun days(city:City)=options.getInt("window:${city.key}",30).takeIf { it in historyPeriods.drop(2) } ?: 30
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE history(city TEXT,id TEXT,t INTEGER,lead INTEGER,issued INTEGER,v TEXT,PRIMARY KEY(city,id,lead,t))")
        db.execSQL("CREATE INDEX expires ON history(t)")
        upgrade(db)
    }
    private fun upgrade(db:SQLiteDatabase) {
        db.execSQL("CREATE INDEX city_time ON history(city,t)")
        db.execSQL("""CREATE TABLE trials(city TEXT,station TEXT,base TEXT,lead INTEGER,t INTEGER,
            issued INTEGER,version INTEGER,shown INTEGER,v TEXT,trace TEXT,
            PRIMARY KEY(city,station,base,lead,t,version))""")
        db.execSQL("CREATE INDEX trials_time ON trials(t)")
    }
    override fun onUpgrade(db:SQLiteDatabase,from:Int,to:Int) { if(from<2) upgrade(db) }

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
        if(rows.isEmpty()) return
        var changed=false
        db.beginTransaction()
        try {
            val expiry=arrayOf((epoch()-YEAR).toString())
            db.delete("history","t<? AND id!='#'",expiry)
            db.delete("trials","t<?",expiry)
            val conflict=if(replace) "REPLACE" else "IGNORE"
            db.compileStatement("INSERT OR $conflict INTO history VALUES(?,?,?,?,?,?)").use { st ->
                for(p in rows) {
                    st.bindString(1,city.key);st.bindString(2,p.id);st.bindLong(3,p.t)
                    st.bindLong(4,p.lead.toLong());st.bindLong(5,p.issued);st.bindString(6,p.encode())
                    if(st.executeInsert()!=-1L) changed=true
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        if(changed) revision.intValue++
    }
    fun remove(city:City,t:Long) {
        writableDatabase.delete("history","city=? AND id='#' AND t=?",arrayOf(city.key,t.toString()))
        revision.intValue++
    }
    fun read(city:City,days:Int=30,lead:Int?=null,notes:Int?=null,onlyLead:Boolean=false):List<Point> {
        migrate(city)
        val now=epoch()
        val clause=when {
            notes!=null -> "id='#' ORDER BY t DESC LIMIT ${notes.coerceAtLeast(-1)}"
            else -> "t BETWEEN ${now-days*86400L} AND $now "+
                (if(lead==null) "" else if(onlyLead) "AND lead=$lead " else "AND lead IN (0,$lead) ")+"ORDER BY t"
        }
        return readableDatabase.rawQuery("SELECT id,t,lead,issued,v FROM history WHERE city=? AND $clause",
            arrayOf(city.key)).use { c ->
            buildList { while(c.moveToNext()) add(Point.decode(c.getString(0),c.getLong(1),c.getInt(2),c.getLong(3),c.getString(4))) }
        }
    }
    fun revisions(city:City,base:ForecastModel,from:Long):Map<Long,Double> {
        val args=arrayOf(city.key,base.name,from.toString(),(from+17*86400).toString(),epoch().toString())
        return readableDatabase.rawQuery("SELECT t,lead,issued,v FROM history WHERE city=? AND id=? AND t BETWEEN ? AND ? AND lead>=0 AND issued<=?",args).use { c ->
            buildList {
                while(c.moveToNext()) add(Point.decode(base.name,c.getLong(0),c.getInt(1),c.getLong(2),c.getString(3)))
            }.revisionRanges()
        }
    }

    fun trialRows(city:City,station:String,base:ForecastModel,lead:Int,days:Int):List<Trial> {
        val args=arrayOf(city.key,station,base.name,lead.toString(),(epoch()-days*86400L).toString())
        return readableDatabase.rawQuery("""SELECT t,issued,shown,v FROM trials WHERE city=? AND station=? AND base=?
            AND lead=? AND version=1 AND t>=? ORDER BY t""",args).use { c ->
            buildList { while(c.moveToNext()) add(Trial(c.getLong(0),lead,c.getLong(1),station,base.name,c.getInt(2),
                c.getString(3).split('|').map(EstimateValue::decode),"")) }
        }
    }
    private fun freeze(city:City,trials:List<Trial>) {
        if(trials.isEmpty()) return
        val db=writableDatabase
        var changed=false
        db.beginTransaction()
        try {
            db.compileStatement("INSERT OR IGNORE INTO trials VALUES(?,?,?,?,?,?,1,?,?,?)").use { st ->
                for(row in trials) {
                    st.bindString(1,city.key);st.bindString(2,row.station);st.bindString(3,row.primary)
                    st.bindLong(4,row.lead.toLong());st.bindLong(5,row.t);st.bindLong(6,row.issued)
                    st.bindLong(7,row.shown.toLong());st.bindString(8,row.encode());st.bindString(9,row.trace)
                    if(st.executeInsert()!=-1L) changed=true
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        if(changed) trialRevision.intValue++
    }
    suspend fun calculate(city:City,reports:Map<ForecastModel,Report>,primary:ForecastModel,
                          mode:Int,visible:Boolean,extended:PersonalResult?=null):PersonalResult?=processing.withLock {
        val base=reports[primary] ?: return@withLock null
        val log=options.getBoolean("verify",true)
        if(!log && (mode==0 || !visible)) return@withLock null
        val now=epoch()
        val fresh=reports.filterValues { it.fresh() }
        val original=extended ?: extendForecast(base.forecast,fresh[ForecastModel.AUTO]?.forecast)
        val days=days(city)
        val rows=read(city,days,0)
        val station=activeSource(rows,options.getString("station:${city.key}","").orEmpty(),now)
        val engine=ForecastEngine(original,primary,fresh,rows,station,now,
            (station=="#" || station?.startsWith("+")==true) && options.getBoolean("adjust:${city.key}",false),days) { lead ->
                read(city,days,lead,onlyLead=true)
            }
        val result=if(visible && mode>0) engine.result(mode) else original
        currentCoroutineContext().ensureActive()
        if(log) freeze(city,engine.trials(primary,if(visible) mode else -1))
        result
    }
    suspend fun collect(city:City,reports:Map<ForecastModel,Report>) {
        rememberReports(city,reports)
        write(city,snapshots(reports))
        network.withLock {
            val k="last:${city.key}"
            val now=epoch()
            if(now-options.getLong(k,0) in 0..1799) return
            val dx=(.25/cos(Math.toRadians(city.lat))).coerceIn(.25,180.0)
            val box=listOf(max(-90.0,city.lat-.25),max(-180.0,city.lon-dx),min(90.0,city.lat+.25),
                min(180.0,city.lon+dx)).joinToString(",") { String.format(java.util.Locale.US,"%.3f",it) }
            val rows=metar(city,"bbox=$box&hours=48")
            write(city,rows,true)
            if(rows.isNotEmpty()) options.edit().putLong("success:${city.key}",now).apply()
            options.edit().putLong(k,now).apply()
        }
    }
    suspend fun archive(city:City,station:String,models:List<ForecastModel>)=network.withLock {
        val id=station.removePrefix("@")
        require(id.matches(Regex("[A-Z0-9]{3,5}")))
        val base=Instant.now().atZone(ZoneOffset.UTC).withMinute(0).withSecond(0)
        var missing=0
        val fmt=DateTimeFormatter.ofPattern("yyyyMMdd_HHmm",java.util.Locale.US)
        val metarRows=mutableListOf<Point>()
        for(i in 0..4) {
            currentCoroutineContext().ensureActive()
            val args="ids=$id&hours=144&date=${base.minusDays(i*6L).format(fmt)}"
            val rows=try { metar(city,args) } catch(_:java.io.IOException) {
                delay(1800)
                try { metar(city,args) } catch(_:java.io.IOException) { emptyList() }
            }
            if(rows.isEmpty()) missing++ else {
                metarRows.addAll(rows)
                if(i==0) options.edit().putLong("success:${city.key}",epoch()).apply()
            }
            delay(1200)
        }
        write(city,metarRows,true)
        val modes=models.filter { it!=ForecastModel.AUTO }
        val fields=listOf("temperature_2m","wind_speed_10m","cloud_cover")
        val hourlyFields=fields.flatMap { listOf("${it}_previous_day1","${it}_previous_day2") }
        val url="https://previous-runs-api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}"+
            "&hourly=${hourlyFields.joinToString(",")}&models=${modes.joinToString(","){it.api}}&timeformat=unixtime&wind_speed_unit=ms"+
            "&start_date=${base.minusDays(30).toLocalDate()}&end_date=${base.toLocalDate()}"
        val hourly=JSONObject(OpenMeteo.get(url)).getJSONObject("hourly")
        val times=hourly.getJSONArray("time")
        val points=buildList {
            for(m in modes) for(day in 1..2) {
                val suffix="_previous_day${day}_${m.api}"
                val a=hourly.optJSONArray("temperature_2m$suffix") ?: continue
                val wind=hourly.optJSONArray("wind_speed_10m$suffix")
                val clouds=hourly.optJSONArray("cloud_cover$suffix")
                for(i in 0 until times.length()) {
                    val t=times.getLong(i)
                    val v=a.optDouble(i)
                    val sky=clouds?.optDouble(i)?.takeIf { it.isFinite() }?.roundToInt()?.let {
                        when { it<13 -> 0;it<38 -> 1;it<88 -> 2;else -> 3 }
                    }
                    if(v.isFinite() && t in epoch()-MONTH..epoch()) add(Point(m.name,t,-day*24,t-day*86400L,v,
                        sky=sky,wind=wind?.optDouble(i)?.takeIf { it.isFinite() }))
                }
            }
        }
        require(points.isNotEmpty())
        write(city,points,true)
        missing
    }
}

internal fun currentPrecip(wx:String,raw:String):Pair<Int?,Int?> {
    val group=wx.split(' ').firstOrNull { it.matches(Regex("[+-]?(SH|TS|FZ)?(DZ|RA|SN|SG|PL|GR|GS|UP)+")) }
        ?: return (if(raw.split(' ').takeWhile { it !in listOf("TEMPO","BECMG","RMK","NOSIG") }.contains("CAVOK")) 0 else null) to null
    val kind=when {
        "GR" in group || "GS" in group -> 6
        "FZ" in group || "PL" in group -> 5
        "SN" in group && "RA" in group -> 4
        "SN" in group || "SG" in group -> 3
        "RA" in group -> 2
        "DZ" in group -> 1
        else -> 7
    }
    return kind to when(group.first()) { '-' -> 1; '+' -> 3; else -> 2 }
}

internal fun Point.siteName()=when(id) {
    "@UAUU" -> "Аэропорт Костанай"
    "@UACC" -> "Аэропорт Астана"
    "@UAAA" -> "Аэропорт Алматы"
    else -> stationName ?: "Метеостанция"
}+" (${id.drop(1)})"

private fun metar(city:City,args:String):List<Point> {
    val a=JSONArray(OpenMeteo.get("https://aviationweather.gov/api/data/metar?format=json&$args").ifBlank { "[]" })
    return (0 until a.length()).mapNotNull {
        val r=a.getJSONObject(it)
        val km=distanceKm(city,r.optDouble("lat"),r.optDouble("lon"))
        val temp=r.optDouble("temp")
        if(km !in 0.0..25.0 || !temp.isFinite()) return@mapNotNull null
        val sky=when(r.optString("cover")) { "CLR","SKC" -> 0;"FEW" -> 1;"SCT","BKN" -> 2;"OVC" -> 3;else -> null }
        val wind=r.optDouble("wspd").takeIf { it.isFinite() }?.times(.514444)
        // AWC: precip is the measured one-hour total (inches). Absence is not zero.
        val mm=r.optDouble("precip").takeIf { it.isFinite() && it>=0 }?.times(25.4)
        val (wet,level)=currentPrecip(r.optString("wxString"),r.optString("rawOb"))
        Point("@"+r.getString("icaoId"),r.getLong("obsTime"),temp=temp,km=km,sky=sky,wind=wind,
            instantRain=wet,instantLevel=level,stationName=r.optString("name").take(100).ifBlank { null },
            issued=runCatching { Instant.parse(r.getString("receiptTime").replace(' ','T')).epochSecond }.getOrElse { epoch() },
            mm=mm,fullHour=mm!=null,rain=mm?.let { if(it>0) 7 else 0 },
            gust=r.optDouble("wgst").takeIf { it.isFinite() }?.times(.514444))
    }
}

internal fun stations(rows:List<Point>,now:Long)=rows.filter { it.id.startsWith("@") && it.t<=now && it.issued<=now && it.km!=null && it.km in 0.0..25.0 }
    .groupBy { it.id }.values.map { group -> group.maxBy { it.t } }
    .sortedWith(compareBy<Point> { now-it.t>3*3600 }.thenBy { it.km })
