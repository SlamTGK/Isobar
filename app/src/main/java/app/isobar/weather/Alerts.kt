package app.isobar.weather

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

enum class Risk(val title: String, val thresholds: List<Double>) {
    WET("Осадки за час",listOf(0.1,1.0,5.0)),
    COLD("Заморозки и мороз",listOf(0.0,-10.0,-20.0)),
    WIND("Ветер или порывы",listOf(10.0,15.0,20.0)),
    STORM("Гроза",emptyList()),
    ICE("Ледяной дождь или морось",emptyList());

    fun label(value: Double,units: Units) = when(this) {
        WET -> units.rainText(value)
        COLD -> "${units.temp(value)}${units.degrees}"
        WIND -> units.windText(value)
        else -> ""
    }
}

data class Rules(val levels: List<Int> = listOf(0,0,1,0,0)) {
    fun level(r: Risk)=levels[r.ordinal]
    fun set(r: Risk,i: Int)=Rules(levels.toMutableList().apply { this[r.ordinal]=i })
    fun encode()=levels.joinToString(",")
    companion object {
        fun decode(text: String?): Rules {
            val values=text?.split(",") ?: return Rules()
            return Rules(Risk.entries.map { r ->
                values.getOrNull(r.ordinal)?.toIntOrNull()?.takeIf { it in -1..maxOf(0,r.thresholds.lastIndex) }
                    ?: Rules().level(r)
            })
        }
    }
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

fun Forecast.warnings(rules: Rules,at: ZonedDateTime=now.time): List<Warning> {
    val end=at.plusHours(24)
    return Risk.entries.mapNotNull { risk ->
        val index=rules.level(risk)
        if(index<0) return@mapNotNull null
        val limit=risk.thresholds.getOrNull(index) ?: 1.0
        val hits=hours.mapNotNull sample@{ w ->
            // Hourly precipitation is timestamped at the end of the accumulation.
            val start=if(risk==Risk.WET) w.time.minusHours(1) else w.time
            if(start>=end || start.plusHours(1)<=at) return@sample null
            val value=when(risk) {
                Risk.WET -> w.mm
                Risk.COLD -> w.temp
                Risk.WIND -> listOfNotNull(w.speed,w.gust).maxOrNull()
                Risk.STORM -> if(w.code in listOf(95,96,99)) 1.0 else null
                Risk.ICE -> if(w.code in listOf(56,57,66,67)) 1.0 else null
            } ?: return@sample null
            if(if(risk==Risk.COLD) value<=limit else value>=limit) start to value else null
        }
        val first=hits.minOfOrNull { it.first } ?: return@mapNotNull null
        Warning(risk,first,if(risk==Risk.COLD) hits.minOf { it.second } else hits.maxOf { it.second },first<=at)
    }.sortedBy { it.start }
}
