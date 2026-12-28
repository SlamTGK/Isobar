package app.isobar.weather

import android.os.Bundle
import androidx.activity.*
import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import java.time.Instant
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val model by viewModels<ScreenModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { WeatherScreen(model,intent.getBooleanExtra("warnings",false)) }
    }
    override fun onResume() {
        super.onResume()
        if (!model.demoMode && model.data!=null) model.resumeForecast()
    }
}

private val rounded = RoundedCornerShape(22.dp)
private val colors @Composable get() = MaterialTheme.colorScheme

@Composable
fun WeatherScreen(model: ScreenModel,openWarnings: Boolean=false) {
    val prefs = model.prefs
    var dark by rememberSaveable { mutableStateOf(prefs.getBoolean("dark",true)) }
    var hourly by rememberSaveable { mutableStateOf(prefs.getBoolean("hourly",false)) }
    var hours by rememberSaveable { mutableIntStateOf(prefs.getInt("hours",24)) }
    var days by rememberSaveable { mutableIntStateOf(prefs.getInt("days",15)) }
    var periodsOpen by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var metric by rememberSaveable { mutableStateOf(Metric.entries.firstOrNull {
        it.name==prefs.getString("metric",null)
    } ?: Metric.TEMP) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf(false) }
    var compare by rememberSaveable { mutableStateOf(false) }
    var alerts by rememberSaveable { mutableStateOf(openWarnings) }
    var widgetSettings by rememberSaveable { mutableStateOf(false) }
    var rules by remember { mutableStateOf(Rules.decode(prefs.getString("rules",null))) }
    var layer by rememberSaveable(model.selectedModel) { mutableStateOf<ForecastModel?>(null) }
    val source=layer?.takeUnless { model.demoMode || it==model.selectedModel }
    var second by remember(source,model.city.key,model.updated) { mutableStateOf<Forecast?>(null) }
    var failed by remember(source,model.city.key,model.updated) { mutableStateOf(false) }
    LaunchedEffect(source,model.city.key,model.updated,model.loading) {
        if(source!=null && !model.loading) {
            second=model.overlay(source)
            failed=second==null
        }
    }
    val key = if (hourly) "h" else "d"
    var options by remember(key) { mutableStateOf(Options(
        Mode.entries.getOrNull(prefs.getInt("mode",0)) ?: Mode.MIX,prefs.getInt("step",0),prefs.getInt(key,63),
        Appearance.decode(prefs.getString("appearance",null),prefs.getInt(key,63) and 1024 != 0),
        parseRows(prefs.getString("order:$key",null)))) }
    var draft by remember(key) { mutableStateOf(options) }
    val opt = if (settings) draft else options
    val units=opt.style.units
    val palette=palette(opt.style.palette,dark)
    val data = if (model.demoMode) remember { demo() } else model.data
    val warnings=remember(data,rules) { data?.warnings(rules).orEmpty() }
    var selection by rememberSaveable { mutableStateOf("") }
    val scheme = if (dark) darkColorScheme(background=Color(0xff091523),surface=Color(0xff112338),
        primary=Color(0xff72e3cc),onPrimary=Color(0xff062c2a),onSurface=Color(0xfff0f6ff),
        onSurfaceVariant=Color(0xffa0b5cc)) else lightColorScheme(background=Color(0xffeaf1fa),
        surface=Color.White,primary=Color(0xff00695c),onSurface=Color(0xff152d47),onSurfaceVariant=Color(0xff48627b))
    MaterialTheme(colorScheme=scheme) {
        BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
            val step = hourStep(hours,opt.step,maxWidth < 340.dp)
            val period = if(hourly) hours else days
            val slots = remember(data,hourly,opt.mode,step,period) { data?.timeline(hourly,opt.mode,step,period).orEmpty() }
            val overlay=remember(slots,second,hourly,opt.mode,step,period) {
                second?.let { slots.align(it.timeline(hourly,opt.mode,step,period)) }.orEmpty()
            }
            val layerColor=if(dark) Color(0xbaffaddb) else Color(0xba99215f)
            fun Slot.id() = if(day) w.time.toLocalDate().toString() else w.time.toInstant().toString()
            val index = slots.indexOfFirst { it.id()==selection || (selection.isEmpty() && it.w==data?.now) }
            val current = slots.getOrNull(index) ?: data?.let { Slot(it.now) }
            val scroll = rememberScrollState()
            val scope = rememberCoroutineScope()
            fun close() { settings=false; scope.launch { scroll.scrollTo(0) } }
            BackHandler(settings) { close() }
            val showTabs = !settings && data!=null
            Column(Modifier.fillMaxWidth().padding(bottom=if(showTabs || settings) 68.dp else 0.dp)
                .verticalScroll(scroll).padding(horizontal=10.dp,vertical=6.dp),
                verticalArrangement=Arrangement.spacedBy(7.dp)) {
                val header=if(settings) Modifier else Modifier.verticalSwipe(
                    if(!expanded) ({ expanded=true }) else null,
                    if(expanded) ({ expanded=false }) else null)
                Row(header.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable(enabled=!model.loading && !settings) { search=true }.padding(start=10.dp)) {
                        Text(if(model.demoMode) "Демопрогноз ▾" else "${model.city.name} ▾",
                            fontSize=22.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis,color=colors.onSurface)
                        val stamp = data?.let { Instant.ofEpochMilli(model.updated).atZone(it.now.time.zone)
                            .format(DateTimeFormatter.ofPattern("dd.MM · HH:mm")) }
                        Text(when {
                            model.demoMode -> "Тестовые данные"
                            model.loading -> "Обновление…"
                            stamp==null -> "Нет данных"
                            else -> "Обновлено $stamp"
                        },fontSize=12.sp,color=colors.onSurfaceVariant)
                    }
                    if (!model.demoMode) TextButton({ compare=true },enabled=!model.loading && !settings) {
                        Text("${model.selectedModel.label} ▾",fontWeight=FontWeight.SemiBold)
                    }
                    if(!settings) IconButton({ alerts=true },Modifier.size(40.dp)) {
                        BadgedBox(badge={ if(warnings.isNotEmpty()) Badge { Text("${warnings.size}") } }) {
                            Icon(Icons.Default.Notifications,"Предупреждения",tint=colors.onSurface)
                        }
                    }
                    IconButton({ model.demoMode=false; model.refresh() }, enabled=!model.loading) {
                        Icon(Icons.Default.Refresh,"Обновить",tint=colors.onSurface)
                    }
                    IconButton({ if(settings) close() else { draft=options; settings=true } }) {
                        Icon(if(settings) Icons.Default.Close else Icons.Default.Settings,"Настройки графика",tint=colors.primary)
                    }
                }
                if(model.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(model.message.isNotEmpty() && !model.demoMode) {
                    Text(model.message, color=colors.error)
                    TextButton({ model.refresh(model.retryCity,mode=model.retryModel) }) { Text("Повторить") }
                }
                if(current!=null && data!=null) {
                    if (!settings) {
                        val swipe = if(model.demoMode || model.loading || model.favorites.neighbor(model.city,true)==null)
                            Modifier else Modifier.pointerInput(model.city,model.favorites) {
                                var distance=0f
                                detectHorizontalDragGestures(onDragStart={distance=0f},onDragEnd={
                                    if (kotlin.math.abs(distance)>=52.dp.toPx()) {
                                        model.favorites.neighbor(model.city,distance<0)?.let {
                                            selection=""
                                            model.refresh(it)
                                        }
                                    }
                                }) { _,dx -> distance+=dx }
                            }
                        Box(header.then(swipe)) {
                            Summary(current,index,data,slots.size,expanded,units,palette.night,{ expanded=!expanded }) { i ->
                                selection=slots.getOrNull(i)?.id().orEmpty()
                            }
                        }
                    }
                    Surface(shape=rounded,color=colors.surface) {
                        Column(Modifier.padding(horizontal=5.dp,vertical=10.dp)) {
                            MetricTabs(metric,units.degrees) {
                                metric=it
                                prefs.edit().putString("metric",it.name).apply()
                            }
                            Row(Modifier.fillMaxWidth().clickable { if(!settings) { draft=options; settings=true } }
                                .padding(horizontal=9.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                                val w=current.w
                                val heading=when(metric) {
                                    Metric.TEMP -> if(hourly) "Шаг · $step ч" + (if(opt.step!=0 && step!=opt.step) " (авто)" else "") else opt.mode.label
                                    Metric.PRESSURE -> "Давление у поверхности"
                                    Metric.WIND -> "Ветер / порывы"
                                    Metric.HUMIDITY -> "Влажность"
                                    Metric.RAIN -> "Осадки / вероятность"
                                }
                                if(metric==Metric.WIND) {
                                    Row(Modifier.weight(1f)) {
                                        Text("Ветер  ",color=palette.main,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                                        Text("Порывы",color=palette.gust,
                                            fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                                    }
                                } else Text(heading,Modifier.weight(1f),color=colors.primary,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                                Text(when {
                                    metric==Metric.PRESSURE -> units.pressureText(w)
                                    metric==Metric.WIND -> "${units.speed(w.speed).number()} / ${units.speed(w.gust).number()} ${units.wind.label}"
                                    metric==Metric.HUMIDITY -> "${w.humidity.number()}%"
                                    metric==Metric.RAIN -> units.rainText(w.mm) +
                                        (w.chance?.let { " / $it%" } ?: "")
                                    !opt.on(2) -> units.degrees
                                    slots.all { it.w.mm==0.0 } -> "Без осадков"
                                    else -> "${units.degrees}  /  ${units.rainLabel}"
                                },color=colors.onSurfaceVariant,fontSize=13.sp)
                            }
                            if(!settings && !model.demoMode) Row(Modifier.fillMaxWidth().padding(horizontal=9.dp),
                                verticalAlignment=Alignment.CenterVertically) {
                                val choices=ForecastModel.entries.filter { it!=model.selectedModel }
                                Text(if(source==null) "Наложить прогноз" else when {
                                    failed -> "Нет связи"
                                    second==null -> "Загрузка…"
                                    overlay.none { it!=null && when(metric) {
                                        Metric.RAIN -> it.w.mm!=null
                                        else -> units.lines(metric,it).let { v -> v.first!=null || v.second!=null }
                                    } } -> "Нет данных"
                                    else -> "┄┄ ${source.label}"
                                },Modifier.weight(1f),fontSize=13.sp,
                                    color=if(source==null) colors.onSurfaceVariant else layerColor)
                                choices.forEach { item ->
                                    TextButton({ layer=if(source==item) null else item },Modifier.height(40.dp)) {
                                        Text(item.label+if(source==item) " ×" else "",
                                            color=if(source==item) layerColor else colors.primary)
                                    }
                                }
                            }
                            Plot(slots,index,opt,metric,colors.onSurface,colors.onSurfaceVariant,palette.main,expanded && !settings,
                                overlay,layerColor,if(!settings && !model.loading && !model.demoMode && scroll.value==0)
                                    ({ model.refresh() }) else null) {
                                selection=slots[it].id()
                            }
                        }
                    }
                    if (settings) {
                        Controls(hourly,draft,dark) { draft=it }
                    } else {
                        val labels = opt.plotRows(metric).filter { it!=3 }
                        Text(labels.joinToString("  ·  ") { opt.label(it) },Modifier.padding(horizontal=8.dp),
                            color=colors.onSurfaceVariant,fontSize=12.sp)
                    }
                }
                if(!settings) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    val uri = LocalUriHandler.current
                    TextButton({ uri.openUri("https://open-meteo.com/") }) { Text("© Open-Meteo",fontSize=12.sp) }
                    TextButton({ widgetSettings=true }) { Text("Виджеты",fontSize=13.sp) }
                    IconButton({ dark=!dark; prefs.edit().putBoolean("dark",dark).apply() }) {
                        Text(if(dark) "☀" else "◐",fontSize=23.sp,color=colors.onSurface)
                    }
                    TextButton({
                        model.demoMode=!model.demoMode; selection=""
                        scope.launch { scroll.scrollTo(0) }
                        if (!model.demoMode && model.data==null) model.refresh()
                    }) { Text(if(model.demoMode) "Прогноз" else "Демо") }
                }
            }
            if(settings) Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(colors.surface)
                .padding(horizontal=10.dp,vertical=8.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton({ draft=if(hourly) Options(mode=options.mode) else Options(step=options.step) }) {Text("Сброс")}
                TextButton({close()}) {Text("Отмена")}
                Button({
                    options=draft
                    prefs.edit().putInt(key,draft.flags).putInt("mode",draft.mode.ordinal)
                        .putString("appearance",draft.style.encode())
                        .putString("order:$key",draft.order.joinToString(""))
                        .putInt("step",draft.step).apply()
                    model.getApplication<android.app.Application>().updateWidgets()
                    close()
                }) {Text("Сохранить")}
            }
            if(compare) CompareDialog(model,current,hourly,opt.mode,step,period,units,{compare=false}) {
                compare=false
                if(it!=model.selectedModel || model.data==null) model.refresh(mode=it)
            }
            if (showTabs) {
                BackHandler(periodsOpen) { periodsOpen=false }
                if(periodsOpen) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.25f))
                    .clickable { periodsOpen=false })
                Column(Modifier.align(Alignment.BottomCenter).padding(horizontal=10.dp,vertical=6.dp)
                    .clip(rounded).background(colors.surface).padding(4.dp)) {
                    if(periodsOpen) {
                        Text(if(hourly) "Количество часов" else "Количество дней",
                            Modifier.padding(start=14.dp,top=10.dp),color=colors.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth().padding(vertical=8.dp)) {
                            (if(hourly) hourPeriods else dayPeriods).forEach { value ->
                                Box(Modifier.weight(1f).clip(rounded)
                                    .background(if(value==period) colors.primary.copy(alpha=.16f) else Color.Transparent)
                                    .clickable {
                                        if(hourly) hours=value else days=value
                                        prefs.edit().putInt(if(hourly) "hours" else "days",value).apply()
                                        periodsOpen=false
                                        selection=""
                                        scope.launch { scroll.scrollTo(0) }
                                    }.height(48.dp),contentAlignment=Alignment.Center) {
                                    Text("$value",color=if(value==period) colors.primary else colors.onSurface,
                                        fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        val hourTitle = if(hours==24 || hours==72) "$hours часа" else "$hours часов"
                        listOf(hourTitle,"$days дней").forEachIndexed { i,title ->
                            val active = hourly == (i==0)
                            Box(Modifier.weight(1f).clip(rounded).background(if(active) colors.primary else Color.Transparent)
                                .clickable {
                                    if(active) periodsOpen=!periodsOpen
                                    else {
                                        hourly=i==0
                                        periodsOpen=false
                                        selection=""
                                        prefs.edit().putBoolean("hourly",hourly).apply()
                                        scope.launch { scroll.scrollTo(0) }
                                    }
                                }.height(48.dp),contentAlignment=Alignment.Center) {
                                Text(title + if(active) (if(periodsOpen) "  ▾" else "  ▴") else "",
                                    color=if(active) colors.onPrimary else colors.onSurfaceVariant,fontWeight=FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
        if(widgetSettings) WidgetSettings(model,units) { widgetSettings=false }
        if(alerts) AlertDialogContent(model,data,rules,units,{alerts=false}) {
            rules=it
            alerts=false
        }
        if(search) CityDialog(model,{search=false}) {
            selection=""; model.demoMode=false; search=false; model.refresh(it)
        }
    }
}

@Composable
private fun MetricTabs(metric: Metric, degrees: String, choose: (Metric)->Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement=Arrangement.SpaceEvenly) {
        Metric.entries.forEach { item ->
            val active = metric==item
            Box(Modifier.clip(rounded).background(if(active) colors.primary.copy(alpha=.16f) else Color.Transparent)
                .clickable { choose(item) }.padding(horizontal=8.dp).height(38.dp),contentAlignment=Alignment.Center) {
                Text(if(item==Metric.TEMP) degrees else item.label,color=if(active) colors.primary else colors.onSurfaceVariant,
                    fontSize=13.sp,fontWeight=if(active) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

@Composable
fun Summary(slot: Slot, index: Int, data: Forecast, count: Int, expanded: Boolean,units: Units,nightColor: Color,
            toggle: ()->Unit, select: (Int)->Unit) {
    val w=slot.w
    val now=index<0 || w==data.now
    val title = when {
        now -> "Сейчас · ${w.format("HH:mm")}"
        slot.day -> w.format("EEEE, d MMMM").replaceFirstChar { it.uppercase() }
        else -> w.format("EE, d MMM · HH:mm") + "–" + w.time.plusHours(slot.span.toLong()).format(DateTimeFormatter.ofPattern("HH:mm"))
    }
    Column(Modifier.fillMaxWidth().clip(rounded).background(Brush.horizontalGradient(
        listOf(colors.surface,colors.primary.copy(alpha=.12f))))
        .clickable(onClickLabel=if(expanded) "Свернуть сводку" else "Подробнее о погоде",onClick=toggle)
        .padding(horizontal=15.dp,vertical=8.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text(title + if(expanded) "  ▴" else "  ▾",Modifier.weight(1f),color=colors.primary,fontSize=14.sp,fontWeight=FontWeight.Medium)
            if(!now) Text("Сейчас",Modifier.clickable {select(-1)}.padding(5.dp),color=colors.primary,fontSize=13.sp)
            IconButton({select(index-1)},Modifier.size(36.dp),enabled=index>=0 && !now) {
                Icon(Icons.Default.KeyboardArrowLeft,"Назад",tint=colors.onSurfaceVariant)
            }
            IconButton({select(index+1)},Modifier.size(36.dp),enabled=index<count-1) {
                Icon(Icons.Default.KeyboardArrowRight,"Вперёд",tint=colors.onSurfaceVariant)
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(units.temp(w.temp).deg(),color=colors.onSurface,fontSize=48.sp,fontWeight=FontWeight.Medium,letterSpacing=(-2).sp)
                    if(slot.day) Text("  /  ${units.temp(slot.night).deg()}",color=nightColor,fontSize=29.sp)
                }
                Text(if(slot.day) "День / ночь · ${w.code.description()}" else "${w.code.description()} · по ощущениям ${units.temp(w.feels).deg()}",
                    color=colors.onSurfaceVariant,fontSize=13.sp,lineHeight=16.sp)
            }
            Canvas(Modifier.size(76.dp)) { symbol(w,center,size.width,slot.day) }
        }
        val rain = units.rainText(w.mm)
        val chance = w.chance?.let { " · до $it%" }.orEmpty()
        Text("${w.direction.arrow()} ${units.windText(w.speed)}    Влажн. ${w.humidity.number()}%    $rain$chance",
            Modifier.padding(vertical=7.dp),fontSize=14.sp,color=colors.onSurface)
        if (expanded) WeatherDetails(w,slot.day,units)
    }
}

@Composable
private fun WeatherDetails(w: Weather, day: Boolean,units: Units) {
    val clock = DateTimeFormatter.ofPattern("HH:mm")
    val sun = w.sun
    val rows = listOf(
        listOf("Давление" to units.pressureText(w),
            "Точка росы" to units.temp(w.dew).deg(), "Видимость" to units.visibility(w.visibilityM)),
        listOf((if(day) "Макс. порыв" else "Порывы") to units.windText(w.gust),
            "Облачность" to (w.clouds?.let { "$it%" } ?: "—"),
            (if(day) "Макс. УФ" else "УФ-индекс") to w.uv.number()),
        listOf("Восход" to (sun?.rise?.format(clock) ?: "—"),
            "Закат" to (sun?.set?.format(clock) ?: "—"),
            "Длина дня" to (sun?.minutes?.let { "${it/60} ч ${it%60} мин" } ?: "—"))
    )
    rows.forEachIndexed { i, values ->
        Row(Modifier.fillMaxWidth().padding(vertical=5.dp)) {
            values.forEach { (label,value) ->
                Column(Modifier.weight(1f)) {
                    Text(label,color=colors.onSurfaceVariant,fontSize=12.sp,lineHeight=16.sp)
                    Text(value,color=if(i==2) colors.primary else colors.onSurface,
                        fontSize=14.sp,lineHeight=19.sp,fontWeight=FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun Controls(hourly: Boolean, opt: Options, dark: Boolean, change: (Options)->Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth().clip(rounded).background(colors.surface).padding(10.dp)) {
        Choices(listOf("Стиль","Строки","Единицы","График"),tab) { tab=it }
        when(tab) {
            0 -> StylePanel(opt.style,dark) { change(opt.copy(style=it)) }
            1 -> RowPanel(opt,change)
            2 -> UnitPanel(opt.style.units) { change(opt.copy(style=opt.style.copy(units=it))) }
            else -> GraphPanel(hourly,opt,change)
        }
    }
}

@Composable
private fun GraphPanel(hourly: Boolean,opt: Options,change: (Options)->Unit) {
    Column {
        Text(if(hourly) "Шаг в часах" else "Режим графика",color=colors.onSurface,fontSize=19.sp)
        if(hourly) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf(0,1,2,3,4,5,6,8,12).forEach {
                    FilterChip(opt.step==it,{change(opt.copy(step=it))},{Text(if(it==0) "Авто" else "$it")},Modifier.padding(end=5.dp))
                }
            }
        } else Mode.entries.forEach { m ->
            Row(Modifier.fillMaxWidth().clickable {change(opt.copy(mode=m))},verticalAlignment=Alignment.CenterVertically) {
                RadioButton(opt.mode==m,{change(opt.copy(mode=m))})
                Text(m.label,color=colors.onSurface)
            }
        }
        listOf(0,1,2,8,11).forEach { i ->
            val toggle={change(opt.copy(flags=opt.flags xor (1 shl i)))}
            Row(Modifier.fillMaxWidth().clickable {toggle()},verticalAlignment=Alignment.CenterVertically) {
                Text(opt.label(i),Modifier.weight(1f),color=colors.onSurface)
                Switch(opt.on(i),{ toggle() })
            }
        }
    }
}

@Composable
fun CityDialog(model: ScreenModel, close: ()->Unit, choose: (City)->Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<City>()) }
    var status by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        results=emptyList()
        status=""
        if(query.trim().length>=2) {
            delay(450)
            status="Поиск…"
            try {
                results=withContext(Dispatchers.IO) { model.source.search(query.trim()) }
                status=if(results.isEmpty()) "Город не найден" else ""
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { status="Ошибка поиска. Проверьте сеть" }
        }
    }
    AlertDialog(onDismissRequest=close,containerColor=colors.surface,title={Text("Мои города")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(query,{query=it},singleLine=true,label={Text("Найти город")},
                trailingIcon={if(query.isNotEmpty()) IconButton({query=""}) {Icon(Icons.Default.Close,"Очистить")}})
            if (query.isBlank()) LocationButton(model.favorites+model.city,choose)
            val browsing=query.isBlank()
            if(browsing) {
                Text("Избранное · ${model.favorites.size}",color=colors.primary,fontWeight=FontWeight.SemiBold)
                Text(if(model.favorites.size<2) "Отметьте города звёздочкой для быстрого переключения."
                    else "Листайте верхнюю сводку влево или вправо для смены города.",
                    fontSize=12.sp,lineHeight=16.sp,modifier=Modifier.padding(vertical=6.dp))
            } else if(status.isNotEmpty() || query.trim().length<2) {
                Text(status.ifEmpty { "Введите хотя бы две буквы" },Modifier.padding(top=10.dp))
            }
            val cities=if(browsing) (model.favorites+model.city).distinctBy { it.key } else results
            cities.forEach { city ->
                val favorite=model.favorites.any { it.key==city.key }
                val active=city.key==model.city.key
                if(browsing && !favorite) Text("Текущий город",color=colors.primary,modifier=Modifier.padding(top=10.dp))
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable {choose(city)}.padding(vertical=10.dp)) {
                        Text(city.name,fontWeight=FontWeight.Bold,color=if(active) colors.primary else colors.onSurface)
                        val subtitle=listOfNotNull(if(active) "Выбран" else null,city.region.ifBlank { null })
                        if(subtitle.isNotEmpty()) Text(subtitle.joinToString(" · "),fontSize=12.sp,lineHeight=16.sp)
                    }
                    IconButton({model.toggleFavorite(city)}) {
                        if(favorite) Icon(Icons.Default.Star,"Убрать из избранного",tint=colors.primary)
                        else Text("☆",fontSize=26.sp,color=colors.onSurfaceVariant)
                    }
                }
            }
        }
    },confirmButton={TextButton(close) {Text("Закрыть")}})
}
