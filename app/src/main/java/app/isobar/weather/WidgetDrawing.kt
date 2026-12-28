package app.isobar.weather

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import java.time.Instant

enum class WidgetKind(val width:Int,val height:Int) {
    NOW(156,156), HOURS(324,156), DAYS(324,226)
}

fun widgetScale(kind:WidgetKind,width:Int,height:Int)=(3 downTo 1).firstOrNull {
    kind.width*kind.height*it*it <= width.toLong()*height
} ?: 1

data class WidgetStyle(val opacity:Int=85,val dark:Boolean=true,val palette:Int=0,val minutes:Int=60) {
    fun encode()="$opacity:$dark:$palette:$minutes"
    companion object {
        val periods=listOf(30,60,180,360)
        fun decode(raw:String?):WidgetStyle {
            val v=raw?.split(":") ?: return WidgetStyle()
            return runCatching {
                WidgetStyle(v[0].toInt().coerceIn(0,100),v[1].toBooleanStrict(),
                    v[2].toInt().coerceIn(0,3),v[3].toInt().takeIf { it in periods } ?: 60)
            }.getOrDefault(WidgetStyle())
        }
    }
}

fun Forecast.widgetSlots(kind:WidgetKind)=when(kind) {
    WidgetKind.NOW -> listOf(Slot(now))
    WidgetKind.HOURS -> timeline(true,Mode.SINGLE,3,24)
    WidgetKind.DAYS -> timeline(false,Mode.SINGLE,1,7)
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
    val days=kind==WidgetKind.DAYS
    text(city,14f,23f,16f,ink,144f,Paint.Align.LEFT)
    text(units.temp(w.temp).deg(),195f,24f,21f,main,60f)
    text("↻ $clock",width-14f,22f,11f,stampColor,80f,Paint.Align.RIGHT)
    val slots=data.widgetSlots(kind)
    if(slots.isEmpty()) return image
    val cell=(width-16f)/slots.size
    val numbers=slots.flatMap { listOfNotNull(units.temp(it.w.temp),units.temp(it.night)) }
    val min=numbers.minOrNull() ?: 0
    val max=numbers.maxOrNull() ?: 0
    val path=Path()
    var prevX=0f
    var prevY=0f
    var connected=false
    fun y(t:Int?)=51f+(if(days) 58f else 41f)*(if(max==min || t==null) .5f else (max-t).toFloat()/(max-min))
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
        val v=s.w
        val temp=units.temp(v.temp)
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
        val temp=units.temp(v.temp)
        val low=units.temp(s.night)
        text(temp.number(),x,y(temp)-6f,13f,ink,cell-2)
        if(days) {
            text(low.number(),x,y(low)+15f,13f,night,cell-2)
            text(v.format("EE d"),x,147f,12f,if(v.time.dayOfWeek.value>=6) palette.gust.toArgb() else muted,cell-2)
            text(v.mm?.let(units::amount) ?: "—",x,169f,13f,night,cell-2)
            text("${v.direction.arrow()}${units.speed(v.speed).number()}",x,189f,13f,ink,cell-2)
        } else {
            text(v.format("HH:mm"),x,116f,11f,muted,cell-2)
            text(v.chance?.let { "$it%" } ?: "—",x,139f,12f,night,cell-2)
        }
    }
    if(days) text("Осадки, ${units.rainLabel}   ·   Ветер, ${units.wind.label}",width/2,213f,12f,muted)
    return image
}
