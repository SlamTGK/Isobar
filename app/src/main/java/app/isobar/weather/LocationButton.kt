package app.isobar.weather

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.Geocoder
import android.os.SystemClock
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.math.*

private const val permission = Manifest.permission.ACCESS_COARSE_LOCATION

internal fun locationAgeMinutes(nowNanos: Long, fixNanos: Long) =
    ((nowNanos-fixNanos).coerceAtLeast(0)/60_000_000_000L).toInt()

internal fun nearbyCity(places: List<City>, lat: Double, lon: Double): City? {
    fun distance(c: City): Double {
        val a=sin(Math.toRadians(c.lat-lat)/2).pow(2) +
            cos(Math.toRadians(lat))*cos(Math.toRadians(c.lat))*sin(Math.toRadians(c.lon-lon)/2).pow(2)
        return 12742*asin(sqrt(a.coerceIn(0.0,1.0)))
    }
    return places.filter { it.name!="Моё место" }.minByOrNull(::distance)?.takeIf { distance(it)<=12 }
}

private fun Location.age() = locationAgeMinutes(SystemClock.elapsedRealtimeNanos(),elapsedRealtimeNanos)

private suspend fun locate(context: Context): Location? {
    if (ContextCompat.checkSelfPermission(context,permission)!=PackageManager.PERMISSION_GRANTED) return null
    val manager = context.getSystemService(LocationManager::class.java)
    if (!LocationManagerCompat.isLocationEnabled(manager)) return null
    val providers = listOf(LocationManager.NETWORK_PROVIDER,"fused").filter {
        it in manager.allProviders && manager.isProviderEnabled(it)
    }
    fun latest() = (providers + LocationManager.PASSIVE_PROVIDER).mapNotNull {
        runCatching { manager.getLastKnownLocation(it) }.getOrNull()
    }.maxByOrNull { it.elapsedRealtimeNanos }
    latest()?.takeIf { it.age()<3 }?.let { return it }
    val fix = if(providers.isEmpty()) null else withTimeoutOrNull(12000L) {
        suspendCancellableCoroutine<Location?> { continuation ->
            val signals=providers.map { CancellationSignal() }
            continuation.invokeOnCancellation { signals.forEach { it.cancel() } }
            var remaining=providers.size
            fun finish(location: Location?) {
                remaining--
                if(continuation.isActive && (location!=null || remaining==0)) {
                    continuation.resume(location)
                    signals.forEach { it.cancel() }
                }
            }
            providers.forEachIndexed { i,provider ->
                if(continuation.isActive) try {
                    LocationManagerCompat.getCurrentLocation(manager,provider,signals[i],
                        ContextCompat.getMainExecutor(context)) { finish(it) }
                } catch (_: RuntimeException) { finish(null) }
            }
        }
    }
    return (fix ?: latest())?.takeIf { it.age()<60 }
}

@Suppress("DEPRECATION")
private suspend fun resolvePlace(context: Context, fix: Location, places: List<City>): City {
    val lat=round(fix.latitude*100)/100
    val lon=round(fix.longitude*100)/100
    val nearby=nearbyCity(places,lat,lon)
    val address=withTimeoutOrNull(5000L) {
        if(!Geocoder.isPresent()) return@withTimeoutOrNull null
        val geocoder=Geocoder(context,ru)
        if(android.os.Build.VERSION.SDK_INT>=33) {
            suspendCancellableCoroutine<android.location.Address?> { pending ->
                try {
                    geocoder.getFromLocation(lat,lon,1,object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<android.location.Address>) {
                            if(pending.isActive) pending.resume(addresses.firstOrNull())
                        }
                        override fun onError(errorMessage: String?) {
                            if(pending.isActive) pending.resume(null)
                        }
                    })
                } catch (_: RuntimeException) { if(pending.isActive) pending.resume(null) }
            }
        } else withContext(Dispatchers.IO) {
            runCatching { geocoder.getFromLocation(lat,lon,1)?.firstOrNull() }.getOrNull()
        }
    }
    val name=address?.locality?.takeIf { it.isNotBlank() } ?: nearby?.name ?: address?.subAdminArea ?: "Моё место"
    val region=listOfNotNull(address?.adminArea,address?.countryName).joinToString(", ")
    return City(name,lat,lon,region.ifBlank { "Примерная геопозиция" })
}

@Composable
fun LocationButton(places: List<City>,choose: (City)->Unit) {
    val context = LocalContext.current
    var locating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<City?>(null) }
    var age by remember { mutableIntStateOf(0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) locating=true
        else error="Нет доступа к геопозиции. Выберите город вручную."
    }
    LaunchedEffect(locating) {
        if (!locating) return@LaunchedEffect
        val fix = try { locate(context) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        if (fix==null) error="Нет позиции за последний час. Проверьте геолокацию и сеть или выберите город вручную."
        else {
            result=resolvePlace(context,fix,places)
            age=fix.age()
        }
        locating=false
    }
    TextButton({
        error=""
        result=null
        if(ContextCompat.checkSelfPermission(context,permission)==PackageManager.PERMISSION_GRANTED)
            locating=true
        else request.launch(permission)
    },enabled=!locating) {
        Text(if(locating) "Определяем место…" else "◎  Определить моё место")
    }
    if(error.isNotEmpty()) Text(error,fontSize=12.sp,lineHeight=16.sp)
    result?.let {
        Text(if(age==0) "Примерная позиция · сейчас" else "Последняя позиция · $age мин назад",
            fontSize=12.sp,lineHeight=16.sp)
        TextButton({choose(it)}) { Text("${it.name} · Открыть прогноз →") }
    }
}
