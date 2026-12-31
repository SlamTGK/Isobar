package app.isobar.weather

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

data class Palette(val main: Color,val night: Color,val gust: Color)
fun tones(dark:Boolean)=listOf(palette(0,dark).main,palette(0,dark).night,palette(1,dark).main,
    palette(2,dark).main,palette(3,dark).main,if(dark) Color(0xffb8e881) else Color(0xff426c12))
fun Appearance.colors(dark:Boolean):Palette {
    val p=palette(palette,dark)
    val colors=tones(dark)
    return Palette(colors.getOrElse(line) { p.main },colors.getOrElse(night) { p.night },colors.getOrElse(gust) { p.gust })
}
fun palette(index: Int,dark: Boolean): Palette {
    fun tone(light: Long,deep: Long)=Color(if(dark) light else deep)
    val mint=tone(0xff72e3cc,0xff00695c)
    val blue=tone(0xff80b3ff,0xff2464b5)
    val gold=tone(0xffffbf65,0xffac5600)
    val lilac=tone(0xffc8a5ff,0xff7434b0)
    val coral=tone(0xffff9389,0xffaf352e)
    return when(index) {
        1 -> Palette(gold,blue,mint)
        2 -> Palette(lilac,mint,coral)
        3 -> Palette(coral,lilac,blue)
        else -> Palette(mint,blue,gold)
    }
}

@Composable
fun Choices(labels: List<String>,selected: Int,choose: (Int)->Unit) {
    val c=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical=3.dp).clip(RoundedCornerShape(14.dp)).background(c.background)) {
        labels.forEachIndexed { i,text ->
            Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                .background(if(i==selected) c.primary.copy(alpha=.18f) else Color.Transparent)
                .clickable { choose(i) }.heightIn(min=42.dp),contentAlignment=Alignment.Center) {
                Text(text,color=if(i==selected) c.primary else c.onSurfaceVariant,
                    fontSize=13.sp,fontWeight=FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun Caption(text: String) {
    Text(text,color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=13.sp,lineHeight=17.sp,
        modifier=Modifier.padding(top=9.dp,bottom=2.dp,start=4.dp))
}

@Composable
fun StylePanel(style: Appearance,dark: Boolean,change: (Appearance)->Unit) {
    Caption("Цвета: линия · ночь и осадки · порывы")
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        repeat(4) { index ->
            val p=palette(index,dark)
            val shape=RoundedCornerShape(12.dp)
            Row(Modifier.weight(1f).clip(shape).background(MaterialTheme.colorScheme.background)
                .border(2.dp,if(style.palette==index) p.main else Color.Transparent,shape)
                .clickable(onClickLabel="Палитра ${index+1}") {change(style.copy(palette=index,line=-1,night=-1,gust=-1))}
                .height(46.dp),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                listOf(p.main,p.night,p.gust).forEach { color ->
                    Box(Modifier.padding(2.dp).size(13.dp).background(color,RoundedCornerShape(50)))
                }
            }
        }
    }
    var edit by remember { mutableStateOf(false) }
    TextButton({edit=!edit}) { Text(if(edit) "Свернуть редактор ▴" else "Настроить цвета ▾") }
    if(edit) {
        listOf("Акцент","Линия","Ночь","Порывы").forEachIndexed { i,label ->
            val selected=listOf(style.accent,style.line,style.night,style.gust)[i]
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(label,Modifier.weight(1f),color=MaterialTheme.colorScheme.onSurface,fontSize=13.sp)
                tones(dark).forEachIndexed { j,tone ->
                    Box(Modifier.size(34.dp).clickable(onClickLabel="$label ${j+1}") {
                        val v=if(selected==j) -1 else j
                        change(when(i) {
                            0 -> style.copy(accent=v)
                            1 -> style.copy(line=v)
                            2 -> style.copy(night=v)
                            else -> style.copy(gust=v)
                        })
                    }.padding(5.dp).background(tone,RoundedCornerShape(50)),contentAlignment=Alignment.Center) {
                        if(selected==j) Text("✓",color=if(dark) Color.Black else Color.White)
                    }
                }
            }
        }
    }
    Caption("Значки погоды")
    Choices(listOf("Классика","Пастель","Моно"),style.icons) {change(style.copy(icons=it))}
    Caption("Размер чисел на графике")
    val fonts=listOf(11,13,16,17)
    Choices(fonts.map { "$it" },fonts.indexOf(style.font)) {change(style.copy(font=fonts[it]))}
    Caption("Толщина линии")
    Choices(listOf("1","2","3","4"),style.stroke-1) { change(style.copy(stroke=it+1)) }
    Caption("Высота графика")
    val heights=listOf(-20,0,30,60)
    Choices(listOf("−20","Обычно","+30","+60"),heights.indexOf(style.height)) {
        change(style.copy(height=heights[it]))
    }
}

@Composable
fun RowPanel(opt: Options,change: (Options)->Unit) {
    Caption("Порядок строк для открытого периода")
    opt.order.forEachIndexed { i,id ->
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Checkbox(opt.on(id),{change(opt.copy(flags=opt.flags xor (1 shl id)))})
            Text(opt.label(id),Modifier.weight(1f),fontSize=14.sp,color=MaterialTheme.colorScheme.onSurface)
            IconButton({change(opt.move(i,-1))},enabled=i>0) {
                Text("↑",fontSize=22.sp,color=if(i>0) MaterialTheme.colorScheme.primary else Color.Gray)
            }
            IconButton({change(opt.move(i,1))},enabled=i<opt.order.lastIndex) {
                Text("↓",fontSize=22.sp,color=if(i<opt.order.lastIndex) MaterialTheme.colorScheme.primary else Color.Gray)
            }
        }
    }
    Caption("На графике осадков вероятность видна всегда. На графике влажности отдельная строка влажности скрыта.")
    Caption("Полоски на значке погоды означают туман. Две стрелки — ветер от ${opt.style.units.windText(15.0)}. Порывы можно выбрать отдельно в «Слоях» под графиком.")
}

@Composable
fun UnitPanel(u: Units,change: (Units)->Unit) {
    Caption("Температура")
    Choices(listOf("°C","°F"),if(u.fahrenheit) 1 else 0) {change(u.copy(fahrenheit=it==1))}
    Caption("Скорость ветра")
    Choices(WindUnit.entries.map { it.label },u.wind.ordinal) {change(u.copy(wind=WindUnit.entries[it]))}
    Caption("Давление")
    Choices(listOf("мм рт. ст.","гПа"),if(u.hpa) 1 else 0) {change(u.copy(hpa=it==1))}
    Caption("Осадки")
    Choices(listOf("Миллиметры","Дюймы"),if(u.inches) 1 else 0) {change(u.copy(inches=it==1))}
    Caption("Видимость")
    Choices(listOf("Километры","Мили"),if(u.miles) 1 else 0) {change(u.copy(miles=it==1))}
}
