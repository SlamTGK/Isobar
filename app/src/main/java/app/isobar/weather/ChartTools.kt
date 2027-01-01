package app.isobar.weather

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*

@Composable
internal fun ModeMenu(mode:Mode,modifier:Modifier,choose:(Mode)->Unit) {
    var open by remember { mutableStateOf(false) }
    val colors=MaterialTheme.colorScheme
    Box(modifier) {
        Text("${mode.label}  ▾",Modifier.fillMaxWidth().clickable { open=true }.padding(vertical=6.dp),
            fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=colors.primary)
        DropdownMenu(open,{open=false},containerColor=lerp(colors.surface,colors.onSurface,.045f),
            shape=RoundedCornerShape(16.dp),border=BorderStroke(1.dp,colors.onSurfaceVariant.copy(alpha=.25f))) {
            Mode.entries.forEach { item ->
                DropdownMenuItem(text={ Text(item.label,color=if(item==mode) colors.primary else colors.onSurface) },
                    trailingIcon={ if(item==mode) Text("✓",color=colors.primary) },
                    onClick={ open=false; choose(item) })
            }
        }
    }
}

private enum class Tool { BAND, LAYERS, MODEL, OVERLAY, SOURCE }

internal fun graphColors(dark:Boolean)=if(dark) listOf(Color(0xffffbf62),Color(0xff6de2ad))
    else listOf(Color(0xffa24b00),Color(0xff007246))

@Composable
internal fun LayerLegend(lines:List<LayerLine>,slot:Slot,units:Units) {
    if(lines.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(horizontal=7.dp,vertical=1.dp),
        horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        lines.forEach { line ->
            val layer=line.layer
            val label=when {
                layer==GraphLayer.CHANCE -> "Шанс осадков"
                layer==GraphLayer.PRESSURE && lines.size>1 && !units.hpa -> "Давл."
                else -> layer.title
            }
            Text("● $label ${layer.reading(slot,units)}",Modifier.weight(if(layer==GraphLayer.PRESSURE) 1.3f else 1f),
                color=line.color,fontSize=12.sp,lineHeight=16.sp,fontWeight=FontWeight.Medium)
        }
    }
}

@Composable
private fun ToolIcon(tool:Tool,tint:Color) {
    Canvas(Modifier.size(23.dp)) {
        val u=size.width/24
        fun p(x:Int,y:Int)=Offset(x*u,y*u)
        fun line(a:Offset,b:Offset)=drawLine(tint,a,b,1.8f*u,StrokeCap.Round)
        when(tool) {
            Tool.BAND -> {
                val path=Path().apply {
                    moveTo(2*u,9*u); lineTo(9*u,4*u); lineTo(15*u,7*u); lineTo(22*u,3*u)
                    lineTo(22*u,14*u); lineTo(15*u,20*u); lineTo(9*u,16*u); lineTo(2*u,21*u); close()
                }
                drawPath(path,tint,alpha=.22f)
                drawPath(path,tint,style=Stroke(1.5f*u,join=StrokeJoin.Round))
            }
            Tool.LAYERS -> {
                line(p(2,8),p(12,3)); line(p(12,3),p(22,8))
                for(y in listOf(8,12,16)) {
                    line(p(2,y),p(12,y+5)); line(p(12,y+5),p(22,y))
                }
            }
            Tool.MODEL -> {
                line(p(3,8),p(21,8)); line(p(16,3),p(21,8)); line(p(16,13),p(21,8))
                line(p(3,16),p(21,16)); line(p(3,16),p(8,11)); line(p(3,16),p(8,21))
            }
            Tool.OVERLAY -> {
                line(p(2,18),p(9,9)); line(p(9,9),p(15,13)); line(p(15,13),p(22,4))
                drawLine(tint,p(2,6),p(22,20),1.7f*u,pathEffect=PathEffect.dashPathEffect(floatArrayOf(3*u,2*u)))
            }
            Tool.SOURCE -> {
                for((x,y) in listOf(4 to 12,12 to 4,20 to 8))
                    line(p(x,21),p(x,y))
            }
        }
    }
}

@Composable
internal fun ChartTools(model:ScreenModel,features:Features,metric:Metric,past:Boolean,showTemperature:Boolean,
                        sources:List<ThermalSource>,cursor:State<Int>,source:ForecastModel?,overlayCaption:String?,overlayColor:Color,
                        layers:List<GraphLayer>,
                        toggleFeature:(Feature)->Unit,setLayers:(List<GraphLayer>)->Unit,
                        openOverlay:()->Unit,openSources:()->Unit) {
    val colors=MaterialTheme.colorScheme
    val live=!model.demoMode && !past
    val base=model.selectedModel
    var menu by remember { mutableStateOf<Tool?>(null) }
    val band=Feature.BAND in features
    val marked=temperatureTools.any { it in features }
    Row(Modifier.fillMaxWidth().padding(top=4.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
        @Composable fun ButtonItem(tool:Tool,label:String,description:String,active:Boolean=false,
                                   enabled:Boolean=true,action:()->Unit) {
            val tint=when {
                !enabled -> colors.onSurfaceVariant.copy(alpha=.5f)
                active && tool==Tool.OVERLAY -> overlayColor
                active -> colors.primary
                else -> colors.onSurfaceVariant
            }
            val weight=when(tool) {
                Tool.LAYERS -> .82f
                Tool.MODEL -> .9f
                Tool.OVERLAY -> 1.12f
                Tool.SOURCE -> 1.16f
                else -> 1f
            }
            BoxWithConstraints(Modifier.weight(weight)) {
                val compact=maxWidth.value/LocalDensity.current.fontScale<68f*weight
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                    .background(if(active) tint.copy(alpha=.12f) else Color.Transparent)
                    .clickable(enabled=enabled,onClick=action).semantics {
                        contentDescription=description
                        if(tool==Tool.BAND) stateDescription=if(active) "Включён" else "Выключен"
                    }.heightIn(min=48.dp).padding(vertical=3.dp),
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                    ToolIcon(tool,tint)
                    Text(label,fontSize=if(compact) 11.sp else 12.sp,lineHeight=15.sp,color=tint,fontWeight=FontWeight.Medium,
                        textAlign=TextAlign.Center)
                }
                if(tool==Tool.MODEL) DropdownMenu(menu==tool,{menu=null},containerColor=lerp(colors.surface,colors.onSurface,.045f),
                    shape=RoundedCornerShape(16.dp),border=BorderStroke(1.dp,colors.onSurfaceVariant.copy(alpha=.25f)),
                    modifier=Modifier.width(242.dp)) {
                    Text("Основная модель",Modifier.padding(horizontal=16.dp,vertical=4.dp),fontWeight=FontWeight.Bold)
                    Text("Режим подбора сохранится. Модель также используется для виджетов и предупреждений.",
                        Modifier.padding(horizontal=16.dp,vertical=4.dp),fontSize=13.sp,lineHeight=17.sp,color=colors.onSurfaceVariant)
                    model.availableModels(features).forEach { item ->
                        DropdownMenuItem(text={Text(item.label,color=if(item==base) colors.primary else colors.onSurface)},
                            trailingIcon={if(item==base) Text("✓",color=colors.primary)},
                            onClick={
                                menu=null
                                if(item!=base) model.refresh(mode=item)
                            })
                    }
                }
            }
        }
        if(live && showTemperature) ButtonItem(Tool.BAND,"Коридор",Feature.BAND.title,band) { toggleFeature(Feature.BAND) }
        ButtonItem(Tool.LAYERS,if(layers.isEmpty()) "Слои" else "Слои · ${layers.size}",
            "Линии и отметки графика",layers.isNotEmpty() || marked) { menu=Tool.LAYERS }
        if(live) ButtonItem(Tool.MODEL,"Модель","Основная модель: ${base.label}",enabled=!model.loading) { menu=Tool.MODEL }
        if(overlayCaption!=null) ButtonItem(Tool.OVERLAY,overlayCaption,"Наложить прогноз",source!=null,action=openOverlay)
        if(sources.isNotEmpty()) {
            val name by remember(sources,cursor) {
                derivedStateOf(structuralEqualityPolicy()) { sources[cursor.value.coerceAtLeast(0)].models.sourceTitle() }
            }
            ButtonItem(Tool.SOURCE,name,"Источники температуры: $name",action=openSources)
        }
    }
    if(menu==Tool.LAYERS) {
        var tab by remember { mutableIntStateOf(0) }
        AlertDialog({menu=null},containerColor=colors.surface,title={ Text("Слои графика") },
            text={Column {
                Choices(listOf("Линии","Температура"),tab) { tab=it }
                key(tab) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        if(tab==0) LineChoices(metric,layers,setLayers)
                        else temperatureTools.forEach { item ->
                            Toggle(item.title,item in features) { toggleFeature(item) }
                            val hint=when {
                                !live && item in listOf(Feature.PREVIOUS,Feature.DISAGREEMENT) -> "Доступно в прогнозе города."
                                item==Feature.PREVIOUS && !model.hasPreviousUpdate() -> "Появится после следующего обновления этой модели."
                                else -> item.graphHint()
                            }
                            Text(hint,fontSize=12.sp,lineHeight=16.sp,color=colors.onSurfaceVariant)
                        }
                    }
                }
            }},confirmButton={TextButton({menu=null}) { Text("Готово") }},
            dismissButton={TextButton({
                if(tab==0) setLayers(emptyList()) else temperatureTools.filter { it in features }.forEach(toggleFeature)
            },enabled=if(tab==0) layers.isNotEmpty() else marked) { Text("Убрать все") }})
    }
}

@Composable
private fun LineChoices(metric:Metric,layers:List<GraphLayer>,setLayers:(List<GraphLayer>)->Unit) {
    val colors=MaterialTheme.colorScheme
    Text("До двух линий поверх основного графика. Выберите столбец, чтобы увидеть значения.",
        fontSize=14.sp,lineHeight=19.sp)
    GraphLayer.entries.forEach { item ->
        val selected=item in layers
        val duplicate=item.metric==metric
        val enabled=selected || (!duplicate && layers.size<GraphLayer.LIMIT)
        Row(Modifier.fillMaxWidth().clickable(enabled=enabled) { setLayers(if(selected) layers-item else layers+item) },
            verticalAlignment=Alignment.CenterVertically) {
            Checkbox(selected,null,Modifier.size(48.dp),enabled=enabled)
            Text(item.title+if(duplicate) " · основной график" else "",fontSize=15.sp,
                color=if(enabled) colors.onSurface else colors.onSurfaceVariant.copy(alpha=.65f))
        }
    }
}
