package app.isobar.weather

import android.graphics.BitmapFactory
import android.graphics.Paint
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Semaphore
import kotlinx.coroutines.*
import kotlin.math.*

private const val OSM="https://tile.openstreetmap.org"
private val memory=LruCache<String,ImageBitmap>(64)
private val workers=Semaphore(4)

private fun tile(cache:File,url:String):ImageBitmap? {
    memory.get(url)?.let { return it }
    val file=if(url.startsWith("$OSM/")) File(cache,url.removePrefix("$OSM/").replace('/','-')) else null
    if(file!=null && file.lastModified()>System.currentTimeMillis()-7*86400000L)
        BitmapFactory.decodeFile(file.path)?.let { return it.asImageBitmap().also { image -> memory.put(url,image) } }
    val connection=URL(url).openConnection() as HttpURLConnection
    connection.setRequestProperty("User-Agent","Isobar/1.1 (app.isobar.weather; https://github.com/SlamTGK/Isobar)")
    connection.connectTimeout=6000
    connection.readTimeout=8000
    return try {
        val bytes=connection.inputStream.use { it.readBytes() }
        val image=BitmapFactory.decodeByteArray(bytes,0,bytes.size)?.asImageBitmap() ?: return null
        if(file!=null) runCatching { cache.mkdirs(); file.writeBytes(bytes) }
        memory.put(url,image)
        image
    } finally { connection.disconnect() }
}

private data class Tile(val x:Int,val y:Int,val z:Int) {
    val path get()="$z/${Math.floorMod(x,1 shl z)}/$y.png"
}

@Composable
private fun Tiles(area:Bounds,z:Int,base:String?,retry:Int) {
    val cache=File(LocalContext.current.cacheDir,"osm")
    val count=1 shl z
    val left=(area.center.x-area.width/2)*count
    val top=(area.center.y-area.height/2)*count
    val tiles=buildList {
        for(x in floor(left).toInt() until ceil(left+area.width*count).toInt())
            for(y in max(0,floor(top).toInt()) until min(count,ceil(top+area.height*count).toInt()))
                add(Tile(x,y,z))
    }
    val urls=tiles.flatMap { tile ->
        val path=tile.path.removeSuffix(".png")
        buildList {
            add(tile to "$OSM/${tile.path}")
            if(base!=null) {
                add(tile to "https://tilecache.rainviewer.com/v2/coverage/0/256/$path/0/0_0.png")
                add(tile to "$base/256/$path/2/1_1.png")
            }
        }
    }
    val images=remember(retry) { mutableStateMapOf<String,ImageBitmap?>() }
    LaunchedEffect(retry) {
        withContext(Dispatchers.IO) {
            val files=cache.listFiles().orEmpty()
            if(files.size>480) files.sortedBy { it.lastModified() }.take(files.size-400).forEach { it.delete() }
        }
    }
    LaunchedEffect(urls,retry) {
        images.keys.retainAll(urls.map { it.second }.toSet())
        urls.forEach { (_,url) -> memory.get(url)?.let { images[url]=it } }
        val missing=urls.map { it.second }.distinct().filter { it !in images }
        delay(220)
        missing.forEach { url ->
            launch {
                images[url]=withContext(Dispatchers.IO) {
                    workers.acquire()
                    try { ensureActive(); tile(cache,url) }
                    catch(e:CancellationException) { throw e }
                    catch(_:Exception) { null }
                    finally { workers.release() }
                }
            }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val side=size.width/(area.width*count)
        urls.forEach { (key,url) ->
            val bitmap=images[url] ?: return@forEach
            val origin=IntOffset(((key.x-left)*side).roundToInt(),((key.y-top)*side).roundToInt())
            val pixels=ceil(side).toInt()+1
            drawImage(bitmap,dstOffset=origin,dstSize=IntSize(pixels,pixels),
                alpha=if(url.contains("/coverage/")) .45f else 1f)
        }
    }
    val message=when {
        urls.any { it.second in images && images[it.second]==null } -> "Часть карты недоступна · нажмите ↻"
        urls.any { it.second !in images } -> "Загрузка карты…"
        else -> null
    }
    if(message!=null) Text(message,Modifier.background(Color.Black.copy(alpha=.7f)).padding(5.dp),color=Color.White,fontSize=12.sp)
}

private fun MapLayer.value(v:Double?,direction:Int?,u:Units):String {
    if(v==null) return "—"
    return when(this) {
        MapLayer.TEMP -> u.temp(v).deg()
        MapLayer.WIND -> direction.arrow()+u.speed(v).number()
        MapLayer.CLOUD -> "${v.roundToInt()}%"
        MapLayer.RAIN -> u.amount(v)
        MapLayer.SNOW -> (v*100).roundToInt().toString()
        MapLayer.STORM -> if(v>0) "⚡" else "·"
        else -> v.roundToInt().toString()
    }
}

private fun MapLayer.color(v:Double):Color {
    val fraction=when(this) {
        MapLayer.TEMP -> (v+25)/60
        MapLayer.RAIN -> v/5
        MapLayer.SNOW -> v/.4
        MapLayer.WIND -> v/16
        MapLayer.CLOUD -> v/100
        MapLayer.PRESSURE -> (v-980)/60
        else -> v
    }.toFloat().coerceIn(0f,1f)
    return when(this) {
        MapLayer.CLOUD -> Color(0xff394762).copy(alpha=fraction*.7f)
        MapLayer.RAIN,MapLayer.SNOW -> Color(0xff005bdf).copy(alpha=if(v>0) .18f+.55f*fraction else 0f)
        MapLayer.STORM -> Color(0xffab2369).copy(alpha=.65f*fraction)
        else -> lerp(Color(0xff1865de),Color(0xffea4518),fraction).copy(alpha=.36f)
    }
}

@Composable
private fun Grid(area:Bounds,field:MapField,layer:MapLayer,hour:Int,u:Units,origin:GeoPoint) {
    val points=remember(field) { field.bounds.grid() }
    val values=remember(field,layer,hour) { field.values(layer,hour) }
    Canvas(Modifier.fillMaxSize()) {
        fun pos(p:GeoPoint)=Offset(((.5+(p.x-area.center.x)/area.width)*size.width).toFloat(),
            ((.5+(p.y-area.center.y)/area.height)*size.height).toFloat())
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign=Paint.Align.CENTER; textSize=12*density; color=Color.White.toArgb()
        }
        val width=(field.bounds.width/area.width*size.width/4).toFloat()
        val height=(field.bounds.height/area.height*size.height/4).toFloat()
        values.forEachIndexed { i,v ->
            if(v!=null) drawRect(layer.color(v),pos(points[i])-Offset(width/2,height/2),Size(width,height))
        }
        if(layer==MapLayer.PRESSURE) contours(points,values) { a,b ->
            drawLine(Color(0xff3c1472),pos(a),pos(b),1.5f*density)
        }
        values.forEachIndexed { i,v ->
            if(i!=12 && (width<47*density || height<21*density)) return@forEachIndexed
            val at=pos(points[i])
            val p=if((pos(origin)-at).getDistance()<17*density) at+Offset(0f,17*density) else at
            val label=layer.value(v,field.hourly[i].sample("wind_direction_10m",hour)?.roundToInt(),u)
            val half=paint.measureText(label)/2+5*density
            drawRoundRect(Color(0xda102136),p-Offset(half,10*density),Size(half*2,20*density),CornerRadius(6*density))
            drawContext.canvas.nativeCanvas.drawText(label,p.x,p.y+4*density,paint)
        }
    }
}

@Composable
fun WeatherMap(city:City,zone:ZoneId,u:Units,layers:Set<MapLayer>,close:()->Unit) {
    BackHandler(onBack=close)
    val c=MaterialTheme.colorScheme
    val origin=remember(city) { GeoPoint.at(city.lat,city.lon) }
    var center by remember { mutableStateOf(origin) }
    var zoom by remember { mutableDoubleStateOf(6.0) }
    var layer by remember { mutableStateOf(layers.first()) }
    val radar=layer==MapLayer.RADAR
    var field by remember { mutableStateOf<MapField?>(null) }
    var frames by remember { mutableStateOf(emptyList<RadarFrame>()) }
    var hour by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var forceField by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val world=256.0*2.0.pow(zoom)*LocalDensity.current.density
    val area=Bounds(center,size.width/world,size.height/world)
    val request=area.copy(width=area.width*.8,height=area.height*.8)
    val ready=size.width>0 && size.height>0
    val times=if(radar) frames.map { it.time } else field?.times.orEmpty()
    val uri=LocalUriHandler.current
    LaunchedEffect(radar,ready,retry) {
        if(!ready) return@LaunchedEffect
        failed=false; playing=false; loading=true; hour=0
        try {
            if(radar) {
                frames=emptyList()
                frames=withContext(Dispatchers.IO) { radarFrames() }
                hour=frames.lastIndex
            } else if(field?.bounds!=request || forceField) {
                field=null
                field=withContext(Dispatchers.IO) { loadField(request,layers) }
                forceField=false
            }
        } catch(e:CancellationException) { throw e }
        catch(_:Exception) { failed=true }
        finally { loading=false }
    }
    LaunchedEffect(playing,radar) {
        while(playing && times.size>1) {
            delay(if(radar) 2400 else 850)
            hour=(hour+1)%times.size
        }
    }
    Column(Modifier.fillMaxSize().background(c.background).pointerInput(Unit) {
        awaitPointerEventScope { while(true) awaitPointerEvent() }
    }.safeDrawingPadding()) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            TextButton(close) { Text("‹ Назад") }
            Text(city.name,Modifier.weight(1f),color=c.onSurface,maxLines=1)
            TextButton({center=origin;zoom=6.0}) { Text("К городу") }
            TextButton({forceField=!radar;retry++},enabled=!loading) { Text("↻",fontSize=23.sp) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            layers.forEach { item ->
                FilterChip(layer==item,{playing=false; layer=item},{Text(item.title)})
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().onSizeChanged { size=it }
            .pointerInput(Unit) {
                detectTransformGestures { _,pan,scale,_ ->
                    val pixels=256.0*2.0.pow(zoom)*density
                    center=GeoPoint(center.x-pan.x/pixels,(center.y-pan.y/pixels).coerceIn(.01,.99))
                    zoom=(zoom+log2(scale.toDouble())).coerceIn(3.0,9.0)
                }
            }) {
            if(ready) {
                Tiles(area,zoom.toInt().coerceAtMost(if(radar) 7 else 9),if(radar) frames.getOrNull(hour)?.base else null,retry)
                if(!radar) field?.let { Grid(area,it,layer,hour,u,origin) }
                Canvas(Modifier.fillMaxSize()) {
                    val point=Offset(((.5+(origin.x-center.x)/area.width)*this.size.width).toFloat(),
                        ((.5+(origin.y-center.y)/area.height)*this.size.height).toFloat())
                    drawCircle(Color.White,6*density,point)
                    drawCircle(Color(0xff00685d),4*density,point)
                }
                if(!radar && !loading && field?.bounds!=request)
                    Button({retry++},Modifier.align(Alignment.BottomCenter).padding(8.dp)) { Text("Прогноз для этой области") }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
            TextButton({uri.openUri("https://www.openstreetmap.org/copyright")}) { Text("© OpenStreetMap contributors",fontSize=11.sp) }
            TextButton({uri.openUri(if(radar) "https://www.rainviewer.com/" else "https://open-meteo.com/")}) {
                Text(if(radar) "Радар © RainViewer" else "Прогноз © Open-Meteo",fontSize=11.sp)
            }
        }
        val info=when(layer) {
            MapLayer.TEMP -> u.degrees
            MapLayer.RAIN -> "${u.rainLabel} за предыдущий час"
            MapLayer.WIND -> "${u.wind.label} · куда дует"
            MapLayer.CLOUD -> "%"
            MapLayer.PRESSURE -> "гПа на уровне моря · шаг 4 гПа"
            MapLayer.SNOW -> "см"
            MapLayer.STORM -> "⚡ гроза по прогнозу"
            MapLayer.RADAR -> "Прошедшие осадки · затемнение вне охвата"
        }
        Row(Modifier.padding(horizontal=12.dp).horizontalScroll(rememberScrollState())) {
            Text(when { failed -> "Нет данных · повторите ↻"; loading -> "Загрузка…"; radar -> info
                else -> "Сетка прогноза 5×5 · $info" },fontSize=12.sp,color=c.onSurfaceVariant)
            if(layer==MapLayer.STORM) Text("   Молнии ↗",Modifier.clickable {
                uri.openUri("https://www.blitzortung.org/en/live_lightning_maps.php")
            },color=c.primary,fontSize=12.sp)
        }
        Row(Modifier.padding(horizontal=6.dp).height(48.dp),verticalAlignment=Alignment.CenterVertically) {
            if(times.size>1) {
                TextButton({playing=!playing}) { Text(if(playing) "Пауза" else "▶") }
                Slider(hour.toFloat(),{playing=false;hour=it.roundToInt()},Modifier.weight(1f),
                    valueRange=0f..times.lastIndex.toFloat(),steps=times.size-2)
                Text(times.getOrNull(hour)?.atZone(zone)?.format(DateTimeFormatter.ofPattern("dd.MM HH:mm")).orEmpty(),
                    color=c.onSurface,fontSize=13.sp,modifier=Modifier.padding(horizontal=6.dp))
            }
        }
    }
}
