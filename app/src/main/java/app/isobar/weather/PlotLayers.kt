package app.isobar.weather

import kotlin.math.roundToInt

internal fun List<Point>.revisionRanges()=filter { it.temp!=null && it.issued<=it.t }
    .groupBy { it.t }.mapNotNull { (t,points) ->
        val values=points.distinctBy { it.issued }.mapNotNull { it.temp }
        if(values.size<2) null else t to (values.max()-values.min())
    }.toMap()

internal fun Slot.withVariation(values:Map<Long,Double>):Slot {
    val start=if(day) w.time.toLocalDate().atStartOfDay(w.time.zone) else w.time
    return copy(variation=(0 until span).mapNotNull { values[start.toEpochSecond()+it*3600L] }.maxOrNull())
}

internal data class Spread(val low:Int,val high:Int,val count:Int) {
    fun label()="${low.deg()}…${high.deg()} ($count)"
}
internal data class Band(val main:Spread?,val night:Spread?)
internal fun List<Slot>.corridor(reports:List<Forecast>,now:Weather,hourly:Boolean,mode:Mode,
                                step:Int,period:Int,units:Units):List<Band> {
    fun range(values:List<Double>)=if(values.size<2) null else
        Spread(units.temp(values.min())!!,units.temp(values.max())!!,values.size)
    val aligned=reports.map { r ->
        val line=align(r.timeline(hourly,mode,step,period))
        mapIndexed { i,s -> if(s.w===now) r.atCurrent(now.time)?.let { Slot(it) } else line[i] }
    }
    return indices.map { i ->
        Band(range(aligned.mapNotNull { it[i]?.w?.temp }),range(aligned.mapNotNull { it[i]?.night }))
    }
}

internal fun Slot.thermalSource(base:ForecastModel,result:PersonalResult?):String {
    fun label(sample:Weather?):String {
        if(sample?.temp==null) return "—"
        val t=sample.time.toEpochSecond()
        val current=sample===result?.forecast?.now
        val advice=(if(current) result?.current else result?.hours?.get(t))?.get(Field.TEMP)
        return advice?.contributors?.entries?.joinToString(" + ") {
            it.key.label+if(advice.contributors.size>1) " ${(it.value*100).roundToInt()}%" else ""
        } ?: if(!current && result!=null && t in result.filled) ForecastModel.AUTO.label else base.label
    }
    if(!day || result==null) return label(w)
    val date=w.time.toLocalDate()
    val today=result.forecast.byDate[date].orEmpty()
    val next=result.forecast.byDate[date.plusDays(1)].orEmpty()
    val high=today.firstOrNull { it.time.hour in 6..17 && it.temp==w.temp }
    val low=(today.filter { it.time.hour>=18 }+next.filter { it.time.hour<6 }).firstOrNull { it.temp==night }
    val a=label(high)
    val b=label(low)
    return if(a==b) a else "день: $a · ночь: $b"
}
