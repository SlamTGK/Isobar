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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val model by viewModels<ScreenModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { WeatherScreen(model,intent.getBooleanExtra("warnings",false)) }
        window.decorView.post {
            restoreAccuracySchedule()
            restoreAlertSchedule()
        }
    }
    override fun onResume() {
        super.onResume()
        if (!model.demoMode && !model.loading) model.resumeForecast()
    }
}

private val rounded = RoundedCornerShape(22.dp)
private val mapAvailable = false
private val colors @Composable get() = MaterialTheme.colorScheme

// A separate restart scope keeps cursor-dependent text from recomposing the whole chart.
@Composable
private fun CursorContent(content:@Composable ()->Unit) {
    content()
}

@Composable
fun WeatherScreen(model: ScreenModel,openWarnings: Boolean=false) {
    val prefs = model.prefs
    var savedDark by rememberSaveable { mutableStateOf(prefs.getBoolean("dark",true)) }
    var draftDark by rememberSaveable { mutableStateOf(savedDark) }
    var draftDemo by rememberSaveable { mutableStateOf(model.demoMode) }
    var regularHourly by rememberSaveable { mutableStateOf(prefs.getBoolean("hourly",false)) }
    var dayKey by rememberSaveable(model.city.key,model.demoMode) { mutableStateOf("") }
    val date=remember(dayKey) { dayKey.takeIf { it.isNotEmpty() }?.let(LocalDate::parse) }
    val fixedDay=date!=null
    var eachHour by rememberSaveable { mutableStateOf(false) }
    val hourly=regularHourly || fixedDay
    var hours by rememberSaveable { mutableIntStateOf(prefs.getInt("hours",24)) }
    var days by rememberSaveable { mutableIntStateOf(prefs.getInt("days",15)) }
    var periodsOpen by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var features by remember { mutableStateOf(Features.decode(prefs.getString("features",null))) }
    var nextFeatures by remember { mutableStateOf(features) }
    var showMap by rememberSaveable { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var chosen by rememberSaveable { mutableStateOf(Metric.entries.firstOrNull {
        it.name==prefs.getString("metric",null)
    } ?: Metric.TEMP) }
    var settings by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(SettingsPage.HOME) }
    var draftMetric by remember { mutableStateOf(chosen) }
    val f=if(settings) nextFeatures else features
    val metric=(if(settings) draftMetric else chosen).takeIf { it in f.tabs } ?: Metric.TEMP
    val past=regularHourly && history && Feature.HISTORY in f && !settings
    var search by rememberSaveable { mutableStateOf(false) }
    var compare by rememberSaveable { mutableStateOf(false) }
    var alerts by rememberSaveable { mutableStateOf(openWarnings) }
    var widgetSettings by rememberSaveable { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    var backup by rememberSaveable { mutableStateOf(false) }
    var rules by remember { mutableStateOf(Rules.decode(prefs.getString("rules",null))) }
    var layer by rememberSaveable(model.selectedModel) { mutableStateOf<ForecastModel?>(null) }
    var graphLayers by remember { mutableStateOf(GraphLayer.decode(prefs.getString("graphLayers",null))) }
    val independent=metric in listOf(Metric.MOON,Metric.LIGHT,Metric.CHANGE)
    val source=layer?.takeUnless { model.demoMode || it==model.selectedModel || past || independent }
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
    val dark=when(opt.style.theme) {
        1 -> isSystemInDarkTheme()
        2 -> true
        else -> if(settings) draftDark else savedDark
    }
    val units=opt.style.units
    val palette=opt.style.colors(dark)
    val personal=personalForecast(model,Feature.ACCURACY in features && !model.demoMode)
    val data = if (model.demoMode) remember { demo() } else personal?.forecast ?: model.data
    if(!model.demoMode && data!=null && (Feature.PREVIOUS in f || Feature.BRIEF in f)) {
        LaunchedEffect(model.city.key,model.selectedModel,model.updated) { model.loadPreviousUpdate() }
    }
    var accuracyTab by rememberSaveable(model.city.key) { mutableIntStateOf(-1) }
    var invite by remember { mutableStateOf(!prefs.getBoolean("accuracyInviteHidden",false)) }
    var confirm by remember(model.city) { mutableStateOf(false) }
    val personalMode=remember(model.city,features,model.personalRevision) {
        if(Feature.ACCURACY in features) Journal.get(model.getApplication()).options.getInt("personal:${model.city.key}",0).coerceIn(0,3) else 0
    }
    val accuracyEnabled=Feature.ACCURACY in features && !model.demoMode
    val snapshot=if(accuracyEnabled && data!=null) homeAccuracy(model,data.now.time.zone) else null
    val warningData=if(model.demoMode) data else model.data
    val warnings=remember(warningData,rules) { warningData?.warnings(rules).orEmpty() }
    var selection by rememberSaveable { mutableStateOf("") }
    var previewSelection by remember { mutableStateOf("") }
    val scheme = if (dark) darkColorScheme(background=Color(0xff091523),surface=Color(0xff112338),
        primary=Color(0xff72e3cc),onPrimary=Color(0xff062c2a),onSurface=Color(0xfff0f6ff),
        onSurfaceVariant=Color(0xffa0b5cc)) else lightColorScheme(background=Color(0xffeaf1fa),
        surface=Color.White,primary=Color(0xff00695c),onSurface=Color(0xff152d47),onSurfaceVariant=Color(0xff48627b))
    val amoled=opt.style.theme==2
    val activity=LocalActivity.current
    LaunchedEffect(dark,activity) {
        activity?.window?.let { window ->
            androidx.core.view.WindowCompat.getInsetsController(window,window.decorView).apply {
                isAppearanceLightStatusBars=!dark
                isAppearanceLightNavigationBars=!dark
            }
        }
    }
    MaterialTheme(colorScheme=scheme.copy(primary=tones(dark).getOrElse(opt.style.accent) { scheme.primary },
        background=if(amoled) Color.Black else scheme.background,surface=if(amoled) Color(0xff101010) else scheme.surface)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
            var leaveWide by remember(maxWidth,maxHeight) { mutableStateOf(false) }
            val wide=Feature.WIDE in f && maxWidth>maxHeight && !settings && !leaveWide && data!=null
            BackHandler(wide) { leaveWide=true }
            val narrow=maxWidth<365.dp
            val step = if(fixedDay && eachHour) 1 else hourStep(if(past || fixedDay) 24 else hours,opt.step,maxWidth < 340.dp)
            val period = if(fixedDay) 24 else if(hourly) hours else days
            val slots = remember(data,hourly,opt.mode,step,period,past,date) {
                when {
                    date!=null -> data?.hoursOn(date,step)
                    past -> data?.today(step)
                    else -> data?.timeline(hourly,opt.mode,step,period)
                }.orEmpty()
            }
            val overlay=remember(slots,second,data,past) {
                if(past) slots.map { data?.previous(it) }
                else if(data!=null) second?.let { slots.alignedForecast(it,data.now) }.orEmpty() else emptyList()
            }
            val layerColor=if(dark) Color(0xbaffaddb) else Color(0xba99215f)
            val keys=remember(slots) { slots.map { it.selectionKey() } }
            val present=if(Feature.PRESENT in f && slots.isNotEmpty()) {
                val owner=LocalLifecycleOwner.current
                key(slots) {
                    produceState(slots.presentColumn(epoch()),owner) {
                        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            while(isActive) {
                                val now=epoch()
                                value=slots.presentColumn(now)
                                delay((60-now%60)*1000)
                            }
                        }
                    }.value
                }
            } else -1
            // Read the cursor only in the summary, active legends and drawing pass.
            val cursor=remember(slots,data,settings,fixedDay) {
                derivedStateOf { slots.selectedColumn(keys,if(settings) previewSelection else selection,data?.now,fixedDay) }
            }
            val provider by remember(personal,model.selectedModel,personalMode,cursor,data) {
                val base=model.selectedModel
                val current=lazy { origin(base,personal,data?.let { Slot(it.now) },personalMode) }
                val byColumn=if(personal==null) emptyList() else slots.map { slot ->
                    lazy { origin(base,personal,slot,personalMode) }
                }
                derivedStateOf(structuralEqualityPolicy()) {
                    if(byColumn.isEmpty()) current.value else byColumn.getOrNull(cursor.value)?.value ?: current.value
                }
            }
            val scroll = rememberScrollState()
            val atTop by remember(scroll) { derivedStateOf(structuralEqualityPolicy()) { scroll.value==0 } }
            val scope = rememberCoroutineScope()
            fun toDays() {
                selection=dayKey
                dayKey=""
                periodsOpen=false
                scope.launch { scroll.scrollTo(0) }
            }
            BackHandler(fixedDay && !settings && !periodsOpen) { toDays() }
            LaunchedEffect(date,data,step) {
                if(fixedDay && data!=null && slots.isEmpty()) toDays()
            }
            fun close() { settings=false; scope.launch { scroll.scrollTo(0) } }
            fun go(target:SettingsPage) {
                page=target
                scope.launch { scroll.scrollTo(0) }
            }
            fun configure(target:SettingsPage=SettingsPage.HOME) {
                draft=options; draftDark=savedDark; draftDemo=model.demoMode; nextFeatures=features
                draftMetric=chosen; previewSelection=selection
                settings=true
                go(target)
            }
            BackHandler(settings) { if(page==SettingsPage.HOME) close() else go(SettingsPage.HOME) }
            val showTabs = !settings && data!=null && !wide
            fun setPeriod(value:Int) {
                if(hourly) hours=value else days=value
                val edit=prefs.edit().putInt(if(hourly) "hours" else "days",value)
                if(fixedDay) {
                    dayKey=""
                    regularHourly=true
                    edit.putBoolean("hourly",true)
                }
                edit.apply()
                periodsOpen=false; history=false; selection=""
                scope.launch { scroll.scrollTo(0) }
            }
            Column(Modifier.fillMaxWidth().padding(bottom=if(showTabs || settings) 68.dp else 0.dp)
                .verticalScroll(scroll).padding(horizontal=10.dp,vertical=6.dp),
                verticalArrangement=Arrangement.spacedBy(7.dp)) {
                val header=if(settings) Modifier else Modifier.verticalSwipe(
                    if(!expanded) ({ expanded=true }) else null,
                    if(expanded) ({ expanded=false }) else null)
                val metricSwipe=if(settings || Feature.SWIPE !in f) Modifier else Modifier.pointerInput(metric,f.tabs) {
                    var dx=0f
                    detectHorizontalDragGestures(onDragStart={dx=0f},onDragEnd={
                        if(kotlin.math.abs(dx)>48.dp.toPx()) {
                            chosen=f.tabs[(f.tabs.indexOf(metric)+(if(dx<0) 1 else -1)+f.tabs.size)%f.tabs.size]
                            prefs.edit().putString("metric",chosen.name).apply()
                        }
                    }) { _,delta -> dx+=delta }
                }
                if(settings) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    if(page!=SettingsPage.HOME) IconButton({go(SettingsPage.HOME)}) {
                        Icon(Icons.Default.KeyboardArrowLeft,"К разделам настроек",tint=colors.primary)
                    }
                    Text(page.title,Modifier.weight(1f).padding(start=8.dp),fontWeight=FontWeight.Bold,fontSize=20.sp,color=colors.onSurface)
                    IconButton({close()}) { Icon(Icons.Default.Close,"Отменить изменения",tint=colors.primary) }
                } else if(!wide) Row(header.then(metricSwipe).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable(enabled=!model.loading) { search=true }.padding(start=if(narrow) 4.dp else 10.dp)) {
                        Text(if(model.demoMode) "Демопрогноз ▾" else "${model.city.name} ▾",
                            fontSize=if(narrow) 18.sp else 22.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis,color=colors.onSurface)
                        val stamp = remember(data,model.updated) { data?.let {
                            Instant.ofEpochMilli(model.updated).atZone(it.now.time.zone).format(DateTimeFormatter.ofPattern("dd.MM · HH:mm"))
                        } }
                        Text(when {
                            model.demoMode -> "Тестовые данные"
                            model.loading -> "Обновление…"
                            stamp==null -> "Нет данных"
                            narrow -> "↻ $stamp"
                            else -> "Обновлено $stamp"
                        },fontSize=12.sp,lineHeight=16.sp,maxLines=1,color=colors.onSurfaceVariant)
                    }
                    if (!model.demoMode && !past) TextButton({ compare=true },enabled=!model.loading,contentPadding=PaddingValues(horizontal=4.dp)) {
                        Column(horizontalAlignment=Alignment.CenterHorizontally) {
                            Text(provider.shortMode,fontSize=if(narrow) 11.sp else 12.sp,lineHeight=15.sp,maxLines=1,
                                color=if(personalMode==0) colors.onSurfaceVariant else colors.primary)
                            Text("${provider.name} ▾",fontWeight=FontWeight.SemiBold,fontSize=if(narrow) 12.sp else 14.sp,lineHeight=17.sp,maxLines=1)
                        }
                    }
                    IconButton({ alerts=true },Modifier.size(40.dp)) {
                        BadgedBox(badge={ if(warnings.isNotEmpty()) Badge { Text("${warnings.size}") } }) {
                            Icon(Icons.Default.Notifications,"Предупреждения",tint=colors.onSurface)
                        }
                    }
                    if(!model.demoMode) IconButton({ model.refresh() },Modifier.size(40.dp),enabled=!model.loading) {
                        Icon(Icons.Default.Refresh,"Обновить",tint=colors.onSurface)
                    }
                    IconButton({ configure() },Modifier.size(40.dp)) {
                        Icon(Icons.Default.Settings,"Настройки",tint=colors.primary)
                    }
                }
                if(model.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(model.message.isNotEmpty() && !model.demoMode) {
                    Text(model.message, color=colors.error)
                    val retry=model.retry
                    if(retry!=null && Feature.RETRY in features && !settings && !search && !compare && accuracyTab<0) {
                        val owner=LocalLifecycleOwner.current
                        LaunchedEffect(owner,retry) {
                            owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                                delay(retry.delayMillis)
                                if(model.retry===retry) model.refresh(attempt=retry.attempt)
                            }
                        }
                        Text("Автоповтор ${retry.attempt} из 2 через ${retry.delayMillis/1000} с",fontSize=13.sp)
                    }
                    TextButton({ model.refresh(model.retryCity,mode=model.retryModel) }) { Text("Повторить") }
                }
                if(settings) {
                    if(page==SettingsPage.HOME) {
                        SettingsMenu(::go,{widgetSettings=true},{backup=true},{about=true},draftDemo) { draftDemo=it }
                    } else {
                        if(page==SettingsPage.STYLE) {
                            Choices(listOf("Светлая","Тёмная","Система","AMOLED"),
                                if(draft.style.theme>0) draft.style.theme+1 else if(draftDark) 1 else 0) {
                                if(it<2) draftDark=it==1
                                draft=draft.copy(style=draft.style.copy(theme=maxOf(0,it-1)))
                            }
                        }
                        Controls(page,hourly,draft,dark,f,{nextFeatures=it}) { draft=it }
                    }
                }
                val preview=page==SettingsPage.GRAPH || page==SettingsPage.STYLE || page==SettingsPage.UNITS
                if(data!=null && (!settings || preview)) {
                    fun current()=slots.getOrNull(cursor.value) ?: Slot(data.now)
                    if (!settings && !wide) {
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
                            Summary(cursor,slots,data,expanded,units,palette.night,opt.style.icons,Feature.COMPACT in f,narrow,
                                snapshot?.site.takeUnless { past },{ expanded=!expanded }) { i ->
                                if(i<0 && fixedDay) {
                                    dayKey=""
                                    selection=""
                                } else selection=keys.getOrNull(i).orEmpty()
                            }
                        }
                        if(!model.demoMode && !past && Feature.ACCURACY in f &&
                            (Feature.AGREEMENT in f || Feature.QUICK in f)) CursorContent {
                            if(Feature.AGREEMENT in f) Agreement(model,current().takeUnless { it.w===data.now },hourly,opt.mode,step,period,units,fixedDay)
                            if(Feature.QUICK in f && current().w===data.now) {
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                    Text("Погода совпадает?",Modifier.weight(1f),fontSize=14.sp)
                                    TextButton({confirm=true;accuracyTab=1}) { Text("✓ Да") }
                                    TextButton({confirm=false;accuracyTab=1}) { Text("Уточнить") }
                                }
                            }
                        }
                        if(Feature.BRIEF in f && !past && !fixedDay) BriefCard(data,units,model.previousReport?.forecast.takeUnless { model.demoMode },second.takeIf { source!=null })
                    }
                    Surface(shape=rounded,color=colors.surface) {
                        Column(Modifier.padding(horizontal=5.dp,vertical=10.dp)) {
                            MetricTabs(f.tabs,metric,units.degrees) {
                                if(settings) draftMetric=it else {
                                    chosen=it
                                    prefs.edit().putString("metric",it.name).apply()
                                }
                            }
                            if(metric!=Metric.TEMP || !hourly) Row(Modifier.fillMaxWidth()
                                .then(if(metric!=Metric.TEMP && !settings) Modifier.clickable { configure(SettingsPage.GRAPH) } else Modifier)
                                .padding(horizontal=9.dp),verticalAlignment=Alignment.CenterVertically) {
                                 val heading=when(metric) {
                                    Metric.TEMP -> opt.mode.label
                                    Metric.PRESSURE -> "Давление у поверхности"
                                    Metric.WIND -> "Ветер / порывы"
                                    Metric.HUMIDITY -> "Влажность"
                                    Metric.RAIN -> "Осадки / вероятность"
                                    else -> metric.label
                                }
                                if(metric==Metric.TEMP && !settings) ModeMenu(opt.mode,Modifier.weight(1f)) { mode ->
                                    if(mode!=options.mode) {
                                        options=options.copy(mode=mode)
                                        prefs.edit().putInt("mode",mode.ordinal).apply()
                                        selection=""
                                    }
                                } else if(metric==Metric.WIND) {
                                    Row(Modifier.weight(1f)) {
                                        Text("Ветер  ",color=palette.main,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                                        Text("Порывы",color=palette.gust,
                                            fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                                    }
                                } else Text(heading,Modifier.weight(1f),color=colors.primary,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                                CursorContent {
                                    Text(when {
                                        metric!=Metric.TEMP -> units.reading(metric,current())
                                        !opt.on(2) || slots.all { it.w.mm==0.0 } -> units.degrees
                                        else -> "${units.degrees}  /  ${units.rainLabel}"
                                    },Modifier.padding(vertical=4.dp),color=colors.onSurfaceVariant,fontSize=13.sp)
                                }
                            }
                            if(date!=null && !settings) {
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                    TextButton({toDays()}) { Text("‹ К дням") }
                                    Text(date.format(DateTimeFormatter.ofPattern("EE, d MMM",ru)),
                                        Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                                    TextButton({eachHour=!eachHour}) { Text(if(eachHour) "Обычный шаг" else "Каждый час") }
                                }
                            }
                            if(regularHourly && !settings && Feature.HISTORY in f) {
                                Row(verticalAlignment=Alignment.CenterVertically) {
                                    TextButton({history=!history; selection=""}) { Text(if(past) "К прогнозу" else "Сегодня и вчера") }
                                    if(past) CursorContent {
                                        Text("┄ Вчера · "+(overlay.getOrNull(cursor.value)?.let { units.reading(metric,it) } ?: "выберите час"),color=layerColor,fontSize=13.sp)
                                    }
                                }
                            }
                            val plots=remember(metric,f.stacked) { listOf(metric)+f.stacked.filter { it!=metric } }
                            val lines=remember(slots,graphLayers,metric,dark) {
                                val tints=graphColors(dark)
                                val paired=GraphLayer.WIND in graphLayers && GraphLayer.GUST in graphLayers
                                graphLayers.mapIndexedNotNull { i,item ->
                                    if(item.metric==metric) null else LayerLine(item,tints[i],item.fractions(slots,paired))
                                }
                            }
                            val base=model.selectedModel
                            val city=model.city
                            val liveTemp=Metric.TEMP in plots && !model.demoMode && !past
                            val outlook=liveTemp && Feature.OUTLOOK in f && slots.any { it.day }
                            val compareTemps=liveTemp && (Feature.BAND in f || Feature.DISAGREEMENT in f)
                            if((outlook || compareTemps) && !settings) LaunchedEffect(city,model.updated,model.loading,Feature.MODELS in f) {
                                if(!model.loading) model.compare()
                            }
                            val fresh=if(outlook || compareTemps) remember(model.reports,f,base) {
                                model.availableModels(f).mapNotNull { model.reports[it]?.takeIf { r -> r.fresh() }?.forecast }
                            } else emptyList()
                            val agreements=if(outlook) remember(slots,fresh) {
                                slots.map { slot -> lazy { slot.agreement(fresh) } }
                            } else emptyList()
                            val ranges=if(compareTemps) remember(slots,fresh,units,data) {
                                slots.corridor(fresh,data.now,units)
                            } else emptyList()
                            val band=if(Feature.BAND in f) ranges else emptyList()
                            val showPrevious=liveTemp && Feature.PREVIOUS in f
                            val old=model.previousReport.takeIf { showPrevious }
                            val previous=remember(data,slots,old) {
                                old?.let { slots.alignedForecast(it.forecast,data.now,previous=true) }.orEmpty()
                            }
                            val marks=remember(data,slots,f,rules,ranges,plots,past) {
                                if(!past && Metric.TEMP in plots && (Feature.HAZARDS in f || Feature.REFREEZE in f ||
                                    Feature.DISAGREEMENT in f && ranges.isNotEmpty()))
                                    data.chartMarks(slots,rules,f,ranges).takeIf { list ->
                                        list.any { it.active } || list.any { it.spread!=null && it.spread.main==null && it.spread.night==null }
                                    }.orEmpty()
                                else emptyList()
                            }
                            val sources=if(Feature.SOURCE_ROW in f && !model.demoMode && Metric.TEMP in plots)
                                remember(slots,personal,base) { slots.map { it.thermalSource(base,personal) } } else emptyList()
                            val revised=if(Metric.CHANGE in plots && !model.demoMode && slots.isNotEmpty()) key(city,base,slots,model.personalRevision) {
                                val points by produceState<Map<Long,Double>>(emptyMap()) {
                                    val from=slots.first().w.time.run { toLocalDate().atStartOfDay(zone).toEpochSecond() }
                                    value=withContext(Dispatchers.IO) { Journal.get(model.getApplication()).revisions(city,base,from) }
                                }
                                remember(points) { slots.map { it.withVariation(points) } }
                            } else slots
                            if(hourly && Feature.SUN_ROW in f) CursorContent {
                                val sun=slots.getOrNull(cursor.value.coerceAtLeast(0))?.w?.sun ?: return@CursorContent
                                val clock=DateTimeFormatter.ofPattern("HH:mm")
                                Text("☀ ${sun.rise?.format(clock) ?: "—"}–${sun.set?.format(clock) ?: "—"} · "+
                                    (sun.minutes?.let { n -> "${n/60} ч ${n%60} мин" } ?: "—"),
                                    Modifier.padding(horizontal=9.dp,vertical=4.dp),fontSize=13.sp)
                            }
                            if(wide) Row(verticalAlignment=Alignment.CenterVertically) {
                                val current=current()
                                Text("${current.w.format("dd.MM HH:mm")}  ·  ${units.reading(metric,current)}",
                                    Modifier.weight(1f),color=colors.primary)
                                TextButton({leaveWide=true}) { Text("Свернуть") }
                            }
                            plots.forEachIndexed { i,m ->
                                CursorContent {
                                    val focus=cursor.value.coerceAtLeast(0)
                                    if(i!=0) {
                                        HorizontalDivider()
                                        Text("${if(m==Metric.TEMP) "Температура" else m.label}   ${units.reading(m,current())}",
                                            Modifier.padding(8.dp),color=colors.primary,fontSize=14.sp)
                                    }
                                    if(m==Metric.TEMP && Feature.FEELS in f) {
                                        val current=current()
                                        Text("┄ Ощущается  ${units.temp(current.w.feels).deg()}"+if(current.day) " / ${units.temp(current.feelsNight).deg()}" else "",
                                            Modifier.padding(start=9.dp),color=palette.gust,fontSize=13.sp)
                                    }
                                    if(m==Metric.TEMP && band.isNotEmpty()) {
                                        val b=band[focus]
                                        Text("Модели · "+listOfNotNull(b.main?.label(),b.night?.let { "ночь ${it.label()}" })
                                            .joinToString(" · ").ifEmpty { "нужно два прогноза" },Modifier.padding(horizontal=9.dp),fontSize=13.sp)
                                    }
                                    if(m==Metric.TEMP && outlook && slots[focus].day) {
                                        Text(agreements[focus].value,Modifier.padding(horizontal=9.dp),
                                            color=colors.onSurfaceVariant,fontSize=13.sp,lineHeight=16.sp)
                                    }
                                    if(m==Metric.TEMP && showPrevious) {
                                        val caption=if(old==null) "Предыдущий прогноз · обновите ${base.label}" else {
                                            val stamp=remember(old.stamp,data.now.time.zone) {
                                                Instant.ofEpochMilli(old.stamp).atZone(data.now.time.zone)
                                                    .format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))
                                            }
                                            val reading=previous.getOrNull(focus)?.let { units.reading(m,it) } ?: "—"
                                            "┈ ${base.label} ранее · $stamp · $reading"
                                        }
                                        Text(caption,Modifier.padding(horizontal=9.dp),color=colors.onSurfaceVariant,fontSize=12.sp,lineHeight=16.sp)
                                    }
                                    if(m==Metric.TEMP && marks.isNotEmpty()) MarkLegend(slots[focus],marks[focus],units,dark)
                                    if(m==Metric.CHANGE && revised.isNotEmpty()) Text("${base.label} · наибольший разброс версий за один час: ${units.reading(m,revised[focus])}",
                                        Modifier.padding(horizontal=9.dp),fontSize=13.sp)
                                    if(i==0 && lines.isNotEmpty() && slots.isNotEmpty()) LayerLegend(lines,slots[focus],units)
                                }
                                Plot(if(m==Metric.CHANGE) revised else slots,cursor,opt,m,colors.onSurface,colors.onSurfaceVariant,palette.main,(expanded || wide) && !settings,
                                    if(m==Metric.CHANGE || (m==Metric.MOON || m==Metric.LIGHT) && !past) emptyList() else overlay,layerColor,
                                    if(!settings && !model.loading && !model.demoMode && atTop && !wide)
                                        ({ model.refresh() }) else null,f,hourly,small=i>0,band=band,sources=sources,
                                    layers=if(i==0) lines else emptyList(),present=present,
                                    previous=if(m==Metric.TEMP) previous else emptyList(),
                                    marks=if(m==Metric.TEMP) marks else emptyList(),
                                    openDay=if(!settings && !hourly) ({ pos ->
                                        dayKey=keys[pos]
                                        eachHour=false
                                        selection=""
                                        history=false
                                        periodsOpen=false
                                        scope.launch { scroll.scrollTo(0) }
                                    }) else null,
                                    zoom=if(!settings && !past && Feature.ZOOM in f) ({ direction ->
                                        if(fixedDay) eachHour=direction<0 else {
                                            val periods=if(hourly) hourPeriods else dayPeriods
                                            periods.getOrNull(periods.indexOf(period)+direction)?.let { setPeriod(it) }
                                        }
                                    }) else null) {
                                    if(settings) previewSelection=keys[it] else selection=keys[it]
                                }
                            }
                            if(!settings && slots.isNotEmpty()) {
                                var showOverlay by remember { mutableStateOf(false) }
                                var showSources by remember { mutableStateOf(false) }
                                val caption=when {
                                    model.demoMode || past || independent -> null
                                    source==null -> "Наложить"
                                    failed -> "Нет связи"
                                    second==null -> "Загрузка…"
                                    overlay.none { it!=null && when(metric) {
                                        Metric.RAIN -> it.w.mm!=null
                                        else -> units.lines(metric,it).let { v -> v.first!=null || v.second!=null }
                                    } } -> "Нет данных"
                                    else -> source.label
                                }
                                ChartTools(model,f,metric,past,Metric.TEMP in plots,sources,cursor,
                                    source,caption,layerColor,graphLayers,toggleFeature={
                                        features=features.copy(enabled=features.enabled.flip(it))
                                        prefs.edit().putString("features",features.encode()).apply()
                                    },setLayers={
                                        graphLayers=it
                                        prefs.edit().putString("graphLayers",it.joinToString(",")).apply()
                                    },openOverlay={showOverlay=true},openSources={showSources=true})
                                if(showOverlay) OverlayDialog(source,model.availableModels(features).filter { it!=base },
                                    {showOverlay=false}) { layer=it }
                                if(showSources && sources.isNotEmpty()) {
                                    val focus=cursor.value.coerceAtLeast(0)
                                    SourceDialog(sources[focus],slots[focus],base,personal,personalMode) { showSources=false }
                                }
                            }
                        }
                    }
                }
                if(!settings && !wide && !model.demoMode && !past && data!=null) {
                    if(accuracyEnabled) key(accuracyTab) {
                        AccuracyCard(model,units,personalMode,personal,snapshot) { accuracyTab=it }
                    }
                    else if(invite) AccuracyInvite({
                        features=features.copy(enabled=features.enabled+Feature.ACCURACY)
                        prefs.edit().putString("features",features.encode()).apply()
                        accuracyTab=2
                    },{
                        invite=false
                        prefs.edit().putBoolean("accuracyInviteHidden",true).apply()
                    })
                }
                if(mapAvailable && !settings && !wide && Feature.MAP in f && f.layers.isNotEmpty() && !model.demoMode)
                    TextButton({ showMap=true }) { Text("Карта погоды") }
                if(!settings && data!=null && !wide) ExtraData(f,model.city,data,slots,cursor,units,model.demoMode)
                if(!settings && data!=null && !wide && !model.demoMode && !past) ShareButton(model,data,hourly,units,dark,opt.style.palette)
            }
            if(settings) Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(colors.surface)
                .padding(horizontal=10.dp,vertical=8.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton({ draft=if(hourly) Options(mode=options.mode) else Options(step=options.step); nextFeatures=Features() }) {Text("Сброс")}
                TextButton({close()}) {Text("Отмена")}
                Button({
                    options=draft
                    if(Feature.ACCURACY in features && Feature.ACCURACY !in nextFeatures) invite=false
                    features=nextFeatures
                    if(Feature.MODELS !in features && (layer?.ordinal ?: 0)>=3) layer=null
                    chosen=metric
                    savedDark=draftDark
                    if(model.demoMode!=draftDemo) {
                        selection=""
                        model.demoMode=draftDemo
                        if(!draftDemo) {
                            if(model.data==null) model.refresh() else model.resumeForecast()
                        }
                    }
                    prefs.edit().putInt(key,draft.flags).putInt("mode",draft.mode.ordinal)
                        .putBoolean("dark",savedDark)
                        .putBoolean("accuracyInviteHidden",!invite)
                        .putString("features",features.encode()).putString("metric",chosen.name)
                        .putString("appearance",draft.style.encode())
                        .putString("order:$key",draft.order.joinToString(""))
                        .putInt("step",draft.step).apply()
                    model.getApplication<android.app.Application>().updateWidgets()
                    if(Feature.ACCURACY !in features) model.getApplication<android.app.Application>().stopAccuracy()
                    if(!model.demoMode && data!=null && Schedule.decode(prefs.getString("schedule",null)).status)
                        model.data?.let { model.getApplication<android.app.Application>().showTemperature(it,model.city,draft.style.units,model.updated) }
                    close()
                }) {Text("Сохранить")}
            }
            if(compare || accuracyTab>=0) {
                LaunchedEffect(model.city,model.loading) { if(!model.loading) model.compare() }
                if(accuracyEnabled) AccuracyPanel(model,units,personal,accuracyTab,
                    if(confirm && accuracyTab==1) data?.now else null) { accuracyTab=-1;confirm=false }
            }
            if(compare) CompareDialog(model,slots.getOrNull(cursor.value)?.takeUnless { it.w===data?.now },hourly,opt.mode,step,period,units,provider,fixedDay,{compare=false}) {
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
                                         setPeriod(value)
                                    }.height(48.dp),contentAlignment=Alignment.Center) {
                                    Text("$value",color=if(value==period) colors.primary else colors.onSurface,
                                        fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        val hourTitle = date?.format(DateTimeFormatter.ofPattern("d MMMM",ru))
                            ?: if(hours==24 || hours==72) "$hours часа" else "$hours часов"
                         listOf(if(past) "Сегодня" else hourTitle,"$days дней").forEachIndexed { i,title ->
                            val active = hourly == (i==0)
                            Box(Modifier.weight(1f).clip(rounded).background(if(active) colors.primary else Color.Transparent)
                                .clickable {
                                    if(active) periodsOpen=!periodsOpen
                                    else if(fixedDay) toDays()
                                    else {
                                        regularHourly=i==0
                                        history=false
                                        periodsOpen=false
                                        selection=""
                                        prefs.edit().putBoolean("hourly",regularHourly).apply()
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
        if(mapAvailable && showMap && Feature.MAP in features && features.layers.isNotEmpty())
            WeatherMap(model.city,data?.now?.time?.zone ?: java.time.ZoneId.systemDefault(),units,features.layers) { showMap=false }
        if(widgetSettings) WidgetSettings(model,options.style.units) { widgetSettings=false }
        if(about) AboutDialog { about=false }
        if(backup) BackupDialog(model) { backup=false }
        if(alerts) AlertDialogContent(model,warningData,rules,units,{alerts=false}) {
            rules=it
        }
        if(search) CityDialog(model,{search=false}) {
            selection=""; model.demoMode=false; search=false; model.refresh(it)
        }
    }
}

@Composable
private fun SourceDialog(mix:ThermalSource,slot:Slot,base:ForecastModel,personal:PersonalResult?,personalMode:Int,close:()->Unit) {
    val info=origin(base,personal,slot,personalMode)
    AlertDialog(close,title={Text("Источники температуры",fontSize=19.sp)},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(slot.w.format(if(slot.day) "d MMMM" else "d MMMM · HH:mm")+" · "+info.fullMode)
            Row {
                Text("Модель",Modifier.weight(1.6f),color=colors.primary)
                Text(if(slot.day) "День" else "Вес",Modifier.weight(1f),color=colors.primary)
                if(slot.day) Text("Ночь",Modifier.weight(1f),color=colors.primary)
            }
            HorizontalDivider()
            mix.models.forEach { m ->
                Row {
                    Text(m.label,Modifier.weight(1.6f))
                    Text(mix.percent(m),Modifier.weight(1f))
                    if(slot.day) Text(mix.percent(m,true),Modifier.weight(1f))
                }
            }
            if(mix.models.isEmpty()) Text("Нет данных")
            else Text("Вес в расчёте температуры, округлён до целого процента.",fontSize=12.sp)
            var more by remember { mutableStateOf(false) }
            if(info.details.isNotBlank() || info.context.isNotBlank()) {
                TextButton({more=!more}) { Text(if(more) "Свернуть" else "Подробнее о подборе") }
                if(more) Text((info.details+"\n"+info.context).trim())
            }
        }},
        confirmButton={TextButton(close) { Text("Закрыть") }})
}

@Composable
private fun OverlayDialog(source:ForecastModel?,choices:List<ForecastModel>,close:()->Unit,
                          choose:(ForecastModel?)->Unit) {
    AlertDialog(close,title={ Text("Наложить прогноз") },
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Второй прогноз показан пунктиром. Основная модель сохранится.")
            choices.forEach { item ->
                TextButton({ choose(if(source==item) null else item); close() },Modifier.fillMaxWidth()) {
                    Text(item.label+if(source==item) " ✓" else "")
                }
            }
        }},
        dismissButton={if(source!=null) TextButton({choose(null);close()}) { Text("Убрать наложение") }},
        confirmButton={TextButton(close) { Text("Закрыть") }})
}

@Composable
fun Toggle(label:String, checked:Boolean, change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!checked) },verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),color=colors.onSurface,fontSize=15.sp)
        Switch(checked,change)
    }
}

@Composable
private fun MetricTabs(tabs:List<Metric>,metric: Metric, degrees: String, choose: (Metric)->Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement=Arrangement.SpaceEvenly) {
        tabs.forEach { item ->
            val active = metric==item
            Box(Modifier.clip(rounded).background(if(active) colors.primary.copy(alpha=.16f) else Color.Transparent)
                .clickable { choose(item) }.padding(horizontal=8.dp).height(38.dp),contentAlignment=Alignment.Center) {
                Text(if(item==Metric.TEMP) degrees else item.label,color=if(active) colors.primary else colors.onSurfaceVariant,
                    fontSize=13.sp,fontWeight=if(active) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

private class SummaryText(slot:Slot,units:Units,now:Boolean,narrow:Boolean) {
    private val w=slot.w
    val title=when {
        now -> "Сейчас · ${w.format("HH:mm")}"
        slot.day -> w.format(if(narrow) "EEE, d MMM" else "EEEE, d MMMM").replaceFirstChar { it.uppercase() }
        else -> w.format(if(narrow) "d.MM · HH:mm" else "EE, d MMM · HH:mm") + "–" +
            w.time.plusHours(slot.span.toLong()).format(clock)
    }
    private val wind="${w.direction.arrow()} ${units.windText(w.speed)}"
    private val rain=units.rainText(w.mm)
    private val chance=w.chance?.let { if(slot.span>1) " · макс. $it%" else " · $it%" }.orEmpty()
    val details="$wind   Влажн. ${w.humidity.number()}%   $rain$chance"
    val brief="${units.reading(Metric.TEMP,slot)}   $wind   $rain"
    companion object { private val clock=DateTimeFormatter.ofPattern("HH:mm") }
}

@Composable
internal fun Summary(cursor:State<Int>, slots:List<Slot>, data: Forecast, expanded: Boolean,units: Units,nightColor: Color,
            icons:Int,compact:Boolean,narrow:Boolean,site:Point?,toggle: ()->Unit, select: (Int)->Unit) {
    val index=cursor.value
    val slot=slots.getOrNull(index) ?: Slot(data.now)
    val w=slot.w
    val now=index<0 || w===data.now
    val cache=remember(slots,data,units,narrow) { arrayOfNulls<SummaryText>(slots.size+1) }
    val key=if(now) slots.size else index
    val text=cache[key] ?: SummaryText(slot,units,now,narrow).also { cache[key]=it }
    val title=text.title
    if(compact && !expanded) {
        val accent=colors.primary
        Row(Modifier.fillMaxWidth().clip(rounded).background(colors.surface).clickable { toggle() }
            .padding(horizontal=14.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Canvas(Modifier.size(40.dp)) { symbol(w,center,size.width,slot.day,icons,accent,slot.fog) }
            Column(Modifier.weight(1f).padding(start=10.dp)) {
                Text("$title  ▾",fontSize=13.sp,color=accent)
                Text(text.brief,color=colors.onSurface)
            }
            if(!now) TextButton({select(-1)}) { Text("Сейчас") }
        }
        return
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
            IconButton({select(index+1)},Modifier.size(36.dp),enabled=index<slots.lastIndex) {
                Icon(Icons.Default.KeyboardArrowRight,"Вперёд",tint=colors.onSurfaceVariant)
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(units.temp(w.temp).deg(),color=colors.onSurface,fontSize=if(narrow && slot.day) 39.sp else 48.sp,fontWeight=FontWeight.Medium,letterSpacing=(-2).sp)
                    if(slot.day) Text(" / ${units.temp(slot.night).deg()}",color=nightColor,fontSize=if(narrow) 24.sp else 29.sp)
                }
                Text(if(slot.day) "День / ночь · ${slot.description()}" else "${slot.description()} · по ощущениям ${units.temp(w.feels).deg()}",
                    color=colors.onSurfaceVariant,fontSize=13.sp,lineHeight=16.sp)
            }
            val accent=colors.primary
            Canvas(Modifier.size(if(narrow) 60.dp else 76.dp)) { symbol(w,center,size.width,slot.day,icons,accent,slot.fog) }
        }
        Text(text.details,Modifier.padding(vertical=7.dp),fontSize=if(narrow) 13.sp else 14.sp,
            lineHeight=18.sp,color=colors.onSurface)
        if (expanded) {
            if(now) {
                Text("Сейчас — расчёт для выбранной точки",color=colors.onSurfaceVariant,fontSize=13.sp)
                if(site!=null && epoch()-site.t in 0..10800) {
                    val distance=site.km?.let { if(units.miles) "${(it/1.609344).fmt()} ми" else "${it.fmt()} км" }
                    Text(listOfNotNull(site.siteName(),distance).joinToString(" · "),color=colors.primary,fontSize=13.sp)
                    Text(listOfNotNull("Замер ${site.t.local(w.time.zone)}",site.temp?.let { units.temp(it).deg() },
                        site.wind?.let { units.windText(it) }).joinToString(" · "),color=colors.onSurface,fontSize=14.sp)
                }
            }
            WeatherDetails(w,slot.day,units)
        }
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

private enum class SettingsPage(val title:String) {
    HOME("Настройки"),MAIN("Главный экран"),MODELS("Модели и точность"),
    GRAPH("Графики"),STYLE("Стиль"),UNITS("Единицы"),DATA("Данные")
}

@Composable
private fun SettingsMenu(go:(SettingsPage)->Unit,widgets:()->Unit,backup:()->Unit,about:()->Unit,
                         demo:Boolean,setDemo:(Boolean)->Unit) {
    @Composable fun item(title:String,detail:String="",action:()->Unit) {
        Row(Modifier.fillMaxWidth().clickable(onClick=action).padding(horizontal=14.dp,vertical=8.dp)
            .heightIn(min=34.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title,fontSize=16.sp,lineHeight=21.sp)
                if(detail.isNotEmpty()) Text(detail,fontSize=13.sp,lineHeight=17.sp,color=colors.onSurfaceVariant)
            }
            Icon(Icons.Default.KeyboardArrowRight,null,tint=colors.primary)
        }
    }
    @Composable fun page(p:SettingsPage,detail:String) = item(p.title,detail) { go(p) }
    Surface(shape=rounded) {
        Column {
            page(SettingsPage.MAIN,"Сводка и жесты")
            page(SettingsPage.MODELS,"Прогнозы и наблюдения")
            page(SettingsPage.GRAPH,"Режим, строки и показатели")
            page(SettingsPage.DATA,"Солнце, Луна, воздух и другие показатели")
        }
    }
    Surface(shape=rounded) {
        Column {
            page(SettingsPage.STYLE,"Тема, цвета, значки и профили")
            page(SettingsPage.UNITS,"Температура, ветер, давление и осадки")
            item("Виджеты",action=widgets)
        }
    }
    Surface(shape=rounded) {
        Column {
            item("Резервная копия",action=backup)
            item("О приложении","Справка, обновления и контакты",about)
            Box(Modifier.padding(horizontal=14.dp)) { Toggle("Деморежим",demo,setDemo) }
        }
    }
    Text("Данные © Open-Meteo · CC BY 4.0",Modifier.padding(start=10.dp),fontSize=12.sp,color=colors.onSurfaceVariant)
}

@Composable
private fun Controls(page:SettingsPage,hourly:Boolean,opt:Options,dark:Boolean,features:Features,
                     update:(Features)->Unit,change:(Options)->Unit) {
    Column(Modifier.fillMaxWidth().clip(rounded).background(colors.surface).padding(10.dp)) {
        when(page) {
            SettingsPage.STYLE -> {
                StylePanel(opt.style,dark) { change(opt.copy(style=it)) }
                StyleProfiles(opt.style) { change(opt.copy(style=it)) }
            }
            SettingsPage.GRAPH -> {
                var tab by remember { mutableIntStateOf(0) }
                Choices(listOf("Режим","Строки","Показатели"),tab) { tab=it }
                when(tab) {
                    0 -> GraphPanel(hourly,opt,change)
                    1 -> RowPanel(opt,change)
                    else -> FeaturePanel(FeatureGroup.GRAPH,features,update)
                }
            }
            SettingsPage.UNITS -> UnitPanel(opt.style.units) { change(opt.copy(style=opt.style.copy(units=it))) }
            SettingsPage.MAIN -> FeaturePanel(FeatureGroup.MAIN,features,update)
            SettingsPage.MODELS -> FeaturePanel(FeatureGroup.MODELS,features,update)
            SettingsPage.DATA -> FeaturePanel(FeatureGroup.DATA,features,update)
            SettingsPage.HOME -> Unit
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
