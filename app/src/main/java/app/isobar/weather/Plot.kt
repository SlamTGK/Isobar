package app.isobar.weather

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

val ru = Locale("ru")
fun Weather.format(pattern: String) = time.format(DateTimeFormatter.ofPattern(pattern, ru))
fun Int?.number() = this?.toString()?.replace("-", "−") ?: "—"
fun Int?.deg() = number() + if (this == null) "" else "°"
fun Int?.arrow() = if (this == null) "·" else "↓↙←↖↑↗→↘"[((this + 22) / 45) % 8].toString()
fun Int?.description() = when (this) {
    0 -> "Ясно"; 1 -> "Малооблачно"; 2 -> "Переменная облачность"; 3 -> "Пасмурно"
    45,48 -> "Туман"; in 51..57 -> "Морось"; in 61..67, in 80..82 -> "Дождь"
    in 71..77,85,86 -> "Снег"; in 95..99 -> "Гроза"; 100 -> "Осадки"; else -> "Нет данных"
}

data class Options(val mode: Mode = Mode.MIX, val step: Int = 0, val flags: Int = 63,
                   val style: Appearance=Appearance(), val order: List<Int> = defaultRows) {
    fun on(i: Int) = flags and (1 shl i) != 0
    fun label(i: Int) = if(i==4) "Ветер, ${style.units.wind.label}" else toggles[i]
    fun move(i: Int, delta: Int): Options {
        val target=i+delta
        if(i !in order.indices || target !in order.indices) return this
        return copy(order=order.toMutableList().apply { add(target,removeAt(i)) })
    }
}
val toggles = listOf("Сглаживание", "Значения на графике", "Осадки", "Значки погоды",
    "Ветер", "Влажность, %", "УФ-индекс", "Облачность, %", "Точки", "Вероятность, %",
    "Крупные цифры", "Подсветка выходных")

fun Modifier.verticalSwipe(down: (() -> Unit)?, up: (() -> Unit)? = null): Modifier {
    if(down==null && up==null) return this
    return pointerInput(down!=null,up!=null) {
        awaitEachGesture {
            val start=awaitFirstDown(requireUnconsumed=false)
            var action: (() -> Unit)?=null
            var sign=1
            do {
                val event=awaitPointerEvent()
                val p=event.changes.singleOrNull() ?: break
                val delta=p.position-start.position
                if(action==null) {
                    if(max(abs(delta.x),abs(delta.y))<=viewConfiguration.touchSlop) continue
                    if(abs(delta.x)>=abs(delta.y) || p.isConsumed) break
                    sign=if(delta.y>0) 1 else -1
                    action=(if(sign>0) down else up) ?: break
                }
                p.consume()
                if(!p.pressed && sign*delta.y>=48.dp.toPx()) action()
            } while(p.pressed)
        }
    }
}

fun DrawScope.symbol(w: Weather, center: Offset, width: Float, daily: Boolean = false,icons:Int=0,accent:Color=Color.White) {
    val code = w.code ?: return
    val s = width / 24f
    fun p(x: Float, y: Float) = center + Offset((x-12)*s, (y-12)*s)
    fun tint(normal:Long,pastel:Long)=when(icons) { 1 -> Color(pastel); 2 -> accent; else -> Color(normal) }
    val gold = tint(0xffffc663,0xffffa497)
    val cloud = tint(0xffa6c6e7,0xffac9edc)
    if (code < 3) {
        val origin = if (code == 0) center else p(9f,9f)
        if (!daily && (if(w.sun!=null) w.isNight() else w.time.hour !in 7..18)) {
            val moon = Path().apply {
                moveTo(0f,-8*s); cubicTo(-13*s,-6*s,-6*s,14*s,9*s,5*s)
                cubicTo(1*s,6*s,-2*s,-2*s,0f,-8*s)
            }
            translate(origin.x,origin.y) { drawPath(moon,tint(0xff99abfc,0xffe2a7cc)) }
        } else {
            drawCircle(gold,5*s,origin)
            repeat(8) {
                val u = Offset(cos(it*PI/4).toFloat(),sin(it*PI/4).toFloat())
                drawLine(gold, origin+u*(7*s), origin+u*(9*s),1.6f*s,StrokeCap.Round)
            }
        }
    }
    if (code > 0) {
        val y = if (code in 1..3) 15f else 12f
        drawCircle(cloud,5.7f*s,p(13f,y-2))
        drawRoundRect(cloud,p(3f,y-4),Size(19*s,8*s),CornerRadius(4*s))
        if (code >= 45) repeat(3) {
            val x = 7f+it*5
            when (code) {
                45,48 -> drawLine(cloud,p(5f,19f),p(20f,19f),s)
                in 71..77,85,86 -> drawCircle(cloud,1.4f*s,p(x,20f))
                else -> drawLine(if (code in 95..99) gold else tint(0xff409efa,0xff62babb),
                    p(x,18f),p(x-1,21f),1.6f*s,StrokeCap.Round)
            }
        }
    }
}

fun Options.plotRows(metric: Metric) = order.filter {
    when (it) {
        9 -> metric==Metric.RAIN || (on(9) && on(2))
        5 -> on(5) && metric!=Metric.HUMIDITY
        else -> on(it)
    }
}

@Composable
fun Plot(slots: List<Slot>, selected: Int, options: Options, metric: Metric, ink: Color, faint: Color,
         accent: Color, compact: Boolean, overlay: List<Slot?>, overlayColor: Color,
         refresh: (() -> Unit)?, features:Features, small:Boolean=false,
         zoom:((Int)->Unit)?=null,choose: (Int) -> Unit) {
    if (slots.isEmpty()) return
    val rows = if(small) emptyList() else options.plotRows(metric)
    val n = slots.size
    val double = options.mode in listOf(Mode.DOUBLE,Mode.SMALL,Mode.HALF)
    val temperature = metric==Metric.TEMP
    val bars = metric==Metric.RAIN
    val rain = !small && !bars && options.on(2) && slots.any { it.w.mm != 0.0 }
    val style=options.style
    val units=style.units
    val values = remember(slots,metric,units) { slots.map { units.lines(metric,it) } }
    val extra = remember(overlay,metric,units) { overlay.map { s -> s?.let { units.lines(metric,it) } ?: (null to null) } }
    val feels=remember(slots,temperature,units,features) {
        if(temperature && Feature.FEELS in features) slots.map { units.temp(it.w.feels) to units.temp(it.feelsNight) }
        else emptyList()
    }
    val numbers=remember(values,extra,feels) { (values+extra+feels).flatMap { listOfNotNull(it.first,it.second) } }
    val ticks=remember(slots) {
        val longPeriod=slots.none { it.day } && slots.sumOf { it.span }>24
        slots.map { slot ->
            val w=slot.w
            if(slot.day) w.format("EE").uppercase(ru) to w.format("d")
            else w.format("HH") to w.format(if(longPeriod) "d.MM" else ":mm")
        }
    }
    val nextChoose by rememberUpdatedState(choose)
    val nextZoom by rememberUpdatedState(zoom)
    val reduction = if(small) (if(metric in features.tall) 70 else 114) else
        (if (compact) 85 else if (bars) 63 else 38) - style.height
    val rowHeight = if(compact || bars) 30 else 33
    Canvas(Modifier.fillMaxWidth().height((275 - reduction + rows.size*rowHeight + if (rain) 60 else 0).dp)
        .verticalSwipe(refresh).pointerInput(n) {
            awaitEachGesture {
                val down = awaitFirstDown()
                fun select(x: Float) = nextChoose((x*n/size.width).toInt().coerceIn(0,n-1))
                var locked = false
                var scale=1f
                var pinch=false
                do {
                    val event=awaitPointerEvent()
                    if(event.changes.size>1 || pinch) {
                        pinch=true
                        scale*=event.calculateZoom()
                        event.changes.forEach { it.consume() }
                        if(event.changes.none { it.pressed }) {
                            if(scale>1.2f || scale<.82f) nextZoom?.invoke(if(scale>1) -1 else 1)
                            break
                        }
                        continue
                    }
                    val change = event.changes.first()
                    val distance = change.position-down.position
                    if (!locked && abs(distance.y)>viewConfiguration.touchSlop && abs(distance.y)>abs(distance.x)) break
                    if (abs(distance.x)>viewConfiguration.touchSlop) locked = true
                    if (locked) { change.consume(); select(change.position.x) }
                    else if (!change.pressed && !change.isConsumed) select(change.position.x)
                    if(!change.pressed) break
                } while (true)
            }
        }) {
        val d = density
        val cell = size.width/n
        fun cx(i: Int) = (i+.5f)*cell
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium",Typeface.NORMAL)
        }
        fun text(label: String, x: Float, y: Float, color: Color, sp: Float, width: Float = cell-2*d) {
            paint.color = color.toArgb()
            paint.textSize = sp*d
            if (paint.measureText(label)>width) paint.textSize *= width/paint.measureText(label)
            val half = paint.measureText(label)/2
            val tx = x.coerceIn(half,size.width-half)
            val ty = y-(paint.ascent()+paint.descent())/2
            if (y < (216-reduction)*d) {
                paint.style=Paint.Style.STROKE
                paint.strokeWidth=3*d
                paint.color=if(ink.luminance()>.5f) 0xff112338.toInt() else android.graphics.Color.WHITE
                drawContext.canvas.nativeCanvas.drawText(label,tx,ty,paint)
                paint.style=Paint.Style.FILL
                paint.color=color.toArgb()
            }
            drawContext.canvas.nativeCanvas.drawText(label,tx,ty,paint)
        }
        val top = 34*d
        val bottom = (190-reduction)*d
        val line = faint.copy(alpha=.16f)
        if(Feature.NIGHT in features) slots.forEachIndexed { i,s ->
            if(!s.day) repeat(s.span) { h ->
                if(s.w.copy(time=s.w.time.plusHours(h.toLong())).isNight())
                    drawRect(Color(0xff5268ba).copy(alpha=.18f),Offset((i+h.toFloat()/s.span)*cell,0f),Size(cell/s.span,size.height))
            }
        }
        if(options.on(11)) slots.forEachIndexed { i,s ->
            if(s.w.time.dayOfWeek.value>=6)
                drawRect(Color(0xffed995d).copy(alpha=.09f),Offset(i*cell,0f),Size(cell,size.height))
        }
        if (selected in slots.indices) drawRoundRect(accent.copy(alpha=.13f),
            Offset(selected*cell,0f),Size(cell,size.height),CornerRadius(9*d))
        for (i in 1 until n) {
            val midnight = slots[i].day != slots[i-1].day ||
                (!slots[i].day && slots[i].w.time.dayOfYear != slots[i-1].w.time.dayOfYear)
            drawLine(if (midnight) faint.copy(alpha=.5f) else line,Offset(i*cell,0f),Offset(i*cell,size.height),.6f*d)
        }
        val low = if(metric==Metric.WIND) 0 else numbers.minOrNull() ?: 0
        val high = numbers.maxOrNull() ?: 0
        fun y(v: Int) = if (high==low) (top+bottom)/2 else top+(bottom-top)*(high-v)/(high-low)
        repeat(4) {
            val yy = top+(bottom-top)*it/3
            drawLine(line,Offset(0f,yy),Offset(size.width,yy),.6f*d)
        }
        val freezing=units.temp(0.0)!!
        if (temperature && Feature.ZERO in features && freezing in low..high && numbers.isNotEmpty()) drawLine(faint, Offset(0f,y(freezing)),Offset(size.width,y(freezing)),d,
            pathEffect=PathEffect.dashPathEffect(floatArrayOf(4*d,5*d)))
        val palette=style.colors(ink.luminance()>.5f)
        val blue = palette.night
        val secondary = if(metric==Metric.WIND) palette.gust else blue
        fun series(points: List<Offset?>, color: Color, dashed: Boolean) {
            val path = Path()
            var prev: Offset? = null
            for (pt in points) {
                val a = prev
                if (pt != null) {
                    if (a == null) path.moveTo(pt.x,pt.y)
                    else if (options.on(0)) {
                        val m = (pt.x+a.x)/2
                        path.cubicTo(m,a.y,m,pt.y,pt.x,pt.y)
                    } else path.lineTo(pt.x,pt.y)
                    if (dashed && a==null) drawCircle(color,1.4f*d,pt)
                    if (!dashed && (options.on(8) || (pt.x/cell).toInt()==selected || a==null))
                        drawCircle(color,if ((pt.x/cell).toInt()==selected) 3.5f*d else 2*d,pt)
                }
                prev = pt
            }
            drawPath(path,color,style=Stroke(if(dashed) 1.5f*d else style.stroke*d,cap=StrokeCap.Round,join=StrokeJoin.Round,
                pathEffect=if(dashed) PathEffect.dashPathEffect(floatArrayOf(4*d,4*d)) else null))
        }
        fun curves(data: List<Pair<Int?,Int?>>, dashed: Boolean, tint:Color=overlayColor) {
            val single = mutableListOf<Offset?>()
            val nights = mutableListOf<Offset?>()
            val offset = when (options.mode) { Mode.DOUBLE -> 0f; Mode.SMALL -> .125f; else -> .25f }
            data.forEachIndexed { i, (main,other) ->
                val dayPair = temperature && slots[i].day
                val shift = if (dayPair) offset*cell else 0f
                single += main?.let { Offset(cx(i)-shift,y(it)) }
                if (dayPair || metric==Metric.WIND)
                    (if (double || !temperature) nights else single).add(other?.let { Offset(cx(i)+shift,y(it)) })
            }
            series(single,if(dashed) tint else accent,dashed)
            series(nights,if(dashed) tint.copy(alpha=.6f) else secondary,dashed)
        }
        if(!bars) {
            curves(values,false)
            if(feels.isNotEmpty()) curves(feels,true,palette.gust)
            if(extra.isNotEmpty()) curves(extra,true)
        }
        val rainSlots=if(bars) slots+overlay.filterNotNull() else slots
        val peak = rainSlots.rainPeak()
        val maxRain = max(if(bars) .1 else 1.0,peak ?: 0.0)
        val dry = bars && rainSlots.all { it.w.mm==0.0 }
        if (dry || (bars && peak==null) || (!bars && numbers.isEmpty())) {
            text(if(dry) "0 ${units.rainLabel}" else "Нет данных",size.width/2,(top+bottom)/2,
                faint,16f,size.width)
        }
        val rowTop = (220 - reduction + if (rain) 60 else 0)*d
        if (rain) drawLine(line,Offset(0f,rowTop-6*d),Offset(size.width,rowTop-6*d),d)
        rows.forEachIndexed { j,_ ->
            val yy = rowTop+j*rowHeight*d
            drawLine(line,Offset(0f,yy),Offset(size.width,yy),.6f*d)
        }
        slots.forEachIndexed { i, slot ->
            val w = slot.w
            val x = cx(i)
            val active = selected == i
            val color = if (active) accent else ink
            val font = style.font.toFloat()
            if (options.on(1)) {
                val (main,other)=values[i]
                val sign=if(metric==Metric.WIND) 1 else -1
                main?.let { text(it.number(), x,y(it)+sign*15*d,color,font) }
                other?.let { text(it.number(),x,y(it)-sign*15*d,secondary,font) }
                if (!bars && main==null && other==null && numbers.isNotEmpty())
                    text("—",x,bottom,faint,font)
            }
            if (rain || bars) {
                val mm = w.mm
                val baseline = if(bars) bottom else rowTop-6*d
                val h = ((mm ?: 0.0)/maxRain*(if(bars) bottom-top else 31*d)).toFloat()
                if (mm == null) text("—",x,baseline-10*d,faint,11f)
                else if (mm>0) {
                    val origin = Offset(x-cell*.33f,baseline-max(h,2*d))
                    val bar = Size(cell*.66f,max(h,2*d))
                    drawRoundRect(blue.copy(alpha=.25f+.0075f*(w.chance ?: 30)),origin,bar,CornerRadius(3*d))
                    if (w.chance == null) drawLine(ink,origin,origin+Offset(bar.width,bar.height),d)
                    if(!bars || options.on(1)) text(units.amount(mm),x,origin.y-10*d,blue,if(bars) font else 11f)
                } else if (bars) {
                    drawLine(blue,Offset(x-cell*.28f,baseline),Offset(x+cell*.28f,baseline),2*d)
                }
            }
            if(bars) overlay.getOrNull(i)?.w?.mm?.let {
                val yy=bottom-(it/maxRain*(bottom-top)).toFloat()
                drawLine(overlayColor,Offset(x-cell*.42f,yy),Offset(x+cell*.42f,yy),2*d,
                    pathEffect=PathEffect.dashPathEffect(floatArrayOf(3*d,2*d)))
            }
            rows.forEachIndexed { j, row ->
                val yy = rowTop+(j+.5f)*rowHeight*d
                when (row) {
                    3 -> symbol(w, Offset(x,yy), min(cell*.94f,26*d),slot.day,style.icons,palette.main)
                    4 -> {
                        text(w.direction.arrow(),x,yy-7*d,color,15f)
                        text(units.speed(w.speed).number(),x,yy+7*d,color,12f)
                    }
                    else -> {
                        val v = when(row) { 9 -> w.chance; 5 -> w.humidity; 6 -> w.uv; else -> w.clouds }
                        text(v.number()+if(row!=6 && v!=null && cell>29*d) "%" else "",x,yy,
                            if (row==9) blue else color,12f)
                    }
                }
            }
            val weekend = w.time.dayOfWeek.value >= 6
            text(ticks[i].first,x,size.height-34*d,
                if (active) accent else if (slot.day && weekend) Color(0xffe69361) else faint,12f)
            text(ticks[i].second,
                x,size.height-15*d,color,if(slot.day) 15f else 11f)
        }
    }
}
