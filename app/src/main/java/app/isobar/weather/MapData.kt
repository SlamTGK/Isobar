package app.isobar.weather

import kotlin.math.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

enum class MapLayer(val title:String,val field:String) {
    TEMP("Температура","temperature_2m"), RAIN("Осадки","precipitation"),
    WIND("Ветер","wind_speed_10m"), CLOUD("Облачность","cloud_cover"),
    SNOW("Снег","snow_depth"), PRESSURE("Изобары","pressure_msl"),
    STORM("Грозы","weather_code"), RADAR("Радар осадков","")
}

// Normalised Web Mercator. Keep x continuous when dragging across the date line.
data class GeoPoint(val x:Double,val y:Double) {
    val lat get()=Math.toDegrees(atan(sinh(PI*(1-2*y))))
    val lon get()=(x-floor(x))*360-180
    companion object {
        fun at(lat:Double,lon:Double)=GeoPoint((lon+180)/360,
            (1-asinh(tan(Math.toRadians(lat.coerceIn(-85.051128,85.051128))))/PI)/2)
    }
}
data class Bounds(val center:GeoPoint,val width:Double,val height:Double) {
    fun point(col:Double,row:Double)=GeoPoint(center.x+width*(col/4-.5),
        (center.y+height*(row/4-.5)).coerceIn(0.0,1.0))
    fun grid()=List(25) { point((it%5).toDouble(),(it/5).toDouble()) }
}

data class MapField(val bounds:Bounds,val times:List<Instant>,val hourly:List<JSONObject>) {
    fun values(layer:MapLayer,hour:Int):List<Double?> = hourly.map { obj ->
        val v=obj.sample(layer.field,hour)
        if(layer==MapLayer.STORM) v?.let { if(it.toInt() in listOf(95,96,99)) 1.0 else 0.0 }
        else v
    }
}

fun loadField(bounds:Bounds,layers:Set<MapLayer>):MapField {
    val points=bounds.grid()
    fun coords(get:(GeoPoint)->Double)=points.joinToString(",") { ((get(it)*10000).roundToInt()/10000.0).toString() }
    val fields=layers.filter { it!=MapLayer.RADAR }.map { it.field }+
        if(MapLayer.WIND in layers) listOf("wind_direction_10m") else emptyList()
    val raw=OpenMeteo.get("https://api.open-meteo.com/v1/forecast?latitude=${coords { it.lat }}"+
        "&longitude=${coords { it.lon }}&hourly=${fields.joinToString(",")}&wind_speed_unit=ms&timeformat=unixtime&forecast_hours=25")
    val results=JSONArray(raw)
    require(results.length()==25)
    val hours=points.indices.map { results.getJSONObject(it).getJSONObject("hourly") }
    val time=hours.first().getJSONArray("time")
    require(time.length()>=2)
    return MapField(bounds,List(time.length()) { Instant.ofEpochSecond(time.getLong(it)) },hours)
}

data class RadarFrame(val time:Instant,val base:String)
fun radarFrames():List<RadarFrame> {
    val root=JSONObject(OpenMeteo.get("https://api.rainviewer.com/public/weather-maps.json"))
    val frames=root.getJSONObject("radar").getJSONArray("past")
    val host=root.getString("host")
    require(host=="https://tilecache.rainviewer.com")
    return List(frames.length()) {
        val frame=frames.getJSONObject(it)
        val path=frame.getString("path")
        require(path.matches(Regex("/v2/radar/[a-zA-Z0-9_-]+")))
        RadarFrame(Instant.ofEpochSecond(frame.getLong("time")),"$host$path")
    }.takeLast(13).also { require(it.isNotEmpty()) }
}

// Bisect each grid square into triangles so a contour has at most two crossings.
fun contours(p:List<GeoPoint>,v:List<Double?>,draw:(GeoPoint,GeoPoint)->Unit) {
    fun triangle(a:Int,b:Int,c:Int) {
        val ids=listOf(a,b,c)
        val values=ids.map { v[it] ?: return }
        val start=ceil(values.min()/4).toInt()*4
        for(level in start..values.max().toInt() step 4) {
            val hits=ids.indices.mapNotNull { i ->
                val j=(i+1)%3
                if((values[i]<level)==(values[j]<level)) return@mapNotNull null
                val t=(level-values[i])/(values[j]-values[i])
                val u=p[ids[i]]; val w=p[ids[j]]
                GeoPoint(u.x+(w.x-u.x)*t,u.y+(w.y-u.y)*t)
            }
            if(hits.size==2) draw(hits[0],hits[1])
        }
    }
    for(row in 0..3) for(col in 0..3) {
        val i=row*5+col
        triangle(i,i+1,i+6)
        triangle(i,i+5,i+6)
    }
}
