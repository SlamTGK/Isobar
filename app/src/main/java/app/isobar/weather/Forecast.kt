package app.isobar.weather

import java.time.ZonedDateTime
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.*

data class Daylight(val rise: LocalTime?, val set: LocalTime?, val minutes: Int?)

data class Weather(
    val time: ZonedDateTime, val temp: Double?, val feels: Double?, val code: Int?,
    val speed: Double?, val direction: Int?, val humidity: Int?, val mm: Double?,
    val chance: Int?, val clouds: Int?, val uv: Int?,
    val pressureHpa: Double? = null, val gust: Double? = null, val dew: Double? = null,
    val visibilityM: Int? = null, val sun: Daylight? = null,
    val snowCm:Double?=null, val soil:Double?=null,
    val snowfall:Double?=null,val liquid:Double?=null,val mixedWet:Boolean=false
) {
    val pressureMm: Int? get() = pressureHpa?.let { (it * 0.75006168).roundToInt() }
}
internal fun hourFloor(t:Long,anchor:Long)=t-Math.floorMod(t-anchor,3600L)

data class Forecast(val now: Weather, val hours: List<Weather>) {
    // Absolute timestamps keep the two occurrences of a repeated local hour distinct.
    internal val byTime by lazy { hours.associateBy { it.time.toEpochSecond() } }
    internal val byDate by lazy { hours.groupBy { it.time.toLocalDate() } }
    // One immutable forecast can feed the main plot, the corridor and several comparisons.
    internal val daily by lazy { byDate.mapValues { (date, samples) -> lazy { aggregateDay(date,samples) } } }

    // The provider's hourly grid need not start on the hour in UTC.
    internal fun hourAtOrBefore(t:Long):Long {
        val anchor=hours.firstOrNull()?.time?.toEpochSecond() ?: 0L
        return hourFloor(t,anchor)
    }

    internal fun leadTime(issued:Long,lead:Int)=hourAtOrBefore(issued+3599)+lead*3600L
}
internal fun Int?.isFog()=this==45 || this==48
internal val Weather.strongWind get()=(speed ?: 0.0)>=15.0

data class Slot(val w: Weather, val day: Boolean = false, val night: Double? = null, val span: Int = 1,
                val feelsNight:Double?=null,val variation:Double?=null,val fog:Boolean=w.code.isFog()) {
    fun description()=w.code.description()+if(fog && !w.code.isFog()) " · также туман" else ""
}
enum class Metric(val label: String) {
    TEMP("°C"), PRESSURE("Давление"), WIND("Ветер"), HUMIDITY("Влажность"), RAIN("Осадки"),
    CLOUDS("Облачность"), UV("УФ-индекс"), DEW("Точка росы"), VISIBILITY("Видимость"),
    SNOW("Снежный покров"), SOIL("Температура почвы"), MOON("Луна · освещённость"),
    CHANCE("Вероятность осадков"), LIGHT("Световой день · мин"), CHANGE("Изменчивость температуры"),
    SNOWFALL("Выпадет снега · см");

    fun lines(slot: Slot) = Units().lines(this,slot)
}

fun List<Slot>.rainPeak(): Double? = mapNotNull { it.w.mm }.maxOrNull()
enum class Mode(val label: String) {
    MIX("Сейчас + часы + дни"), SINGLE("День и ночь"),
    DOUBLE("Две линии"), SMALL("Две линии · сдвиг ¼"),
    HALF("Две линии · сдвиг ½"), HOURS("Часы + дни"), NOW_DAYS("Сейчас + дни");

    internal val firstDay get()=if(this==MIX || this==HOURS || this==NOW_DAYS) 1 else 0
}

fun Slot.sameInterval(other: Slot) = day==other.day && if(day)
    w.time.toLocalDate()==other.w.time.toLocalDate()
else span==other.span && w.time.toInstant()==other.w.time.toInstant()

fun List<Slot>.align(other: List<Slot>) = map { target -> other.find(target::sameInterval) }

fun Forecast.today(step:Int)=hoursOn(now.time.toLocalDate(),step)

internal fun Forecast.hoursOn(date:LocalDate,step:Int):List<Slot> {
    val start=date.atStartOfDay(now.time.zone)
    val length=java.time.Duration.between(start,date.plusDays(1).atStartOfDay(start.zone)).toHours().toInt()
    return hourlySlots(start,step,length)
}

fun Forecast.previous(slot:Slot):Slot? {
    val t=slot.w.time.minusDays(1)
    if(t.hour!=slot.w.time.hour) return null
    return interval(t,slot.span,byTime[t.toEpochSecond()] ?: return null)
}

// Open-Meteo timestamps precipitation at the end of each preceding hour.
private fun Forecast.interval(start: ZonedDateTime, count: Int, sample: Weather): Slot {
    var sum=0.0
    var snow:Double?=0.0
    var complete=true
    var chance:Int?=null
    var peakWet:Weather?=null
    val first=start.toEpochSecond()
    // Fog is instantaneous: include the start, unlike the preceding-hour precipitation sums.
    val fog=(0 until count).any { byTime[first+3600L*it]?.code.isFog() }
    for(i in 1..count) {
        val hour=byTime[first+3600L*i]
        if(hour?.mm==null) complete=false else sum+=hour.mm
        snow=hour?.snowfall?.let { amount -> snow?.plus(amount) }
        if(hour?.mm!=null && hour.mm>=.1 && hour.mm>(peakWet?.mm ?: 0.0)) peakWet=hour
        hour?.chance?.let { chance=max(chance ?: it,it) }
    }
    val code=when {
        peakWet!=null -> peakWet.code?.takeIf { it>=51 } ?: 100
        complete && sample.code in 51..86 -> sample.skyCode()
        else -> sample.code
    }
    return Slot(sample.copy(mm=if(complete) sum else null,chance=chance,code=code,
        snowfall=snow,liquid=null,mixedWet=(peakWet?.snowfall ?: 0.0)>0 && (peakWet?.liquid ?: 0.0)>0),
        span=count,fog=fog)
}

val hourPeriods = listOf(6,12,24,48,72)
val dayPeriods = listOf(5,7,10,15)
fun hourStep(hours: Int, requested: Int, compact: Boolean): Int {
    val capacity = if (requested == 0) (if (compact) 10 else 12) else (if (compact) 14 else 18)
    val minimum = (hours + capacity - 1) / capacity
    return max(minimum, requested).coerceAtMost(hours)
}

private fun Forecast.hourlySlots(t:ZonedDateTime,step:Int,period:Int)=
    (0 until period step step).mapNotNull { i ->
        val start = t.plusHours(i.toLong())
        atHour(start,min(step,period-i))
    }

internal fun Forecast.atHour(start:ZonedDateTime,span:Int):Slot? =
    byTime[start.toEpochSecond()]?.let { interval(start,span,it) }

internal fun Forecast.daySlot(date:LocalDate):Slot? = daily[date]?.value

private fun Forecast.aggregateDay(date:LocalDate,samples:List<Weather>):Slot {
    val midnight=date.atStartOfDay(now.time.zone)
    val day=samples.filter { it.time.hour in 6..17 }
    val night=samples.filter { it.time.hour>=18 } +
        byDate[date.plusDays(1)].orEmpty().filter { it.time.hour<6 }
    val noon=day.minByOrNull { abs(it.time.hour-12) } ?: samples.first()
    val wind=day.maxByOrNull { it.speed ?: -1.0 } ?: noon
    val w=noon.copy(temp=day.mapNotNull { it.temp }.maxOrNull(),feels=day.mapNotNull { it.feels }.maxOrNull(),
        gust=day.mapNotNull { it.gust }.maxOrNull(),
        speed=wind.speed,direction=wind.direction,uv=day.mapNotNull { it.uv }.maxOrNull())
    val count=java.time.Duration.between(midnight,date.plusDays(1).atStartOfDay(midnight.zone)).toHours().toInt()
    return interval(midnight,count,w).copy(day=true,night=night.mapNotNull { it.temp }.minOrNull(),
        feelsNight=night.mapNotNull { it.feels }.minOrNull())
}

fun Forecast.timeline(hourly: Boolean, mode: Mode, step: Int, period: Int = if (hourly) 24 else 15): List<Slot> {
    val t = now.time.withMinute(0).withSecond(0).withNano(0)
    if (hourly) return hourlySlots(t,step,period)
    val mixed = mode == Mode.MIX || mode == Mode.HOURS
    val today = t.toLocalDate()
    val slots = mutableListOf<Slot>()
    if (mixed) {
        val remaining = byDate[today].orEmpty().filter { it.time >= t }
        if (mode == Mode.MIX) slots.add(Slot(now))
        val future = remaining.drop(if (mode == Mode.MIX) 1 else 0)
        if (future.isNotEmpty()) {
            val chunk = ceil(future.size / (3.0 - slots.size)).toInt()
            future.chunked(chunk).forEach { slots.add(interval(it.first().time, it.size, it.first())) }
        }
    }
    if (mode==Mode.NOW_DAYS) slots.add(Slot(now))
    for (i in mode.firstDay until period) {
        daySlot(today.plusDays(i.toLong()))?.let(slots::add)
    }
    return slots
}

fun demo(): Forecast {
    val start = ZonedDateTime.now().toLocalDate().atStartOfDay(java.time.ZoneId.systemDefault())
    val highs = listOf(-6,-4,-2,1,-3,-9,-14,-18,-11,-6,-7,-4,2,3,1,-2)
    val hours = List(384) { i ->
        val h = i % 24
        val d = i / 24
        val temp = highs[d] - (4 - 4 * cos((h - 14) * PI / 12)).roundToInt()
        val rain = if (d % 4 in 1..2 && h in 11..16) (h - 10) * 0.25 else 0.0
        val fog = d in 2..3 && h in 5..(if(d==2) 8 else 12)
        val wind = if(d==4 && h in 10..13) 16.0 else 2.0 + i % 6
        Weather(start.plusHours(i.toLong()), temp.toDouble(), temp - 4.0,
            when {
                fog -> 45
                d==2 && h==13 -> 66
                d==13 && h==14 -> 95
                rain>0 -> if(temp<0) 73 else 61
                else -> d%4
            },
            wind, i * 17 % 360, 68 + i % 22, rain, if (rain > 0) 75 else 5, d * 21 % 100, 2,
            1012 + 9 * sin(i / 18.0), wind+4, temp - 3.0, if(fog) 400 else if (rain>0) 3300 else 18000,
            Daylight(LocalTime.of(8,30-d), LocalTime.of(16,5+d), 455+2*d),5.0+d,temp-1.0)
    }
    val yesterday=hours.take(24).map { it.copy(time=it.time.minusDays(1),temp=it.temp?.plus(3)) }
    return Forecast(hours[ZonedDateTime.now().hour], yesterday+hours)
}
