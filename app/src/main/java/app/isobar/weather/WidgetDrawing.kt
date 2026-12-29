package app.isobar.weather

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import java.time.Instant

enum class WidgetKind(val width:Int,val height:Int,val title:String) {
    NOW(156,156,"2×2 Сейчас"), HOURS(324,156,"4×2 По часам"), DAYS(324,226,"4×3 Неделя"),
    MINI(76,76,"1×1 Мини"), WIND(156,76,"2×1 Ветер"), STRIP(324,76,"4×1 Лента"),
    CLOCK(324,156,"4×2 Часы"), GRAPH(324,324,"4×4 График"), LONG(410,226,"5×3 Дни"), STATION(410,410,"5×5 Станция")
}

fun widgetScale(kind:WidgetKind,width:Int,height:Int)=(3 downTo 1).firstOrNull {
    kind.width*kind.height*it*it <= width.toLong()*height
} ?: 1

val widgetMetrics=listOf(Metric.TEMP,Metric.PRESSURE,Metric.WIND,Metric.HUMIDITY)
data class WidgetStyle(val opacity:Int=85,val dark:Boolean=true,val palette:Int=0,val minutes:Int=60,
    val hours:Int=24,val days:Int=15,val metric:Metric=Metric.TEMP,val city:String="",val model:String="") {
    fun encode()="$opacity:$dark:$palette:$minutes:$hours:$days:$metric:$city:$model"
    companion object {
        val periods=listOf(30,60,180,360)
        fun decode(raw:String?):WidgetStyle {
            val v=raw?.split(":") ?: return WidgetStyle()
            return runCatching {
                WidgetStyle(v[0].toInt().coerceIn(0,100),v[1].toBooleanStrict(),
                    v[2].toInt().coerceIn(0,3),v[3].toInt().takeIf { it in periods } ?: 60,
                    v.getOrNull(4)?.toIntOrNull()?.takeIf { it in hourPeriods } ?: 24,
                    v.getOrNull(5)?.toIntOrNull()?.takeIf { it in listOf(10,15) } ?: 15,
                    widgetMetrics.find { it.name==v.getOrNull(6) } ?: Metric.TEMP,
                    v.getOrNull(7).orEmpty(),v.getOrNull(8).orEmpty())
            }.getOrDefault(WidgetStyle())
        }
    }
}

fun Forecast.widgetSlots(kind:WidgetKind,style:WidgetStyle=WidgetStyle())=when(kind) {
    WidgetKind.NOW,WidgetKind.MINI,WidgetKind.WIND,WidgetKind.CLOCK -> listOf(Slot(now))
    WidgetKind.HOURS,WidgetKind.STRIP,WidgetKind.GRAPH -> timeline(true,Mode.SINGLE,(style.hours+7)/8,style.hours)
    WidgetKind.DAYS -> timeline(false,Mode.SINGLE,1,7)
    WidgetKind.LONG,WidgetKind.STATION -> timeline(false,Mode.SINGLE,1,style.days)
}

fun widgetBitmap(kind:WidgetKind,city:String,data:Forecast?,stamp:Long,units:Units,style:WidgetStyle,scale:Int=3):Bitmap {
    val width=kind.width.toFloat()
    val height=kind.height.toFloat()
    val image=Bitmap.createBitmap(kind.width*scale,kind.height*scale,Bitmap.Config.ARGB_8888)
    val c=Canvas(image)
    c.scale(scale.toFloat(),scale.toFloat())
    val p=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        strokeCap=Paint.Cap.ROUND
    }
    val dark=style.dark
    val ink=if(dark) 0xfff3f8ff.toInt() else 0xff13263a.toInt()
    val muted=if(dark) 0xffb8cbe0.toInt() else 0xff405971.toInt()
    val palette=palette(style.palette,dark)
    val main=palette.main.toArgb()
    val night=palette.night.toArgb()
    p.color=if(dark) 0xff102035.toInt() else 0xfff5faff.toInt()
    p.alpha=style.opacity*255/100
    c.drawRoundRect(0f,0f,width,height,20f,20f,p)
    fun text(s:String,x:Float,y:Float,size:Float,color:Int=ink,max:Float=width-16f,align:Paint.Align=Paint.Align.CENTER) {
        p.style=Paint.Style.FILL
        p.textAlign=align
        p.textSize=size
        p.color=color
        if(p.measureText(s)>max) p.textSize*=max/p.measureText(s)
        c.drawText(s,x,y,p)
    }
    if(data==null) {
        text("Изобара",width/2,height/2-6,18f,main)
        text("Открыть прогноз",width/2,height/2+16,13f)
        return image
    }
    val w=data.now
    val updated=Instant.ofEpochMilli(stamp).atZone(w.time.zone)
    val age=System.currentTimeMillis()-stamp
    val clock=updated.format(java.time.format.DateTimeFormatter.ofPattern(if(age>86400000) "dd.MM HH:mm" else "HH:mm"))
    val stampColor=if(age>style.minutes*120000L) palette.gust.toArgb() else muted
    if(kind==WidgetKind.NOW) {
        text(city,78f,24f,16f,main)
        text(units.temp(w.temp).deg(),78f,67f,41f)
        text(w.code.description(),78f,87f,13f)
        text("${w.direction.arrow()} ${units.windText(w.speed)} · ${w.humidity.number()}%",78f,109f,13f,muted)
        text("Ощущается ${units.temp(w.feels).deg()}",78f,128f,12f,muted)
        text("↻ $clock",78f,146f,11f,stampColor)
        return image
    }
    val slots=data.widgetSlots(kind,style)
    if(slots.isEmpty()) return image
    val multipleDays=style.hours>24
    when(kind) {
        WidgetKind.MINI -> {
            val glyph=when(w.code) {
                0,1 -> if(w.isNight()) "☾" else "☀"
                in 71..77,85,86 -> "❄"
                in 51..67,in 80..82 -> "☂"
                in 95..99 -> "ϟ"
                null -> "—"
                else -> "☁"
            }
            text(glyph,38f,30f,26f,main)
            text(units.temp(w.temp).deg(),38f,61f,27f)
            return image
        }
        WidgetKind.WIND -> {
            text(units.temp(w.temp).deg(),38f,48f,29f,main,65f)
            text("${w.direction.arrow()} ${units.windText(w.speed)}",109f,32f,14f,ink,80f)
            text("Как ${units.temp(w.feels).deg()}",109f,53f,14f,muted,80f)
            return image
        }
        WidgetKind.CLOCK -> {
            text(city,240f,30f,16f,main,145f)
            text(units.temp(w.temp).deg(),240f,78f,40f,ink,140f)
            text(w.code.description(),240f,103f,14f,muted,145f)
            text("${w.direction.arrow()} ${units.windText(w.speed)}",240f,131f,14f,ink,145f)
            return image
        }
        WidgetKind.STRIP -> {
            val cell=(width-12)/slots.size
            slots.forEachIndexed { i,s ->
                val x=6+(i+.5f)*cell
                if(multipleDays) text(s.w.format("d.MM"),x,14f,10f,muted,cell-2)
                text(s.w.format("HH:mm"),x,if(multipleDays) 27f else 20f,11f,muted,cell-2)
                text(units.temp(s.w.temp).deg(),x,if(multipleDays) 48f else 45f,17f,main,cell-2)
                text(s.w.chance?.let { "$it%" } ?: units.rainText(s.w.mm),x,if(multipleDays) 65f else 63f,11f,night,cell-2)
            }
            return image
        }
        else -> Unit
    }
    val graph=kind==WidgetKind.GRAPH
    val days=slots.first().day
    text(city,14f,23f,16f,ink,144f,Paint.Align.LEFT)
    text(units.temp(w.temp).deg(),195f,24f,21f,main,60f)
    text("↻ $clock",width-14f,22f,11f,stampColor,80f,Paint.Align.RIGHT)
    val cell=(width-16f)/slots.size
    fun value(s:Slot)=units.lines(if(graph) style.metric else Metric.TEMP,s).first
    val numbers=slots.flatMap { listOfNotNull(value(it),units.temp(it.night)) }
    val min=numbers.minOrNull() ?: 0
    val max=numbers.maxOrNull() ?: 0
    val path=Path()
    var prevX=0f
    var prevY=0f
    var connected=false
    fun y(t:Int?)=(if(graph) 83f else 51f)+(if(graph) 95f else if(days) 58f else 41f)*(if(max==min || t==null) .5f else (max-t).toFloat()/(max-min))
    fun point(value:Int?,x:Float) {
        if(value==null) { connected=false; return }
        val y=y(value)
        if(connected) {
            val mid=(prevX+x)/2
            path.cubicTo(mid,prevY,mid,y,x,y)
        } else path.moveTo(x,y)
        p.style=Paint.Style.FILL
        p.color=main
        c.drawCircle(x,y,1.9f,p)
        prevX=x
        prevY=y
        connected=true
    }
    slots.forEachIndexed { i,s ->
        val x=8f+(i+.5f)*cell
        val temp=value(s)
        val low=units.temp(s.night)
        point(temp,if(days) x-cell*.24f else x)
        if(days) point(low,x+cell*.24f)
    }
    p.style=Paint.Style.STROKE
    p.strokeWidth=2f
    p.color=main
    c.drawPath(path,p)
    slots.forEachIndexed { i,s ->
        val x=8f+(i+.5f)*cell
        val v=s.w
        val temp=value(s)
        val low=units.temp(s.night)
        text(temp.number(),x,y(temp)-6f,13f,ink,cell-2)
        if(days) {
            text(low.number(),x,y(low)+15f,13f,night,cell-2)
            text(v.format("EE d"),x,147f,12f,if(v.time.dayOfWeek.value>=6) palette.gust.toArgb() else muted,cell-2)
            text(v.mm?.let(units::amount) ?: "—",x,169f,13f,night,cell-2)
            text("${v.direction.arrow()}${units.speed(v.speed).number()}",x,189f,13f,ink,cell-2)
        } else if(graph) {
            if(multipleDays) text(v.format("d.MM"),x,197f,11f,muted,cell-2)
            text(v.format("HH:mm"),x,if(multipleDays) 211f else 204f,11f,muted,cell-2)
            text(v.mm?.let(units::amount) ?: "—",x,230f,12f,night,cell-2)
            text("${v.direction.arrow()}${units.speed(v.speed).number()}",x,251f,13f,ink,cell-2)
        } else {
            if(multipleDays) text(v.format("d.MM"),x,108f,10f,muted,cell-2)
            text(v.format("HH:mm"),x,if(multipleDays) 122f else 116f,11f,muted,cell-2)
            text(v.chance?.let { "$it%" } ?: "—",x,if(multipleDays) 141f else 139f,12f,night,cell-2)
        }
    }
    if(days) text("Осадки, ${units.rainLabel}   ·   Ветер, ${units.wind.label}",width/2,213f,12f,muted)
    if(graph) {
        val label=when(style.metric) {
            Metric.WIND -> "Ветер · ${units.wind.label}"
            Metric.PRESSURE -> "Давление · ${units.pressureLabel}"
            Metric.HUMIDITY -> "Влажность · %"
            else -> "Температура · ${units.degrees}"
        }
        text("$label   /   ${style.hours} ч",width/2,51f,16f,main)
        text("Осадки, ${units.rainLabel}   ·   Ветер, ${units.wind.label}",width/2,273f,12f,muted)
        text("Нажмите для смены показателя  →",width/2,302f,14f,main)
    }
    if(kind==WidgetKind.STATION) {
        listOf("Ощущается" to units.temp(w.feels).deg(),"Давление" to units.pressureText(w),
            "Влажность" to "${w.humidity.number()}%","Порывы" to units.windText(w.gust),
            "Точка росы" to units.temp(w.dew).deg(),"Видимость" to units.visibility(w.visibilityM),
            "Облачность" to "${w.clouds.number()}%","УФ-индекс" to w.uv.number(),
            "Восход" to (w.sun?.rise?.withSecond(0)?.toString() ?: "—"),"Закат" to (w.sun?.set?.withSecond(0)?.toString() ?: "—"),
            "Снег" to units.reading(Metric.SNOW,Slot(w)),"Почва" to units.temp(w.soil).deg()
        ).forEachIndexed { i,(name,v) ->
            val x=(i%3+.5f)*width/3
            val y=241f+i/3*44
            text(name,x,y,12f,muted,126f)
            text(v,x,y+19,16f,if(i<3) main else ink,125f)
        }
    }
    return image
}
