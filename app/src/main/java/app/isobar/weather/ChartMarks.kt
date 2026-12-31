package app.isobar.weather

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.*
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal enum class Mark(val label:String,val risk:Risk?,val light:Long,val dark:Long) {
    ICE("Риск гололёда",Risk.ICE,0xff7735ae,0xffd8a1ff),
    STORM("Гроза",Risk.STORM,0xffbd2837,0xffff797d),
    WIND("Ветер или порывы",Risk.WIND,0xffa34b00,0xffffac54),
    COLD("Мороз",Risk.COLD,0xff1261b3,0xff75c4ff),
    SPREAD("Разброс моделей",null,0xff937000,0xffffd95a);

    fun tint(isDark:Boolean)=Color(if(isDark) dark else light)
}

internal data class Thaw(val start:ZonedDateTime,val end:ZonedDateTime)

// Use the underlying hourly series, never the rounded extrema or the smoothed curve.
internal fun Forecast.thaws():List<Thaw> = buildList {
    var frozen=false
    var start:ZonedDateTime?=null
    var last:ZonedDateTime?=null
    for(w in hours) {
        if(last?.plusHours(1)!=w.time || w.temp==null) {
            frozen=false
            start=null
        }
        last=w.time
        val t=w.temp ?: continue
        if(t<0) {
            val from=start
            if(from!=null && w.time<=from.plusHours(24)) add(Thaw(from,w.time))
            frozen=true
            start=null
        } else if(t>0 && frozen) {
            start=w.time
            frozen=false
        }
    }
}

internal data class ChartMarks(val hits:Map<Mark,Weather>,val spread:Band?,val thaws:List<Thaw>) {
    val wide=spread?.main?.wide==true || spread?.night?.wide==true
    val symbols=if(wide) hits.keys.toList()+Mark.SPREAD else hits.keys.toList()
    val active get()=symbols.isNotEmpty() || thaws.isNotEmpty()
}

internal fun Forecast.chartMarks(slots:List<Slot>,rules:Rules,features:Features,bands:List<Band>):List<ChartMarks> {
    val spells=if(Feature.REFREEZE in features) thaws() else emptyList()
    return slots.mapIndexed { i,slot ->
        val instant=slot.w===now
        val t=slot.w.time
        val start=when {
            slot.day -> t.toLocalDate().atStartOfDay(t.zone)
            instant -> t.withMinute(0).withSecond(0).withNano(0)
            else -> t
        }
        val end=start.plusHours(slot.span.toLong())
        val hits=linkedMapOf<Mark,Weather>()
        if(Feature.HAZARDS in features) {
            val samples=if(instant) listOf(now) else (0 until slot.span).mapNotNull {
                byTime[start.toEpochSecond()+3600L*it]
            }
            for(mark in Mark.entries) {
                val risk=mark.risk ?: continue
                val peak=samples.mapNotNull { w -> riskValue(risk,w,rules)?.let { w to it } }
                    .maxByOrNull { if(risk==Risk.COLD) -it.second else it.second }
                if(peak!=null) hits[mark]=peak.first
            }
        }
        val spread=bands.getOrNull(i)?.takeIf { Feature.DISAGREEMENT in features }
        ChartMarks(hits,spread,spells.filter { it.start<end && it.end>=start })
    }
}

internal fun DrawScope.drawMark(mark:Mark,point:Offset,width:Float,dark:Boolean) {
    val tint=mark.tint(dark)
    val u=width/10
    fun p(x:Int,y:Int)=point+Offset(x*u,y*u)
    fun line(x:Int,y:Int,a:Int,b:Int)=drawLine(tint,p(x,y),p(a,b),1.6f*u,StrokeCap.Round)
    fun polygon(points:List<Offset>) {
        val path=Path()
        points.forEachIndexed { i,v -> if(i==0) path.moveTo(v.x,v.y) else path.lineTo(v.x,v.y) }
        path.close()
        drawPath(path,tint)
    }
    when(mark) {
        Mark.COLD -> { line(0,-5,0,5); line(-4,-2,4,2); line(-4,2,4,-2) }
        Mark.WIND -> { line(-4,-2,3,-2); line(-3,2,4,2); line(3,-2,1,-4); line(4,2,2,4) }
        Mark.ICE -> polygon(listOf(p(0,-5),p(5,4),p(-5,4)))
        Mark.STORM -> polygon(listOf(p(2,-6),p(-4,1),p(-1,1),p(-2,6),p(4,-1),p(1,-1)))
        Mark.SPREAD -> polygon(listOf(p(0,-5),p(5,0),p(0,5),p(-5,0)))
    }
}

@Composable
internal fun MarkLegend(slot:Slot,marks:ChartMarks,units:Units,dark:Boolean) {
    var details by remember { mutableStateOf(false) }
    val colors=MaterialTheme.colorScheme
    val text=buildList {
        marks.hits.forEach { (mark,w) ->
            val label=when(mark) {
                Mark.COLD -> "Мин. ${units.temp(w.temp).deg()}"
                Mark.WIND -> if((w.gust ?: -1.0)>(w.speed ?: -1.0)) "Порывы ${units.windText(w.gust)}"
                    else "Ветер ${units.windText(w.speed)}"
                else -> mark.label
            }
            add(mark to "$label · ${w.format("HH:mm")}")
        }
        marks.spread?.takeIf { marks.wide }?.let { b ->
            val values=listOfNotNull(b.main?.takeIf { it.wide }?.let { (if(slot.day) "день " else "")+it.label() },
                b.night?.takeIf { it.wide }?.let { "ночь ${it.label()}" })
            add(Mark.SPREAD to "Разброс моделей · ${values.joinToString(", ")}")
        }
        val clock=DateTimeFormatter.ofPattern("dd.MM HH:mm")
        marks.thaws.forEach {
            add(null to "Оттепель ${it.start.format(clock)} → мороз ${it.end.format(clock)}")
        }
    }
    Row(Modifier.fillMaxWidth().clickable { details=true }.padding(horizontal=8.dp,vertical=2.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
        marks.symbols.forEach { mark -> Canvas(Modifier.size(12.dp)) { drawMark(mark,center,size.width,dark) } }
        val summary=text.firstOrNull()?.second ?: when {
            marks.spread!=null && marks.spread.main==null && marks.spread.night==null -> "Разброс · нужно два прогноза"
            else -> "Метки · выберите выделенный столбец"
        }
        Text(summary,Modifier.weight(1f),fontSize=12.sp,lineHeight=16.sp,maxLines=1,
            overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,color=colors.onSurface)
        Text(if(text.size>1) "+${text.size-1}  ›" else "›",color=colors.primary,fontSize=14.sp,lineHeight=16.sp)
    }
    if(details) AlertDialog({details=false},containerColor=colors.surface,title={Text(slot.w.format(if(slot.day) "d MMMM" else "d MMMM · HH:mm"))},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(text.isEmpty()) Text("Для этого столбца отметок нет.")
            text.forEach { (mark,label) -> Text(label,color=mark?.tint(dark) ?: colors.onSurface) }
            HorizontalDivider()
            Mark.entries.forEach { mark ->
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Canvas(Modifier.size(15.dp)) { drawMark(mark,center,size.width,dark) }
                    Text(when(mark) {
                        Mark.COLD -> "Заморозки и мороз"
                        Mark.SPREAD -> "Разброс больше 5 °C (в скобках число моделей)"
                        else -> mark.label
                    },fontSize=14.sp)
                }
            }
            Text("Полоса от оранжевого к голубому — оттепель с возвратом мороза. Риск гололёда отмечается по ледяным осадкам. Состояние дороги неизвестно.",fontSize=13.sp)
            Text("Метки учитывают прогноз на графике и пороги из колокольчика. Уведомления рассчитываются по основной модели на ближайшие сутки.",fontSize=13.sp)
        }},confirmButton={TextButton({details=false}) { Text("Закрыть") }})
}
