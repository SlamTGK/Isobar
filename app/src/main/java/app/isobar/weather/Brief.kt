package app.isobar.weather

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.*

internal fun Forecast.brief(u:Units,tomorrow:Boolean=false,old:Forecast?=null,other:Forecast?=null):List<String> {
    val date=now.time.toLocalDate().plusDays(if(tomorrow) 1 else 0)
    val start=if(tomorrow) date.atStartOfDay(now.time.zone) else now.time.withMinute(0).withSecond(0).withNano(0)
    val midnight=date.plusDays(1).atStartOfDay(start.zone)
    val end=if(tomorrow) midnight else start.plusHours(24)
    val future=hours.filter { it.time>=start && it.time<end }
    fun at(t:java.time.ZonedDateTime)=byTime[t.toEpochSecond()]
    val clock=DateTimeFormatter.ofPattern("HH:mm")
    fun time(t:java.time.ZonedDateTime)=if(t.toLocalDate()==date) t.format(clock) else t.format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))
    fun maxDay(d:LocalDate)=byDate[d].orEmpty().filter { it.time.hour in 6..17 }.mapNotNull { it.temp }.maxOrNull()
    fun delta(d:Double)=abs(d*if(u.fahrenheit) 1.8 else 1.0).roundToInt()
    return buildList {
        val high=maxDay(date)
        val nightStart=date.atTime(18,0).atZone(start.zone)
        val nightEnd=date.plusDays(1).atTime(6,0).atZone(start.zone)
        val low=hours.filter { it.time>=maxOf(start,nightStart) && it.time<nightEnd }
            .mapNotNull { it.temp }.minOrNull()
        val label=if(tomorrow) "Завтра" else "Сегодня"
        val headline=listOfNotNull(high?.let { "днём до ${u.temp(it).deg()}" },low?.let { "ночью до ${u.temp(it).deg()}" })
        if(headline.isNotEmpty()) add("$label ${headline.joinToString(", ")}.")
        val prev=maxDay(date.minusDays(1))
        if(high!=null && prev!=null && delta(high-prev)>0) {
            val whenText=if(tomorrow) "сегодня" else "вчера"
            add("Днём на ${delta(high-prev)}° ${if(high>prev) "теплее" else "холоднее"}, чем $whenText.")
        }
        val wet=hours.filter { it.time>start && it.time<=end }
        val first=wet.indexOfFirst { (it.mm ?: 0.0)>=.1 }
        if(first>=0) {
            val spell=wet.drop(first).takeWhile { (it.mm ?: 0.0)>=.1 }
            val from=spell.first().time.minusHours(1)
            val until=spell.last().time
            val kind=when(spell.first().code) {
                in 71..77,85,86 -> "Снег"
                56,57,66,67 -> "Ледяные осадки"
                in 61..65,in 80..82 -> "Дождь"
                else -> "Осадки"
            }
            add("$kind с ${time(from)}"+(if((at(until.plusHours(1))?.mm ?: 1.0)<.1) " до ${time(until)}" else "")+
                " · ${u.rainText(spell.sumOf { it.mm!! })}.")
        } else if(wet.size==java.time.Duration.between(start,end).toHours().toInt() && wet.all { it.mm!=null })
            add(if(tomorrow) "Без заметных осадков." else "В ближайшие сутки без заметных осадков.")
        future.maxByOrNull { it.gust ?: -1.0 }?.let {
            if((it.gust ?: 0.0)>=8) add("Порывы до ${u.windText(it.gust)} в ${time(it.time)}.")
        }
        if(future.any { it.code in listOf(56,57,66,67) } || wet.any {
                (it.temp ?: 10.0) in -3.0..0.0 && (it.mm ?: 0.0)>=.1
            })
            add("Возможна гололедица.")
        val trend=pressureDelta(start.plusHours(6),6,u)
        if(trend!=null && abs(trend)>=2) add("За 6 ч давление ${if(trend>0) "вырастет" else "снизится"} на ${abs(trend)} ${u.pressureLabel}.")
        val change=future.firstOrNull { w ->
            val t=at(w.time.minusHours(3))?.temp
            t!=null && w.temp!=null && w.time>=start.plusHours(3) && abs(w.temp-t)>=5
        }
        if(change!=null) add("К ${time(change.time)} температура резко изменится за 3 часа.")
        val walk=future.windowed(2).filter { pair ->
            pair.first().time>=now.time && pair.first().time.plusHours(1)==pair.last().time && pair.all { w ->
                val rain=at(w.time.plusHours(1))
                w.time.hour in 8..19 && !w.isNight() && (rain?.mm ?: 1.0)<.1 && (rain?.chance ?: 0)<40 &&
                    (rain?.code ?: 0)<45 &&
                    (w.speed ?: 20.0)<8 && (w.gust ?: w.speed ?: 20.0)<12 && (w.feels ?: w.temp ?: -99.0) in -15.0..30.0 &&
                    (w.code ?: 99)<45 && (w.uv ?: 0)<6
            }
        }.minByOrNull { pair -> pair.sumOf { abs((it.feels ?: it.temp ?: 0.0)-20)+(it.speed ?: 0.0) } }
        if(walk!=null) add("Для прогулки: ${time(walk.first().time)}–${walk.last().time.plusHours(1).format(clock)}.")
        fun difference(b:Forecast?,label:String) {
            val peak=future.mapNotNull { w ->
                val t=b?.byTime?.get(w.time.toEpochSecond())?.temp ?: return@mapNotNull null
                w.temp?.let { (it-t) to w }
            }.maxByOrNull { abs(it.first) } ?: return
            if(abs(peak.first)>=1) add("$label: к ${time(peak.second.time)} на ${delta(peak.first)}° ${if(peak.first>0) "теплее" else "холоднее"}.")
        }
        difference(old,"Относительно прошлого прогноза")
        difference(other,"По сравнению с наложенной моделью")
        if(isEmpty()) add("Недостаточно данных для сводки.")
    }
}

@Composable
fun BriefCard(data:Forecast,units:Units,old:Forecast?,other:Forecast?) {
    var more by remember { mutableStateOf(false) }
    val lines=remember(data,units,old,other) { data.brief(units,old=old,other=other) }
    Surface(shape=RoundedCornerShape(20.dp),modifier=Modifier.fillMaxWidth().clickable { more=!more }) {
        Column(Modifier.padding(horizontal=16.dp,vertical=10.dp)) {
            Text("Ближайшие сутки  ${if(more) "▴" else "▾"}",fontWeight=FontWeight.SemiBold,
                color=MaterialTheme.colorScheme.primary,fontSize=14.sp)
            Text(if(more) lines.joinToString("\n") else lines.first(),fontSize=14.sp,lineHeight=20.sp)
        }
    }
}
