package app.isobar.weather

import kotlin.math.roundToInt
import java.time.LocalTime

internal enum class GraphLayer(val metric:Metric,val title:String=metric.label) {
    WIND(Metric.WIND), GUST(Metric.WIND,"Порывы"), PRESSURE(Metric.PRESSURE),
    HUMIDITY(Metric.HUMIDITY), CLOUDS(Metric.CLOUDS), CHANCE(Metric.CHANCE),
    RAIN(Metric.RAIN), DEW(Metric.DEW), VISIBILITY(Metric.VISIBILITY), UV(Metric.UV);

    // Keep the chart shape independent of display units and rounding.
    fun value(w:Weather):Double?=when(this) {
        WIND -> w.speed
        GUST -> w.gust
        PRESSURE -> w.pressureHpa
        HUMIDITY -> w.humidity?.toDouble()
        CLOUDS -> w.clouds?.toDouble()
        CHANCE -> w.chance?.toDouble()
        RAIN -> w.mm
        DEW -> w.dew
        VISIBILITY -> w.visibilityM?.toDouble()
        UV -> w.uv?.toDouble()
    }

    fun reading(slot:Slot,units:Units)=when(this) {
        WIND,GUST -> units.windText(value(slot.w))
        RAIN -> units.rainText(slot.w.mm)
        DEW -> units.temp(slot.w.dew)?.let { "$it ${units.degrees}" } ?: "—"
        else -> units.reading(metric,slot)
    }

    companion object {
        const val LIMIT=2
        fun decode(raw:String?)=raw.orEmpty().split(',').mapNotNull { key ->
            entries.firstOrNull { it.name==key }
        }.distinct().take(LIMIT)
    }
}

internal fun GraphLayer.fractions(slots:List<Slot>,pairedWind:Boolean=false):List<Float?> {
    val values=slots.map { value(it.w) }
    val known=values.filterNotNull()
    if(known.isEmpty()) return List(slots.size) { null }
    val low=if(this==GraphLayer.PRESSURE || this==GraphLayer.DEW) known.min() else 0.0
    val high=when(this) {
        GraphLayer.HUMIDITY,GraphLayer.CLOUDS,GraphLayer.CHANCE -> 100.0
        GraphLayer.WIND,GraphLayer.GUST -> if(pairedWind)
            slots.maxOf { maxOf(it.w.speed ?: 0.0,it.w.gust ?: 0.0) } else known.max()
        else -> known.max()
    }
    return values.map { v -> v?.let {
        if(high==low) (if(this==GraphLayer.PRESSURE || this==GraphLayer.DEW) .5f else 0f)
        else ((v-low)/(high-low)).toFloat().coerceIn(0f,1f)
    } }
}

internal data class LightSection(val start:Float,val end:Float,val daylight:Boolean)

// In hourly mode the tick is at the centre of the column. A daily column spans midnight to midnight.
internal fun Slot.lightSections():List<LightSection> {
    val sun=w.sun ?: return emptyList()
    val rise=sun.rise
    val set=sun.set
    if(sun.minutes==0 || sun.minutes==1440) return listOf(LightSection(0f,1f,sun.minutes==1440))
    if(rise==null || set==null || rise==set) return emptyList()
    val date=w.time.toLocalDate()
    val zone=w.time.zone
    val start=if(day) date.atStartOfDay(zone) else w.time.minusSeconds(span*1800L)
    val end=if(day) date.plusDays(1).atStartOfDay(zone) else w.time.plusSeconds(span*1800L)
    val seconds=end.toEpochSecond()-start.toEpochSecond()
    val events=buildList {
        for(delta in -1L..1L) {
            fun event(clock:LocalTime,light:Boolean) {
                val t=date.plusDays(delta).atTime(clock).atZone(zone).toEpochSecond()
                add((t-start.toEpochSecond()) to light)
            }
            event(rise,true)
            event(set,false)
        }
    }.sortedBy { it.first }
    return buildList {
        var left=0f
        var light=false
        for((offset,next) in events) {
            val right=(offset.toFloat()/seconds).coerceIn(0f,1f)
            if(right>left) add(LightSection(left,right,light))
            light=next
            left=right
        }
        if(left<1f) add(LightSection(left,1f,light))
    }
}

internal fun Slot.hourTick()=w.format(if(w.time.minute==0) "HH" else "HH:mm")

internal fun List<Slot>.presentColumn(now:Long):Int {
    val zone=firstOrNull()?.w?.time?.zone ?: return -1
    val date=java.time.Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
    // A "now" sample can start partway through the hour, just before the next column.
    return indexOfLast { slot ->
        if(slot.day) slot.w.time.toLocalDate()==date
        else now-slot.w.time.toEpochSecond() in 0L until slot.span*3600L
    }
}

// Reserve space around the actual text, including its halo. The selected column
// is placed first; neighbouring labels may move one line away from the curve.
internal class LabelSpace {
    private data class Box(val x:Float,val y:Float,val half:Float,val height:Float)
    private val used=ArrayList<Box>()
    fun reset()=used.clear()
    fun place(x:Float,y:Float,half:Float,height:Float,dir:Int,limit:Float):Float? {
        for(step in 0..1) {
            val center=y+dir*step*height
            if(center<height/2 || center>limit-height/2) continue
            if(used.none { kotlin.math.abs(it.x-x)<half+it.half && kotlin.math.abs(it.y-center)<(height+it.height)/2 }) {
                used.add(Box(x,center,half,height))
                return center
            }
        }
        return null
    }
}

internal fun Slot.selectionKey()=if(day) w.time.toLocalDate().toString() else w.time.toInstant().toString()

internal fun List<Slot>.selectedColumn(keys:List<String>,selected:String,now:Weather?,fixedDay:Boolean):Int {
    val index=if(selected.isEmpty()) indexOfFirst { it.w===now } else keys.indexOf(selected)
    if(index>=0 || !fixedDay || isEmpty()) return index
    if(selected.isEmpty()) return 0
    // Keep the selected instant when switching from single hours to wider columns.
    val instant=runCatching { java.time.Instant.parse(selected).epochSecond }.getOrNull() ?: return 0
    return indexOfFirst { instant-it.w.time.toEpochSecond() in 0L until it.span*3600L }.coerceAtLeast(0)
}

// Groups change with the data. The cursor only moves a label within its own group.
internal class TemperatureLabels(slots:List<Slot>,values:List<Int?>) {
    private val groups=arrayOfNulls<IntRange>(values.size)
    init {
        var start=0
        while(start<values.size) {
            val value=values[start]
            var end=start
            while(value!=null && end<values.lastIndex && values[end+1]==value &&
                slots[end+1].day==slots[start].day) end++
            if(value!=null) {
                val range=start..end
                for(i in range) groups[i]=range
            }
            start=end+1
        }
    }
    fun position(i:Int,selected:Int):Float? {
        val range=groups[i] ?: return null
        val pos=if(selected in range) selected.toFloat() else (range.first+range.last)/2f
        return pos.takeIf { it.toInt()==i }
    }
}

internal data class ThermalSource(val main:Map<ForecastModel,Double>,val night:Map<ForecastModel,Double>?=null) {
    val models=ForecastModel.entries.filter { it in main || night?.containsKey(it)==true }
    val key=models.joinToString { it.name }
    fun percent(model:ForecastModel,atNight:Boolean=false)=
        (if(atNight) night else main)?.get(model)?.let { "${(it*100).roundToInt()}%" } ?: "—"
}

internal fun List<ForecastModel>.sourceTitle()=when(size) {
    0 -> "Нет данных"
    1 -> first().label
    in 2..4 -> "$size модели"
    else -> "$size моделей"
}

internal fun List<Point>.revisionRanges()=filter { it.temp!=null && it.issued<=it.t }
    .groupBy { it.t }.mapNotNull { (t,points) ->
        val values=points.distinctBy { it.issued }.mapNotNull { it.temp }
        if(values.size<2) null else t to (values.max()-values.min())
    }.toMap()

internal fun Slot.withVariation(values:Map<Long,Double>):Slot {
    val start=if(day) w.time.toLocalDate().atStartOfDay(w.time.zone) else w.time
    return copy(variation=(0 until span).mapNotNull { values[start.toEpochSecond()+it*3600L] }.maxOrNull())
}

internal const val WIDE_SPREAD=5.0
internal fun agreementLevel(delta:Double)=when {
    delta<=2.0 -> "высокое"
    delta<=WIDE_SPREAD -> "среднее"
    else -> "низкое"
}

internal data class Spread(val low:Int,val high:Int,val count:Int,val wide:Boolean) {
    fun label()="${low.deg()}…${high.deg()} ($count)"
}
internal data class Band(val main:Spread?,val night:Spread?)
// For a daily extreme, a partial series might miss the peak entirely.
internal fun Slot.agreement(reports:List<Forecast>):String {
    fun part(day:Boolean):String {
        val start=w.time.toLocalDate().atTime(if(day) 6 else 18,0).atZone(w.time.zone)
        val hours=intervalHours(start)
        val values=reports.mapNotNull { report ->
            val samples=hours.map { report.byTime[it]?.temp ?: return@mapNotNull null }
            if(day) samples.maxOrNull() else samples.minOrNull()
        }
        if(values.size<2) return "мало данных"
        return "${agreementLevel(values.max()-values.min())} (${values.size})"
    }
    return "Согласие · день: ${part(true)} · ночь: ${part(false)}"
}
// Match the displayed calendar date or exact interval, even when an older report
// starts on a different day or a model's first displayed hour has shifted.
internal fun List<Slot>.alignedForecast(report:Forecast,now:Weather,previous:Boolean=false)=map { slot ->
    val t=slot.w.time
    when {
        slot.day -> report.daySlot(t.toLocalDate())
        slot.w!==now -> report.atHour(t,slot.span)
        previous && t.toInstant()!=report.now.time.toInstant() -> report.temperatureAt(t)?.let { Slot(it) }
        else -> report.atCurrent(t)?.let { Slot(it) }
    }
}

internal fun List<Slot>.corridor(reports:List<Forecast>,now:Weather,units:Units):List<Band> {
    fun range(values:List<Double>)=if(values.size<2) null else
        Spread(units.temp(values.min())!!,units.temp(values.max())!!,values.size,values.max()-values.min()>WIDE_SPREAD)
    val aligned=reports.map { alignedForecast(it,now) }
    return indices.map { i ->
        Band(range(aligned.mapNotNull { it[i]?.w?.temp }),range(aligned.mapNotNull { it[i]?.night }))
    }
}

internal fun Slot.thermalSource(base:ForecastModel,result:PersonalResult?):ThermalSource {
    fun weights(sample:Weather?):Map<ForecastModel,Double> {
        if(sample?.temp==null) return emptyMap()
        val t=sample.time.toEpochSecond()
        val current=sample===result?.forecast?.now
        val advice=(if(current) result?.current else result?.hours?.get(t))?.get(Field.TEMP)
        val fallback=if(!current && result!=null && t in result.filled) ForecastModel.AUTO else base
        return advice?.contributors ?: mapOf(fallback to 1.0)
    }
    if(!day) return ThermalSource(weights(w))
    if(result==null) return ThermalSource(weights(w),weights(w.copy(temp=night)))
    val date=w.time.toLocalDate()
    val today=result.forecast.byDate[date].orEmpty()
    val next=result.forecast.byDate[date.plusDays(1)].orEmpty()
    val high=today.firstOrNull { it.time.hour in 6..17 && it.temp==w.temp }
    val low=(today.filter { it.time.hour>=18 }+next.filter { it.time.hour<6 }).firstOrNull { it.temp==night }
    return ThermalSource(weights(high),weights(low))
}
