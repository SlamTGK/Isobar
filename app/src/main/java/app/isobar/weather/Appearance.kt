package app.isobar.weather

import kotlin.math.roundToInt

enum class WindUnit(val label: String, val multiplier: Double) {
    MS("м/с",1.0), KMH("км/ч",3.6), MPH("ми/ч",2.236936), KT("уз",1.943844)
}

data class Units(
    val fahrenheit: Boolean=false, val wind: WindUnit=WindUnit.MS,
    val hpa: Boolean=false, val inches: Boolean=false, val miles: Boolean=false
) {
    val degrees get() = if(fahrenheit) "°F" else "°C"
    val pressureLabel get() = if(hpa) "гПа" else "мм рт. ст."
    val rainLabel get() = if(inches) "дюйм" else "мм"
    fun temp(c: Double?) = c?.let { if(fahrenheit) (it*1.8+32).roundToInt() else it.roundToInt() }
    fun speed(ms: Double?) = ms?.let { (it*wind.multiplier).roundToInt() }
    fun pressure(w: Weather) = if(hpa) w.pressureHpa?.roundToInt() else w.pressureMm
    fun pressureText(w: Weather) = pressure(w)?.let { "$it $pressureLabel" } ?: "—"
    fun windText(ms: Double?) = speed(ms)?.let { "$it ${wind.label}" } ?: "—"
    fun amount(mm: Double): String = when {
        !inches && mm>0 && mm<0.05 -> "<0,1"
        !inches -> String.format(ru,"%.1f",mm)
        mm>0 && mm<0.254 -> "<0,01"
        else -> String.format(ru,"%.2f",mm/25.4)
    }
    fun rainText(mm: Double?) = mm?.let { "${amount(it)} $rainLabel" } ?: "—"
    fun visibility(m: Int?) = when {
        m==null -> "—"
        miles -> String.format(ru,"%.1f ми",m/1609.344)
        m<1000 -> "$m м"
        else -> String.format(ru,"%.1f км",m/1000.0)
    }
    fun lines(metric: Metric,slot: Slot): Pair<Int?,Int?> = when(metric) {
        Metric.TEMP -> temp(slot.w.temp) to temp(slot.night)
        Metric.PRESSURE -> pressure(slot.w) to null
        Metric.WIND -> speed(slot.w.speed) to speed(slot.w.gust)
        Metric.HUMIDITY -> slot.w.humidity to null
        Metric.RAIN -> null to null
        Metric.CLOUDS -> slot.w.clouds to null
        Metric.UV -> slot.w.uv to null
        Metric.DEW -> temp(slot.w.dew) to null
        Metric.VISIBILITY -> slot.w.visibilityM?.let { (it / if(miles) 1609.344 else 1000.0).roundToInt() } to null
        Metric.SNOW -> slot.w.snowCm?.roundToInt() to null
        Metric.SOIL -> temp(slot.w.soil) to null
        Metric.MOON -> moonLight(slot.w.time).percent to null
        Metric.CHANCE -> slot.w.chance to null
        Metric.SNOWFALL -> slot.w.snowfall?.let { (it*10).roundToInt() } to null
        Metric.LIGHT -> slot.w.sun?.minutes to null
        Metric.CHANGE -> slot.variation?.let { (it*if(fahrenheit) 1.8 else 1.0).roundToInt() } to null
    }

    fun reading(metric:Metric,slot:Slot):String {
        val w=slot.w
        return when(metric) {
            Metric.TEMP -> temp(w.temp).deg() + if(slot.day) " / ${temp(slot.night).deg()}" else ""
            Metric.WIND -> "${speed(w.speed).number()} / ${speed(w.gust).number()} ${wind.label}"
            Metric.RAIN -> rainText(w.mm)+(w.chance?.let { if(slot.span>1) " / макс. $it%" else " / $it%" } ?: "")
            Metric.PRESSURE -> pressureText(w)
            Metric.VISIBILITY -> visibility(w.visibilityM)
            Metric.UV -> w.uv.number()
            Metric.LIGHT -> w.sun?.minutes?.let { "${it/60} ч ${it%60} мин" } ?: "—"
            Metric.CHANGE -> lines(metric,slot).first?.let { "$it $degrees" } ?: "—"
            Metric.SNOW -> w.snowCm?.let { String.format(ru,"%.1f см",it) } ?: "—"
            Metric.SNOWFALL -> w.snowfall?.let { "${it.fmt()} см" } ?: "—"
            Metric.DEW,Metric.SOIL -> lines(metric,slot).first.deg()
            else -> lines(metric,slot).first?.let { "$it%" } ?: "—"
        }
    }
}

val defaultRows = listOf(9,3,4,5,6,7)
fun parseRows(encoded: String?) = encoded.orEmpty().mapNotNull { it.digitToIntOrNull() }
    .takeIf { it.size==defaultRows.size && it.toSet()==defaultRows.toSet() } ?: defaultRows

data class Appearance(val palette: Int=0, val font: Int=13, val height: Int=0,
                      val stroke: Int=2, val units: Units=Units(),val theme:Int=0,
                      val accent:Int=-1,val line:Int=-1,val night:Int=-1,val gust:Int=-1,val icons:Int=0) {
    fun encode() = listOf(palette,font,height,stroke,units.wind.ordinal,
        units.fahrenheit,units.hpa,units.inches,units.miles,theme,accent,line,night,gust,icons).joinToString(":")

    companion object {
        fun decode(encoded: String?,large: Boolean=false): Appearance {
            val fallback=Appearance(font=if(large) 16 else 13)
            if(encoded==null) return fallback
            return runCatching {
                val v=encoded.split(':')
                fun color(i:Int)=v.getOrNull(i)?.toIntOrNull()?.takeIf { it in 0..5 } ?: -1
                Appearance(v[0].toInt().coerceIn(0,3),v[1].toInt().coerceIn(11,17),
                    v[2].toInt().coerceIn(-20,60),v[3].toInt().coerceIn(1,4),
                    Units(v[5].toBooleanStrict(),WindUnit.entries[v[4].toInt()],
                        v[6].toBooleanStrict(),v[7].toBooleanStrict(),v[8].toBooleanStrict()),
                    v.getOrNull(9)?.toIntOrNull()?.coerceIn(0,2) ?: 0,color(10),color(11),color(12),color(13),
                    v.getOrNull(14)?.toIntOrNull()?.coerceIn(0,2) ?: 0)
            }.getOrDefault(fallback)
        }
    }
}
