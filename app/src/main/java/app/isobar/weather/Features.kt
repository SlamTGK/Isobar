package app.isobar.weather

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.*
import java.time.*
import kotlin.math.roundToInt
import org.shredzone.commons.suncalc.MoonIllumination
import org.shredzone.commons.suncalc.MoonTimes

enum class Feature(val title:String) {
    ZERO("Линия замерзания воды"), NIGHT("Затемнять ночные часы"), FEELS("Пунктир «Ощущается»"),
    HISTORY("Сравнение с предыдущими сутками"), TREND("Изменение давления за 3, 6 и 12 ч"),
    ZOOM("Масштаб двумя пальцами"), WIDE("На весь экран при повороте"),
    LUNAR("Фаза, восход и заход Луны"), DAY("Изменение длины дня"),
    SNOW("Высота снега"), SOIL("Температура поверхности почвы"), UV("УФ-индекс"),
    AIR("Качество воздуха · AQI, PM2.5 и PM10"), POLLEN("Пыльца растений"),
    KP("Kp и магнитные бури"), QUAKES("Землетрясения за сутки"),
    MAP("Карта погоды"),
    BRIEF("Умная сводка"), MODELS("Дополнительные модели"),
    ACCURACY("Точность прогнозов"),
    COMPACT("Компактная сводка"), SWIPE("Листать показатели свайпом по шапке"),
    QUICK("Погода за окном на главном экране"), AGREEMENT("Согласие моделей на главном экране"),
    THERMAL("Цвет линии по температуре"), SHADE("Заливка под температурой"),
    BAND("Коридор температур моделей"), SOURCE_ROW("Источники температуры"),
    WET_COLOR("Цвет по типу осадков"), SUN_ROW("Полоса светового дня · по часам"),
    CLEAR("Мягкая сетка, границы недель и ореол курсора"),
    EXTREMES("Выделять максимум и минимум температуры"), CROSS("Отметки перехода через 0 °C"),
    SPARSE("Только значимые подписи"), CURSOR("Подписи только у курсора"),
    MAE("График средней ошибки по дням в «Точности»"),
    GROUP_TEMP("Объединять одинаковые температуры"),
    PREVIOUS("Предыдущий прогноз"),
    HAZARDS("Цветные предупреждения"),
    DISAGREEMENT("Расхождение моделей"),
    REFREEZE("Оттепель и повторный мороз"),
    TICKS("Лёгкая вибрация при смене столбца"),
    LENS("Увеличивать показания при удержании"),
    PRESENT("Отмечать текущий час и сегодняшний день"),
    LEGIBLE("Раздвигать тесные подписи температуры"),
    OUTLOOK("Согласие моделей на выбранный день"),
    CONDITIONS("Ошибки моделей по времени суток и погоде"),
    RETRY("Повторять загрузку при сбоях сети")
}

internal val temperatureTools=listOf(Feature.PREVIOUS,Feature.HAZARDS,Feature.DISAGREEMENT,Feature.REFREEZE)
internal fun Feature.graphHint()=when(this) {
    Feature.PREVIOUS -> "Пунктир — предыдущее обновление основной модели для этого города, без подбора."
    Feature.HAZARDS -> "Мороз, ветер или порывы, гроза и риск гололёда по прогнозу на графике. Пороги задаются в колокольчике."
    Feature.DISAGREEMENT -> "Ромб — разброс больше 5 °C днём или ночью. Загружаются включённые модели."
    Feature.REFREEZE -> "От минуса к плюсу и обратно в минус в течение суток после начала оттепели."
    else -> ""
}

data class Features(
    val enabled:Set<Feature> = setOf(Feature.ZERO),
    val tabs:List<Metric> = Metric.entries.take(5),
    val stacked:List<Metric> = emptyList(),
    val tall:Set<Metric> = emptySet(),
    val layers:Set<MapLayer> = MapLayer.entries.toSet()
) {
    operator fun contains(f:Feature)=f in enabled
    fun encode()=listOf(enabled,tabs,stacked,tall,layers).joinToString("|") { it.joinToString(",") }
    companion object {
        fun decode(raw:String?):Features {
            val parts=raw?.split('|')?.takeIf { it.size==5 } ?: return Features()
            fun <T:Enum<T>> read(i:Int,values:List<T>)=parts[i].split(',').mapNotNull { name ->
                values.firstOrNull { it.name==name }
            }.distinct()
            val tabs=read(1,Metric.entries)
            return Features(read(0,Feature.entries).toSet(),(listOf(Metric.TEMP)+tabs).distinct(),
                read(2,Metric.entries).filter { it in tabs },read(3,Metric.entries).toSet(),
                read(4,MapLayer.entries).toSet())
        }
    }
}

internal fun <T> Set<T>.flip(value:T)=if(value in this) this-value else this+value

internal enum class FeatureGroup { MAIN,MODELS,GRAPH,DATA,MAP }

@Composable
internal fun FeaturePanel(section:FeatureGroup,f:Features,change:(Features)->Unit) {
    val c=MaterialTheme.colorScheme
    fun switch(item:Feature)=change(f.copy(enabled=f.enabled.flip(item)))
    @Composable fun hint(s:String)=Text(s,color=c.onSurfaceVariant,fontSize=13.sp,lineHeight=17.sp)
    @Composable fun switches(items:List<Feature>) {
        items.forEach { item -> Toggle(item.title,item in f) { switch(item) } }
    }
    when(section) {
        FeatureGroup.MAIN -> {
            switches(listOf(Feature.COMPACT,Feature.BRIEF))
            hint("Коснитесь сводки, чтобы увидеть подробности. «Умная сводка» добавляет отдельную карточку на ближайшие сутки.")
            switches(listOf(Feature.SWIPE))
            switches(listOf(Feature.RETRY))
            hint("При временной ошибке приложение сделает до двух повторов, пока главный экран открыт. Обновить вручную можно сразу.")
        }
        FeatureGroup.GRAPH -> {
            switches(listOf(Feature.TICKS,Feature.LENS))
            hint("Ведите пальцем по графику. Вибрация зависит от настроек телефона. Чтобы увидеть крупные цифры, сначала задержите палец на столбце.")
            switches(listOf(Feature.PRESENT,Feature.LEGIBLE,Feature.OUTLOOK))
            hint("Для сравнения загружаются включённые модели. В скобках — сколько из них покрывают весь день или ночь. Разброс до 2 °C — высокое согласие, до 5 °C — среднее, выше — низкое. Даже близкие прогнозы могут ошибаться.")
            switches(Feature.entries.takeWhile { it!=Feature.LUNAR })
            switches(listOf(Feature.THERMAL,Feature.SHADE,Feature.BAND,Feature.SOURCE_ROW))
            hint("Коридор загружает включённые модели. Границы — их минимум и максимум, не гарантия точности. Коснитесь столбца для подробностей.")
            temperatureTools.forEach { item ->
                Toggle(item.title,item in f) { switch(item) }
                hint(item.graphHint())
            }
            switches(listOf(Feature.WET_COLOR,Feature.SUN_ROW,Feature.CLEAR,Feature.EXTREMES,Feature.CROSS))
            hint("Осадки в час пика: синий — дождь, светлый — снег, бирюзовый — смесь дождя и снега, фиолетовый — ледяные осадки, оранжевый — гроза, серый — тип неизвестен.")
            switches(listOf(Feature.GROUP_TEMP))
            hint("Одна подпись по центру одинаковых значений подряд. При касании она переходит к выбранной точке. День и ночь считаются отдельно.")
            listOf(Feature.SPARSE,Feature.CURSOR).forEach { item ->
                Toggle(item.title,item in f) {
                    change(f.copy(enabled=(f.enabled-Feature.SPARSE-Feature.CURSOR)+if(item in f) emptySet() else setOf(item)))
                }
            }
            hint("Оба выключены — все подписи. Включите «Значения на графике» в строках. Изменчивость требует накопленных прогнозов в «Точности».")
            switches(listOf(Feature.MAE))
            hint("Выберите вкладки графиков. Закреплённые графики видны вместе с основным и используют один курсор. Линия Луны показывает долю освещённого диска.")
            Metric.entries.forEach { m ->
                val visible=m in f.tabs
                val pinned=m in f.stacked
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(visible,{ show ->
                        change(if(show) f.copy(tabs=f.tabs+m) else f.copy(tabs=f.tabs-m,stacked=f.stacked-m))
                    },enabled=m!=Metric.TEMP)
                    Text(if(m==Metric.TEMP) "Температура" else m.label,Modifier.weight(1f),color=c.onSurface,fontSize=14.sp)
                    if(visible) TextButton({
                        change(f.copy(stacked=if(pinned) f.stacked-m else f.stacked+m))
                    }) { Text(if(pinned) "Открепить" else "Закрепить") }
                }
            }
            if(f.stacked.isNotEmpty()) hint("Порядок и высота закреплённых графиков")
            f.stacked.forEachIndexed { i,m ->
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(m.label,Modifier.weight(1f),color=c.onSurface,fontSize=14.sp)
                    TextButton({change(f.copy(tall=f.tall.flip(m)))}) { Text(if(m in f.tall) "Высокий" else "Низкий") }
                    listOf(-1,1).forEach { dir ->
                        IconButton({ change(f.copy(stacked=f.stacked.toMutableList().apply { add(i+dir,removeAt(i)) })) },
                            enabled=i+dir in f.stacked.indices) { Text(if(dir<0) "↑" else "↓",fontSize=22.sp) }
                    }
                }
            }
        }
        FeatureGroup.MODELS -> {
            switches(listOf(Feature.ACCURACY))
            hint("После сохранения под графиком появится карточка. В ней можно выбрать режим и настроить сбор данных. История хранится на телефоне. Для сверки передаём район города в NOAA Aviation Weather.")
            if(Feature.ACCURACY in f) {
                switches(listOf(Feature.QUICK,Feature.AGREEMENT,Feature.CONDITIONS))
                hint("Согласие моделей загружает прогнозы включённых моделей при обновлении.")
            }
            switches(listOf(Feature.MODELS))
            hint("ICON, GEM, ARPEGE и MET.no через Open-Meteo. Горизонт и доступные показатели зависят от модели.")
        }
        FeatureGroup.DATA -> {
            hint("Под графиками · для выбранного времени")
            switches(Feature.entries.subList(Feature.LUNAR.ordinal,Feature.AIR.ordinal))
            hint("Дополнительные запросы: воздух и пыльца — Open-Meteo CAMS по координатам города, Kp — NOAA, землетрясения — USGS. Доступность зависит от региона.")
            switches(listOf(Feature.AIR,Feature.POLLEN,Feature.KP,Feature.QUAKES))
        }
        FeatureGroup.MAP -> {
            Toggle(Feature.MAP.title,Feature.MAP in f) {switch(Feature.MAP)}
            hint("При открытии карты видимая область передаётся OpenStreetMap и Open-Meteo, для радара — RainViewer. Выберите доступные слои.")
            MapLayer.entries.forEach { l ->
                Toggle(l.title,l in f.layers) { change(f.copy(layers=f.layers.flip(l))) }
            }
            if(f.layers.isEmpty()) hint("Все слои выключены. Кнопка карты скрыта.")
        }
    }
}

data class MoonLight(val percent:Int,val phase:String)
fun moonLight(t:ZonedDateTime):MoonLight {
    val light=MoonIllumination.compute().on(t).execute()
    val phase=when {
        light.fraction<0.01 -> "Новолуние"
        light.fraction>0.99 -> "Полнолуние"
        light.phase<0 -> "Растущая"
        else -> "Убывающая"
    }
    return MoonLight((light.fraction*100).roundToInt(),phase)
}

fun lunarSummary(time:ZonedDateTime,city:City):String {
    val start=time.toLocalDate().atStartOfDay(time.zone)
    val events=MoonTimes.compute().on(start).at(city.lat,city.lon)
        .limit(Duration.between(start,start.plusDays(1))).execute()
    fun clock(t:ZonedDateTime?)=t?.toLocalTime()?.withSecond(0)?.withNano(0)?.toString() ?: "—"
    val m=moonLight(time)
    return "${m.phase} · ${m.percent}%\n↑ ${clock(events.rise)}     ↓ ${clock(events.set)}"
}

fun Forecast.pressureDelta(t:ZonedDateTime,hours:Int,u:Units):Int? {
    val now=t.withMinute(0).withSecond(0).withNano(0).toEpochSecond()
    val a=byTime[now]?.pressureHpa ?: return null
    val b=byTime[now-3600L*hours]?.pressureHpa ?: return null
    return ((a-b)*if(u.hpa) 1.0 else 0.75006168).roundToInt()
}

fun Weather.isNight():Boolean {
    val rise=sun?.rise ?: return sun?.minutes==0
    val set=sun.set ?: return sun.minutes==0
    val h=time.toLocalTime()
    return if(rise<set) h<rise || h>=set else h>=set && h<rise
}
