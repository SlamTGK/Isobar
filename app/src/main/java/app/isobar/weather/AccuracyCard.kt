package app.isobar.weather

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import java.time.ZoneId

internal data class AccuracySnapshot(val site:Point?,val diary:Boolean,val count:Int=0,val dates:Int=0,
    val error:Double?=null) {
    fun caption(units:Units,base:ForecastModel):String = when {
        !diary && site==null -> "Нет свежих данных станции. Можно вести дневник."
        count==0 && diary -> "Для проверки запишите температуру в дневнике."
        count==0 -> "Проверок температуры: 0 из 30"
        count<30 || dates<7 -> "Проверок: ${if(count<30) "$count из 30" else "$count"} · дней: ${if(dates<7) "$dates из 7" else "$dates"}"
        error==null -> "Общих проверок: $count · у ${base.label} пока нет оценки."
        else -> {
            val delta=if(units.fahrenheit) error*1.8 else error
            "Средняя ошибка ${base.label}: ${delta.fmt()} ${units.degrees} · проверок: $count"
        }
    }
}

// Use the same common observations as Overview → Temperature → Now.
internal fun accuracySnapshot(rows:List<Point>,pref:String,now:Long,zone:ZoneId,models:List<ForecastModel>,
                             base:ForecastModel,days:Int):AccuracySnapshot {
    val id=activeSource(rows,pref,now).reference(Field.TEMP) ?: return AccuracySnapshot(null,false)
    val site=if(id=="#") null else stations(rows,now).find { it.id==id }
    val ranks=ranking(rows,rows.filter { it.id==id },0,now,Field.TEMP,models,days)
    if(ranks.size<2) return AccuracySnapshot(site,id=="#")
    val pairs=ranks.first().pairs
    return AccuracySnapshot(site,id=="#",pairs.size,pairs.map { it.t.date(zone) }.distinct().size,
        ranks.find { it.model==base }?.error)
}

@Composable
internal fun homeAccuracy(model:ScreenModel,zone:ZoneId):AccuracySnapshot? {
    val db=Journal.get(model.getApplication())
    val city=model.city
    val base=model.selectedModel
    val models=model.availableModels()
    val days=db.days(city)
    val pref=db.options.getString("station:${city.key}","").orEmpty()
    return key(city,base,pref,models,days) {
        val snapshot by produceState<AccuracySnapshot?>(null,db.revision.intValue,model.updated,zone) {
            try {
                while(true) {
                    val next=withContext(Dispatchers.IO) {
                        accuracySnapshot(db.read(city,days,0),pref,epoch(),zone,models,base,days)
                    }
                    value=next
                    val site=next.site ?: break
                    delay((site.t+10801-epoch()).coerceAtLeast(1)*1000)
                }
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { value=null }
        }
        snapshot
    }
}

@Composable
internal fun AccuracyCard(model:ScreenModel,units:Units,mode:Int,result:PersonalResult?,snapshot:AccuracySnapshot?,
                         open:(Int)->Unit) {
    val c=MaterialTheme.colorScheme
    val db=Journal.get(model.getApplication())
    val base=model.selectedModel
    val temp=result?.current?.get(Field.TEMP)
    val source=when {
        temp==null && mode!=0 -> "пока ${base.label}"
        temp==null -> base.label
        temp.contributors.size>1 -> "по ${temp.contributors.size} моделям"
        else -> temp.source.label
    }
    val manual=!db.options.getBoolean("refresh",false) && db.options.getInt("interval",0)==0
    Surface(Modifier.fillMaxWidth().clickable { open(0) },shape=RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(horizontal=15.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Точность прогнозов",Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
                IconButton({open(4)}) { Icon(Icons.Default.Settings,"Настройки точности",tint=c.primary) }
            }
            val state=if(mode==0) "Автоподбор выключен" else modeTitles[mode]
            Text("$state · $source",fontSize=14.sp,lineHeight=19.sp,color=c.primary)
            val message=when {
                model.comparing || model.loading -> "Обновляем прогнозы…"
                snapshot==null -> "Откройте подробности для проверки прогнозов."
                snapshot.site==null && !snapshot.diary && !db.options.contains("last:${model.city.key}") ->
                    "Откройте «Подробнее», чтобы найти станцию рядом."
                else -> snapshot.caption(units,base)
            }
            Text(message,modifier=Modifier.padding(top=4.dp),fontSize=13.sp,lineHeight=18.sp,color=c.onSurfaceVariant)
            if(snapshot!=null && !model.comparing && !model.loading) {
                val note=when {
                    snapshot.count>0 -> "Температура «Сейчас» · ${db.days(model.city)} дней · "+if(snapshot.diary) "дневник" else "станция"
                    snapshot.site==null -> null
                    manual -> "Сбор вручную · автосбор в настройках"
                    else -> "Сверяем со станцией автоматически"
                }
                if(note!=null) Text(note,color=c.onSurfaceVariant,fontSize=12.sp,lineHeight=17.sp)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton({open(2)}) { Text(if(mode==0) "Включить подбор" else "Изменить режим") }
                TextButton({open(0)}) { Text("Подробнее") }
            }
        }
    }
}

@Composable
internal fun AccuracyInvite(enable:()->Unit,hide:()->Unit) {
    var confirm by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(22.dp)) {
        Row(Modifier.padding(start=14.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("Точность прогнозов",Modifier.weight(1f),fontSize=15.sp)
            TextButton({confirm=true}) { Text("Включить") }
            IconButton(hide) { Icon(Icons.Default.Close,"Скрыть предложение") }
        }
    }
    if(confirm) AlertDialog({confirm=false},title={Text("Проверять прогнозы?")},text={
        Text("Изобара сравнит прогнозы с погодой на станции или вашими отметками. История останется на телефоне.\n\nПри открытии раздела загружаются прогнозы нескольких моделей и наблюдения. Район города передаётся в NOAA. Фоновый сбор включается отдельно.\n\nЗатем можно выбрать режим подбора для города.",
            Modifier.verticalScroll(rememberScrollState()))
    },confirmButton={TextButton(enable) { Text("Включить") }},
        dismissButton={TextButton({confirm=false}) { Text("Отмена") }})
}
