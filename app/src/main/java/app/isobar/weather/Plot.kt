package app.isobar.weather

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

val ru = Locale("ru")
private val weatherFormats=java.util.concurrent.ConcurrentHashMap<String,DateTimeFormatter>()
fun Weather.format(pattern: String) = time.format(weatherFormats.computeIfAbsent(pattern) { DateTimeFormatter.ofPattern(it,ru) })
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

fun DrawScope.symbol(w: Weather, center: Offset, width: Float, daily: Boolean = false,icons:Int=0,
                     accent:Color=Color.White,fog:Boolean=w.code.isFog()) {
    val code = w.code ?: if(fog) 45 else return
    val s = width / 24f
    fun p(x: Float, y: Float) = center + Offset((x-12)*s, (y-12)*s)
    fun tint(normal:Long,pastel:Long)=when(icons) { 1 -> Color(pastel); 2 -> accent; else -> Color(normal) }
    val gold = tint(0xffffc663,0xffffa497)
    val cloud = tint(0xffa6c6e7,0xffac9edc)
    if(fog) {
        if(!code.isFog()) symbol(w,p(12f,9f),width*.76f,daily,icons,accent,false)
        val y=if(code.isFog()) 6f else 19f
        val gap=if(code.isFog()) 6f else 3.5f
        repeat(if(code.isFog()) 3 else 2) { i ->
            val x=if(i==1) 6f else 3f
            drawLine(cloud,p(x,y+i*gap),p(x+15,y+i*gap),s*if(code.isFog()) 2.6f else 1.7f,StrokeCap.Round)
        }
        return
    }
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

internal data class LayerLine(val layer:GraphLayer,val color:Color,val points:List<Float?>)

// Only the colour and position change when the cursor moves across a chart.
private class PlotText {
    val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign=Paint.Align.CENTER
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    private data class Key(val label:String,val size:Float,val width:Float)
    data class Metrics(val size:Float,val half:Float,val baseline:Float)
    private val measurements=mutableMapOf<Key,Metrics>()
    fun measure(label:String,size:Float,width:Float)=measurements.getOrPut(Key(label,size,width)) {
        paint.textSize=size
        var measured=paint.measureText(label)
        if(measured>width) {
            paint.textSize=size*width.coerceAtLeast(0f)/measured
            measured=paint.measureText(label)
        }
        Metrics(paint.textSize,measured/2,(paint.ascent()+paint.descent())/2)
    }
}

private val heatLevels=intArrayOf(-40,-30,-15,0,10,20,30,40)
private val heatColors=longArrayOf(0xffb675ff,0xff687aff,0xff40aeff,0xff38d9e5,0xff57d993,0xffffda56,0xffff9238,0xfffa4949)

private fun heat(value:Float,fahrenheit:Boolean,dark:Boolean):Color {
    val c=if(fahrenheit) (value-32)/1.8f else value
    val i=heatLevels.indexOfLast { it<=c }.coerceIn(0,6)
    val fraction=((c-heatLevels[i])/(heatLevels[i+1]-heatLevels[i])).coerceIn(0f,1f)
    val result=lerp(Color(heatColors[i]),Color(heatColors[i+1]),fraction)
    return if(dark) result else lerp(result,Color.Black,.3f)
}

@Composable
internal fun Plot(slots: List<Slot>, cursor:State<Int>, options: Options, metric: Metric, ink: Color, faint: Color,
         accent: Color, compact: Boolean, overlay: List<Slot?>, overlayColor: Color,
         refresh: (() -> Unit)?, features:Features, hourly:Boolean, small:Boolean=false,
         band:List<Band> = emptyList(),sources:List<ThermalSource> = emptyList(),
         layers:List<LayerLine> = emptyList(),
         previous:List<Slot?> = emptyList(),marks:List<ChartMarks> = emptyList(),
          present:Int=-1,openDay:((Int)->Unit)?=null,
         zoom:((Int)->Unit)?=null,choose: (Int) -> Unit) {
    if (slots.isEmpty()) return
    val rows = remember(small,options,metric) { if(small) emptyList() else options.plotRows(metric) }
    val n = slots.size
    val double = options.mode in listOf(Mode.DOUBLE,Mode.SMALL,Mode.HALF)
    val temperature = metric==Metric.TEMP
    val bars = metric==Metric.RAIN
    val rain = !small && !bars && options.on(2) && slots.any { it.w.mm != 0.0 }
    val style=options.style
    val units=style.units
    val dark=ink.luminance()>.5f
    val palette=remember(style,dark) { style.colors(dark) }
    val amounts=if(rain || bars) remember(slots,units) {
        slots.map { slot -> slot.w.mm?.takeIf { it>0 }?.let(units::amount).orEmpty() }
    } else emptyList()
    val values = remember(slots,metric,units) { slots.map { units.lines(metric,it) } }
    val extra = remember(overlay,metric,units) { overlay.map { s -> s?.let { units.lines(metric,it) } ?: (null to null) } }
    val old=remember(previous,units) { previous.map { it?.let { s -> units.lines(Metric.TEMP,s) } ?: (null to null) } }
    val feels=remember(slots,temperature,units,features) {
        if(temperature && Feature.FEELS in features) slots.map { units.temp(it.w.feels) to units.temp(it.feelsNight) }
        else emptyList()
    }
    val ranges=if(temperature) band else emptyList()
    val freezing=units.temp(0.0)!!
    val spells=remember(marks) {
        marks.flatMap { it.thaws }.distinct().map { spell ->
            marks.indexOfFirst { spell in it.thaws }..marks.indexOfLast { spell in it.thaws }
        }.distinct()
    }
    val numbers=remember(values,extra,feels,ranges,old,spells,freezing) {
        val samples=(values+extra+feels+old).flatMap { listOfNotNull(it.first,it.second) }+
            ranges.flatMap { listOfNotNull(it.main?.low,it.main?.high,it.night?.low,it.night?.high) }
        if(spells.isNotEmpty() && samples.isNotEmpty()) samples+freezing else samples
    }
    val low = if(metric in listOf(Metric.WIND,Metric.CHANCE,Metric.CHANGE,Metric.SNOWFALL)) 0 else numbers.minOrNull() ?: 0
    val high = if(metric==Metric.CHANCE) 100 else numbers.maxOrNull() ?: 0
    val extremes=remember(values) {
        val primary=values.flatMap { listOfNotNull(it.first,it.second) }
        primary.minOrNull() to primary.maxOrNull()
    }
    val thermal=if(temperature && Feature.THERMAL in features) remember(low,high,units.fahrenheit,dark) {
        (0..64).map { heat(high-(high-low)*it/64f,units.fahrenheit,dark) }
    } else null
    val light=if(hourly && (Feature.NIGHT in features || Feature.SUN_ROW in features))
        remember(slots) { slots.map { it.lightSections() } } else emptyList()
    val grouped=if(temperature && Feature.GROUP_TEMP in features) remember(slots,values) {
        TemperatureLabels(slots,values.map { it.first }) to TemperatureLabels(slots,values.map { it.second })
    } else null
    val dailyAxis=slots.any { it.day }
    val shortHours=!dailyAxis && slots.sumOf { it.span }<=24
    val ticks=remember(slots) {
        slots.map { slot ->
            val w=slot.w
            if(slot.day) w.format("EE").uppercase(ru) to w.format("d")
            else (if(shortHours) "" else if(dailyAxis) "ч" else w.format("d.MM")) to slot.hourTick()
        }
    }
    val nextChoose by rememberUpdatedState(choose)
    val nextZoom by rememberUpdatedState(zoom)
    val nextDay by rememberUpdatedState(openDay)
    val view=LocalView.current
    val haptic=Feature.TICKS in features
    val lens=Feature.LENS in features
    val enlarged=remember(slots,lens) { mutableIntStateOf(-1) }
    val markRows=marks.maxOfOrNull { (it.symbols.size+1)/2 } ?: 0
    val markHeight=if(markRows>0) 4+markRows*11 else 0
    // Make room for the legends without shrinking an already compact graph.
    val legends=listOf(layers,ranges,old,marks).count { it.isNotEmpty() }
    val reduction = if(small) (if(metric in features.tall) 70 else 114) else
        (if (compact) 85 else if (bars) 63 else 38+min(legends,3)*14) - style.height
    val rowHeight = if(compact || bars || legends>0) 30 else 33
    val axisSaving=when {
        shortHours -> 12
        dailyAxis -> 5
        else -> 0
    }
    val plotModifier=Modifier.fillMaxWidth().height((275 - reduction - axisSaving + markHeight + rows.size*rowHeight + if (rain) 60 else 0).dp)
        .graphicsLayer()
        .verticalSwipe(refresh).pointerInput(slots,openDay!=null,haptic,lens) {
            var lastTap=-1
            var lastUp=0L
            awaitEachGesture {
                val down = awaitFirstDown()
                fun column(x: Float) = (x*n/size.width).toInt().coerceIn(0,n-1)
                val tapped=lastTap
                lastTap=-1
                var locked = false
                var lastColumn=-1
                var finger=column(down.position.x)
                fun move(i:Int) {
                    if(i==lastColumn) return
                    if(haptic && i!=finger) view.performHapticFeedback(
                        if(Build.VERSION.SDK_INT>=34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
                        else HapticFeedbackConstants.CLOCK_TICK)
                    finger=i
                    lastColumn=i
                    nextChoose(i)
                }
                var scale=1f
                var pinch=false
                var remaining=viewConfiguration.longPressTimeoutMillis
                try {
                    while(true) {
                        val event=if(lens && !locked && !pinch) withTimeoutOrNull(remaining) { awaitPointerEvent() }
                            else awaitPointerEvent()
                        if(event==null) {
                            locked=true
                            enlarged.intValue=finger
                            move(finger)
                            continue
                        }
                        if(event.changes.size>1 || pinch) {
                            enlarged.intValue=-1
                            pinch=true
                            scale*=event.calculateZoom()
                            event.changes.forEach { it.consume() }
                            if(event.changes.none { it.pressed }) {
                                if(scale>1.2f || scale<.82f) nextZoom?.invoke(if(scale>1) -1 else 1)
                                break
                            }
                            continue
                        }
                        val change=event.changes.first()
                        remaining=viewConfiguration.longPressTimeoutMillis-(change.uptimeMillis-down.uptimeMillis)
                        val distance=change.position-down.position
                        if(!locked && change.isConsumed) break
                        if(!locked && abs(distance.y)>viewConfiguration.touchSlop && abs(distance.y)>abs(distance.x)) break
                        if(abs(distance.x)>viewConfiguration.touchSlop) locked=true
                        if(locked) {
                            change.consume()
                            val i=column(change.position.x)
                            if(enlarged.intValue>=0) enlarged.intValue=i
                            move(i)
                        } else if(!change.pressed) {
                            val i=column(change.position.x)
                            val delay=down.uptimeMillis-lastUp
                            val quick=change.uptimeMillis-down.uptimeMillis<viewConfiguration.longPressTimeoutMillis
                            if(quick && nextDay!=null && slots[i].day && i==tapped &&
                                delay in viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis) {
                                nextDay?.invoke(i)
                            } else {
                                nextChoose(i)
                                // The summary above can resize after a tap. Match by day, not local Y.
                                if(quick) { lastTap=i; lastUp=change.uptimeMillis }
                            }
                        }
                        if(!change.pressed) break
                    }
                } finally { enlarged.intValue=-1 }
            }
        }
    Spacer(plotModifier.drawWithCache {
        val d = density
        val cell = size.width/n
        fun cx(i: Int) = (i+.5f)*cell
        val labels=PlotText()
        val paint=labels.paint
        fun DrawScope.text(label: String, x: Float, y: Float, color: Color, sp: Float, width: Float = cell-2*d) {
            val metrics=labels.measure(label,sp*d,width)
            paint.color = color.toArgb()
            paint.textSize = metrics.size
            val half = metrics.half.coerceAtMost(size.width/2)
            val tx = x.coerceIn(half,size.width-half)
            val ty = y-metrics.baseline
            if (y < (216-reduction)*d) {
                paint.style=Paint.Style.STROKE
                paint.strokeWidth=3*d
                paint.color=if(dark) 0xff112338.toInt() else android.graphics.Color.WHITE
                drawContext.canvas.nativeCanvas.drawText(label,tx,ty,paint)
                paint.style=Paint.Style.FILL
                paint.color=color.toArgb()
            }
            drawContext.canvas.nativeCanvas.drawText(label,tx,ty,paint)
        }
        val top = 34*d
        val bottom = (190-reduction)*d
        val clear=Feature.CLEAR in features
        val line = faint.copy(alpha=if(clear) .09f else .16f)
        val fadeEnd=(top+bottom)/2
        fun fadeIn(color:Color)=Brush.verticalGradient(listOf(color.copy(alpha=0f),color),endY=fadeEnd)
        val highlight=fadeIn(accent.copy(alpha=.13f))
        fun y(v: Int) = if (high==low) (top+bottom)/2 else top+(bottom-top)*(high-v)/(high-low)
        val blue = palette.night
        val secondary = if(metric==Metric.WIND) palette.gust else blue
        val (minValue,maxValue)=extremes
        val rainSlots=if(bars) slots+overlay.filterNotNull() else slots
        val peak = rainSlots.rainPeak()
        val maxRain = max(if(bars) .1 else 1.0,peak ?: 0.0)
        val rowTop = (220 - reduction + if (rain) 60 else 0)*d
        val dots=List(n) { mutableListOf<Pair<Offset,Color>>() }
        val layerDots=List(n) { mutableListOf<Pair<Offset,Color>>() }
        // Store drawing commands, not a screen-sized bitmap. Cursor reads belong
        // exclusively to the foreground, so moving it cannot invalidate the paths.
        val background=obtainGraphicsLayer()
        background.record {
        dots.forEach { it.clear() }
        layerDots.forEach { it.clear() }
        if(hourly && Feature.NIGHT in features) {
            val night=fadeIn(Color(0xff5268ba).copy(alpha=.18f))
            slots.indices.forEach { i -> light[i].forEach { section ->
                if(!section.daylight) drawRect(night,
                    Offset((i+section.start)*cell,0f),Size((section.end-section.start)*cell,size.height))
            } }
        }
        if(options.on(11)) {
            val weekend=fadeIn(Color(0xffed995d).copy(alpha=.09f))
            slots.forEachIndexed { i,s ->
                if(s.w.time.dayOfWeek.value>=6)
                    drawRect(weekend,Offset(i*cell,0f),Size(cell,size.height))
            }
        }
        val columnGrid=fadeIn(line)
        val dateGrid=fadeIn(faint.copy(alpha=.5f))
        for (i in 1 until n) {
            val midnight = slots[i].day != slots[i-1].day ||
                (!slots[i].day && slots[i].w.time.dayOfYear != slots[i-1].w.time.dayOfYear)
            val monday=clear && slots[i].day && slots[i].w.time.dayOfWeek.value==1
            drawLine(if (midnight || monday) dateGrid else columnGrid,Offset(i*cell,0f),Offset(i*cell,size.height),if(monday) d else .6f*d)
        }
        repeat(4) {
            val yy = top+(bottom-top)*it/3
            drawLine(line,Offset(0f,yy),Offset(size.width,yy),.6f*d)
        }
        if(numbers.isNotEmpty()) spells.forEach { span ->
            val yy=y(freezing)
            val left=Offset(span.first*cell,yy)
            val right=Offset((span.last+1)*cell,yy)
            val gradient=Brush.horizontalGradient(listOf(Color(0xffffaf45),Color(0xff42bfff)),left.x,right.x)
            drawRect(gradient,Offset(left.x,top),Size(right.x-left.x,bottom-top),alpha=.12f)
            drawLine(gradient,left,right,5*d,alpha=.68f)
        }
        if (temperature && Feature.ZERO in features && freezing in low..high && numbers.isNotEmpty()) drawLine(faint, Offset(0f,y(freezing)),Offset(size.width,y(freezing)),d,
            pathEffect=PathEffect.dashPathEffect(floatArrayOf(4*d,5*d)))
        val thermalBrush=thermal?.let { Brush.verticalGradient(it,top,bottom) }
        fun Path.connect(a:Offset,b:Offset) {
            val mid=(a.x+b.x)/2
            if(options.on(0)) cubicTo(mid,a.y,mid,b.y,b.x,b.y) else lineTo(b.x,b.y)
        }
        fun area(a:Offset,b:Offset,c:Offset,e:Offset,brush:Brush) {
            val p=Path()
            p.moveTo(a.x,a.y)
            p.connect(a,b)
            p.lineTo(c.x,c.y)
            p.connect(c,e)
            p.close()
            drawPath(p,brush)
        }
        val offset = when (options.mode) { Mode.DOUBLE -> 0f; Mode.SMALL -> .125f; else -> .25f }
        fun envelope(nights:Boolean) {
            var prev:Pair<Offset,Offset>?=null
            val brush=SolidColor(accent.copy(alpha=.19f))
            fun add(x:Float,r:Spread?) {
                val point=r?.let { Offset(x,y(it.high)) to Offset(x,y(it.low)) }
                val a=prev
                if(a!=null && point!=null) area(a.first,point.first,point.second,a.second,brush)
                if(point!=null) drawLine(accent.copy(alpha=.27f),point.first,point.second,d)
                prev=point
            }
            ranges.forEachIndexed { i,r ->
                val shift=if(slots[i].day) offset*cell else 0f
                if(!nights) add(cx(i)-shift,r.main)
                if(slots[i].day && (!double || nights)) add(cx(i)+shift,r.night)
            }
        }
        envelope(false)
        if(double) envelope(true)
        val shade=Brush.verticalGradient(listOf(accent.copy(alpha=.19f),Color.Transparent),top,bottom)
        fun series(points: List<Offset?>, color: Color, dashed: Boolean,history:Boolean) {
            if(points.isEmpty()) return
            val path = Path()
            var prev: Offset? = null
            for (pt in points) {
                val a = prev
                if (pt != null) {
                    if (a == null) path.moveTo(pt.x,pt.y)
                    else {
                        path.connect(a,pt)
                        if(temperature && !dashed && Feature.SHADE in features)
                            area(a,pt,Offset(pt.x,bottom),Offset(a.x,bottom),shade)
                        if(temperature && !dashed && Feature.CROSS in features && freezing in low..high) {
                            val z=y(freezing)
                            if((a.y>z)!=(pt.y>z)) {
                                val ratio=(z-a.y)/(pt.y-a.y)
                                val t=if(options.on(0)) .5f-sin(asin((1-2*ratio).coerceIn(-1f,1f))/3) else ratio
                                val x=if(options.on(0)) t*(1.5f-1.5f*t+t*t) else t
                                drawCircle(ink,3*d,Offset(a.x+x*(pt.x-a.x),z))
                            }
                        }
                    }
                    if(!dashed) dots[(pt.x/cell).toInt().coerceIn(0,n-1)].add(pt to color)
                    if (dashed && a==null) drawCircle(color,1.4f*d,pt)
                    if (!dashed && (options.on(8) || a==null)) drawCircle(color,2*d,pt)
                }
                prev = pt
            }
            val brush=if(!dashed && thermalBrush!=null) thermalBrush else SolidColor(color)
            drawPath(path,brush,style=Stroke(if(dashed) 1.5f*d else style.stroke*d,cap=StrokeCap.Round,join=StrokeJoin.Round,
                pathEffect=when {
                    history -> PathEffect.dashPathEffect(floatArrayOf(d,3*d))
                    dashed -> PathEffect.dashPathEffect(floatArrayOf(4*d,4*d))
                    else -> null
                }))
        }
        fun curves(data: List<Pair<Int?,Int?>>, dashed: Boolean, tint:Color=overlayColor,history:Boolean=false) {
            val single = mutableListOf<Offset?>()
            val nights = mutableListOf<Offset?>()
            data.forEachIndexed { i, (main,other) ->
                val dayPair = temperature && slots[i].day
                val shift = if (dayPair) offset*cell else 0f
                single += main?.let { Offset(cx(i)-shift,y(it)) }
                if (dayPair || metric==Metric.WIND)
                    (if (double || !temperature) nights else single).add(other?.let { Offset(cx(i)+shift,y(it)) })
            }
            series(single,if(dashed) tint else accent,dashed,history)
            series(nights,if(dashed) tint.copy(alpha=tint.alpha*.8f) else secondary,dashed,history)
        }
        layers.forEach { layer ->
            val path=Path()
            val muted=layer.color.copy(alpha=if(dark) .54f else .61f)
            var last:Offset?=null
            layer.points.forEachIndexed { i,fraction ->
                val pt=fraction?.let { Offset(cx(i),bottom-(.06f+.88f*it)*(bottom-top)) }
                val prev=last
                if(pt!=null) {
                    if(prev==null) path.moveTo(pt.x,pt.y) else path.connect(prev,pt)
                    layerDots[i].add(pt to layer.color)
                    if(prev==null || layer.points.getOrNull(i+1)==null) drawCircle(muted,1.4f*d,pt)
                }
                last=pt
            }
            drawPath(path,muted,style=Stroke(min(1.3f,style.stroke.toFloat())*d,cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
        if(!bars) {
            if(old.isNotEmpty()) curves(old,true,ink.copy(alpha=.54f),history=true)
            curves(values,false)
            if(feels.isNotEmpty()) curves(feels,true,palette.gust)
            if(extra.isNotEmpty()) curves(extra,true)
        }
        val dry = bars && rainSlots.all { it.w.mm==0.0 }
        if (dry || (bars && peak==null) || (!bars && numbers.isEmpty())) {
            text(if(dry) "0 ${units.rainLabel}" else "Нет данных",size.width/2,(top+bottom)/2,
                faint,16f,size.width)
        }
        if (rain) drawLine(line,Offset(0f,rowTop-6*d),Offset(size.width,rowTop-6*d),d)
        rows.forEachIndexed { j,_ ->
            val yy = rowTop+j*rowHeight*d
            drawLine(line,Offset(0f,yy),Offset(size.width,yy),.6f*d)
        }
        if(dailyAxis) {
            val dividerY=size.height-44*d
            drawLine(line,Offset(0f,dividerY),Offset(size.width,dividerY),.6f*d)
        }
        val firstMarkY=rowTop+(rows.size*rowHeight+if(dailyAxis) 11 else 6)*d
        val iconRow=rows.indexOf(3)
        slots.forEachIndexed { i,slot ->
            val x=cx(i)
            if(iconRow>=0) symbol(slot.w,Offset(x,rowTop+(iconRow+.5f)*rowHeight*d),
                min(cell*.94f,26*d),slot.day,style.icons,palette.main,slot.fog)
            marks.getOrNull(i)?.symbols?.let { symbols ->
                val width=min(9*d,cell*.38f)
                symbols.forEachIndexed { j,mark ->
                    val pair=j%2==1 || j<symbols.lastIndex
                    val xx=if(!pair) x else x+(if(j%2==0) -.57f else .57f)*width
                    drawMark(mark,Offset(xx,firstMarkY+j/2*11*d),width,dark)
                }
            }
            if(hourly && !small && Feature.SUN_ROW in features) {
                light[i].forEach { section ->
                    val yy=size.height-(50-axisSaving)*d
                    drawLine(if(section.daylight) Color(0xffefac36) else faint.copy(alpha=.26f),
                        Offset(cell*(i+section.start),yy),Offset(cell*(i+section.end),yy),4*d)
                }
            }
            if(temperature && sources.isNotEmpty()) {
                val key=sources[i].key
                val hue=Color.hsv((key.hashCode() and 0xffff)%360f,.62f,if(dark) .96f else .68f)
                if(key.isNotEmpty()) drawLine(hue.copy(alpha=.8f),Offset(i*cell+d,size.height-3*d),Offset((i+1)*cell-d,size.height-3*d),3*d)
            }
        }
        }
        val font=style.font.toFloat()
        val space=if(temperature && Feature.LEGIBLE in features) LabelSpace() else null
        val cursorOnly=Feature.CURSOR in features
        fun DrawScope.lineLabels(i:Int,selected:Int) {
            val x = cx(i)
            val color = if (selected==i) accent else ink
            val cursor=selected.coerceAtLeast(0)==i
            val labelFocus=if(cursorOnly) selected.coerceAtLeast(0) else selected
            if (options.on(1) && (cursor || !cursorOnly)) {
                val (main,other)=values[i]
                val sign=if(metric==Metric.WIND) 1 else -1
                fun label(v:Int,second:Boolean,tint:Color) {
                    val labelX=if(grouped==null) x else {
                        val pos=(if(second) grouped.second else grouped.first).position(i,labelFocus) ?: return
                        (pos+.5f)*cell
                    }
                    fun near(j:Int)=values.getOrNull(j)?.let { if(second) it.second else it.first }
                    val a=near(i-1)
                    val b=near(i+1)
                    val extreme=temperature && Feature.EXTREMES in features && maxValue!=minValue && (v==maxValue || v==minValue)
                    val repeated=grouped!=null && (a==v || b==v)
                    if(!cursor && !extreme && !repeated && Feature.SPARSE in features && a!=null && b!=null &&
                        (v in min(a,b)..max(a,b)) && abs(v-a)<3) return
                    val caption=if(metric==Metric.SNOWFALL) (v/10.0).fmt() else v.number()
                    val dir=if(second) -sign else sign
                    val sizeSp=if(extreme) font+2 else font
                    val width=if(space==null) cell-2*d else min(cell*1.85f,max(cell-2*d,27*d))
                    var center=y(v)+dir*15*d
                    if(space!=null) {
                        val m=labels.measure(caption,sizeSp*d,width)
                        val tx=labelX.coerceIn(m.half,size.width-m.half)
                        center=space.place(tx,center,m.half+1.5f*d,m.size+3*d,dir,bottom+28*d) ?: return
                    }
                    text(caption,labelX,center,
                        if(extreme) (if(v==maxValue) Color(0xffed893e) else blue) else tint,sizeSp,width)
                }
                main?.let { label(it,false,color) }
                other?.let { label(it,true,secondary) }
                if (!bars && main==null && other==null && numbers.isNotEmpty())
                    text("—",x,bottom,faint,font)
            }
        }
        fun DrawScope.details(i:Int,active:Boolean,focused:Boolean) {
            val slot=slots[i]
            val w=slot.w
            val x=cx(i)
            val color=if(active) accent else ink
            if (rain || bars) {
                val mm = w.mm
                val baseline = if(bars) bottom else rowTop-6*d
                val h = ((mm ?: 0.0)/maxRain*(if(bars) bottom-top else 31*d)).toFloat()
                if (mm == null) text("—",x,baseline-10*d,faint,11f)
                else if (mm>0) {
                    val origin = Offset(x-cell*.33f,baseline-max(h,2*d))
                    val bar = Size(cell*.66f,max(h,2*d))
                    val wet=if(Feature.WET_COLOR !in features) blue
                    else if(w.mixedWet && w.code !in 95..99) Color(0xff23bace)
                    else when(w.code) {
                        56,57,66,67 -> Color(0xffab72ee)
                        in 71..77,85,86 -> if(dark) Color(0xffe3f4ff) else Color(0xff658699)
                        in 95..99 -> Color(0xffed893e)
                        in 51..65,in 80..82 -> Color(0xff438cf5)
                        else -> faint
                    }
                    drawRoundRect(wet.copy(alpha=.25f+.0075f*(w.chance ?: 30)),origin,bar,CornerRadius(3*d))
                    if (w.chance == null) drawLine(ink,origin,origin+Offset(bar.width,bar.height),d)
                    if((focused || !cursorOnly) && (!bars || options.on(1))) text(amounts[i],x,origin.y-10*d,wet,if(bars) font else 11f)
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
                    3 -> Unit // Weather symbols are part of the cached layer.
                    4 -> {
                        if(w.strongWind && w.direction!=null) {
                            val origin=Offset(x,yy-7*d)
                            val scale=min(d,cell/18)
                            val tint=if(dark) Color(0xffffba65) else Color(0xffaa4800)
                            rotate(w.direction.toFloat(),origin) {
                                for(side in listOf(-1,1)) {
                                    val tip=origin+Offset(side*3.2f,5f)*scale
                                    for(tail in listOf(Offset(0f,-10f),Offset(-2.3f,-3f),Offset(2.3f,-3f)))
                                        drawLine(tint,tip,tip+tail*scale,1.55f*scale,StrokeCap.Round)
                                }
                            }
                        } else text(w.direction.arrow(),x,yy-7*d,color,15f)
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
            if(!shortHours) text(ticks[i].first,x,size.height-34*d,
                if (active) accent else if (slot.day && weekend) Color(0xffe69361) else faint,12f)
            text(ticks[i].second,
                x,size.height-(if(shortHours) 20 else 15)*d,color,15f)
        }
        // Rows and precipitation bars stay within their column. Only the focused
        // column needs a new tint; grouped curve labels can straddle two columns.
        val rowsLayer=obtainGraphicsLayer()
        rowsLayer.record { slots.indices.forEach { details(it,active=false,focused=false) } }
        val readings=if(lens) slots.map { slot -> lazy {
            val time=if(slot.day) slot.w.format("EEE, d MMM") else slot.w.format("dd.MM · HH:mm")
            time to units.reading(metric,slot)
        } } else emptyList()
        onDrawBehind {
            val selected=cursor.value
            val focus=selected.coerceAtLeast(0)
            if(selected in slots.indices) drawRoundRect(highlight,
                Offset(selected*cell,0f),Size(cell,size.height),CornerRadius(9*d))
            drawLayer(background)
            layerDots.getOrNull(focus)?.forEach { (point,color) -> drawCircle(color,3*d,point) }
            dots.getOrNull(selected)?.forEach { (point,color) ->
                if(clear) drawCircle(color.copy(alpha=.24f),8*d,point)
                drawCircle(color,3.5f*d,point)
            }
            if(focus in slots.indices && (selected>=0 || cursorOnly)) {
                clipRect(left=focus*cell,right=(focus+1)*cell,clipOp=ClipOp.Difference) { drawLayer(rowsLayer) }
                details(focus,active=selected>=0,focused=true)
            } else drawLayer(rowsLayer)
            if(present in slots.indices) {
                val yy=size.height-(if(shortHours) 20 else 25)*d
                drawRoundRect(accent.copy(alpha=.17f),Offset(present*cell,yy-(if(shortHours) 12 else 19)*d),
                    Size(cell,(if(shortHours) 24 else 38)*d),CornerRadius(6*d))
                drawLine(accent,Offset(cx(present)-cell*.26f,size.height-5*d),Offset(cx(present)+cell*.26f,size.height-5*d),2*d)
            }
            if(options.on(1)) {
                space?.reset()
                if(space!=null && focus in slots.indices) lineLabels(focus,selected)
                slots.indices.forEach { if(space==null || it!=focus) lineLabels(it,selected) }
            }
            val index=enlarged.intValue
            readings.getOrNull(index)?.value?.let { (title,value) ->
                val width=min(165*d,size.width*.48f)
                val x=if(cx(index)<size.width/2) size.width-width/2-3*d else width/2+3*d
                val origin=Offset(x-width/2,2*d)
                val bounds=Size(width,60*d)
                val radius=CornerRadius(12*d)
                drawRoundRect(if(dark) Color(0xff112338) else Color.White,origin,bounds,radius)
                drawRoundRect(accent,origin,bounds,radius,style=Stroke(1.5f*d))
                text(title,x,17*d,ink,14f,width-12*d)
                text(value,x,42*d,accent,23f,width-12*d)
            }
        }
    })
}
