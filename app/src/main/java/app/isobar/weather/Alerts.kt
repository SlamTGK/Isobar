package app.isobar.weather

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

enum class Risk(val title: String, val thresholds: List<Double>) {
    WET("Осадки за час",listOf(0.1,1.0,5.0)),
    COLD("Заморозки и мороз",listOf(0.0,-10.0,-20.0)),
    WIND("Ветер или порывы",listOf(10.0,15.0,20.0)),
    STORM("Гроза",emptyList()),
    ICE("Ледяной дождь или морось",emptyList()),
    HEAT("Жара",listOf(25.0,30.0,35.0)),
    DROP("Падение давления за 6 ч",listOf(4.0,7.0,10.0)),
    ZERO("Переход через 0 °C",emptyList());

    fun label(value: Double,units: Units) = when(this) {
        WET -> units.rainText(value)
        COLD,HEAT -> "${units.temp(value)}${units.degrees}"
        DROP -> {
            val n=value*if(units.hpa) 1.0 else .75006168
            val amount=if(n<1) String.format(ru,"%.1f",n) else kotlin.math.round(n).toInt().toString()
            "$amount ${units.pressureLabel}"
        }
        WIND -> units.windText(value)
        else -> ""
    }
}

data class Rules(val levels: List<Int> = listOf(0,0,1,0,0,-1,-1,-1),val custom:Map<Risk,Double> = emptyMap()) {
    fun level(r: Risk)=levels.getOrNull(r.ordinal) ?: -1
    fun set(r: Risk,i: Int)=copy(levels=Risk.entries.map { if(it==r) i else level(it) },custom=custom-r)
    fun encode()=Risk.entries.joinToString(",") { custom[it]?.let { n -> "=$n" } ?: level(it).toString() }
    companion object {
        fun decode(text: String?): Rules {
            val values=text?.split(",") ?: return Rules()
            val custom=mutableMapOf<Risk,Double>()
            return Rules(Risk.entries.map { r ->
                val raw=values.getOrNull(r.ordinal)
                val n=raw?.takeIf { it.startsWith("=") }?.drop(1)?.toDoubleOrNull()
                if(n!=null && n in r.range() && r.thresholds.isNotEmpty()) {
                    custom[r]=n
                    0
                } else raw?.toIntOrNull()?.takeIf { it in -1..maxOf(0,r.thresholds.lastIndex) }
                    ?: Rules().level(r)
            },custom)
        }
    }
}

fun Risk.range()=when(this) {
    Risk.COLD,Risk.HEAT -> -90.0..65.0
    Risk.WET -> .01..500.0
    else -> .1..150.0
}

data class Warning(val risk: Risk,val start: ZonedDateTime,val peak: Double,val ongoing: Boolean) {
    fun text(units: Units): String {
        val time=if(ongoing) "Текущий час" else start.format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))
        val detail=risk.label(peak,units)
        return "$time · ${risk.title}" + if(detail.isEmpty()) "" else
            (if(risk==Risk.COLD) " · мин. " else " · макс. ")+detail
    }
    fun due(last: Long,now: Long)=last==0L || now-last !in 0L until 12*3600000L
}

internal fun Forecast.riskValue(risk:Risk,w:Weather,rules:Rules):Double? {
    val index=rules.level(risk)
    if(index<0) return null
    val limit=rules.custom[risk] ?: risk.thresholds.getOrNull(index) ?: 1.0
    val value=when(risk) {
        Risk.WET -> w.mm
        Risk.COLD,Risk.HEAT -> w.temp
        Risk.DROP -> w.pressureHpa?.let { p -> byTime[w.time.toEpochSecond()-21600]?.pressureHpa?.minus(p) }
        Risk.ZERO -> {
            if(w.temp==null || w.temp==0.0) return null
            var previous=w.time.toEpochSecond()-3600
            while(byTime[previous]?.temp==0.0) previous-=3600
            val last=byTime[previous]?.temp
            if(last!=null && (last<0)!=(w.temp<0)) 1.0 else null
        }
        Risk.WIND -> listOfNotNull(w.speed,w.gust).maxOrNull()
        Risk.STORM -> if(w.code==95 || w.code==96 || w.code==99) 1.0 else null
        Risk.ICE -> if(w.code==56 || w.code==57 || w.code==66 || w.code==67) 1.0 else null
    } ?: return null
    return value.takeIf { if(risk==Risk.COLD) it<=limit else it>=limit }
}

fun Forecast.warnings(rules: Rules,at: ZonedDateTime=now.time): List<Warning> {
    val end=at.plusHours(24)
    val upcoming=hours.filter { it.time.plusHours(1)>at && it.time.minusHours(1)<end }
    return Risk.entries.mapNotNull { risk ->
        if(rules.level(risk)<0) return@mapNotNull null
        val hits=upcoming.mapNotNull sample@{ w ->
            // Hourly precipitation is timestamped at the end of the accumulation.
            val start=if(risk==Risk.WET) w.time.minusHours(1) else w.time
            if(start>=end || start.plusHours(1)<=at) return@sample null
            riskValue(risk,w,rules)?.let { start to it }
        }
        val first=hits.minOfOrNull { it.first } ?: return@mapNotNull null
        Warning(risk,first,if(risk==Risk.COLD) hits.minOf { it.second } else hits.maxOf { it.second },first<=at)
    }.sortedBy { it.start }
}
