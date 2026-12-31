package app.isobar.weather

import java.time.*
import kotlin.math.*

internal val modeTitles=listOf("Обычный прогноз","Лучшая модель","Комбинированный прогноз","Умный прогноз")
internal val strategies=modeTitles+listOf("Open-Meteo","Медиана","Лучшая до поправки","Умный до поправки")
internal data class Pick(val weather:Weather,val used:Map<Field,Advice> = emptyMap(),
    val reasons:Map<Field,String> = emptyMap(),val raw:Double?=weather.temp,val context:String="")

internal fun Weather.skyCode()=clouds?.let { when { it<13 -> 0; it<38 -> 1; it<88 -> 2; else -> 3 } }
    ?: code?.takeIf { it in 0..3 }

// Wind, precipitation and their dependent fields travel together, including missing values.
internal fun combineFields(base:Weather,thermal:Weather?,temp:Double?,wind:Weather?,sky:Weather?,wet:Weather?):Weather {
    val air=wind ?: base
    val rain=wet ?: base
    val cloud=sky ?: base
    val heat=thermal ?: base
    val code=when {
        rain.code!=null && rain.code>=45 -> rain.code
        (rain.mm ?: 0.0)>=.1 -> 100
        else -> cloud.skyCode() ?: rain.code
    }
    val feels=if(temp==heat.temp && air.speed==heat.speed && heat.humidity==base.humidity) heat.feels else null
    return base.copy(temp=temp,feels=feels,clouds=cloud.clouds,code=code,mm=rain.mm,chance=rain.chance,
        speed=air.speed,gust=air.gust,direction=air.direction,snowfall=rain.snowfall,liquid=rain.liquid)
}

internal fun activeSource(rows:List<Point>,pref:String,now:Long):String? {
    if(pref=="#") return pref
    val id=stations(rows,now).firstOrNull { now-it.t<=10800 && (pref.isEmpty() || pref=="+" || pref==it.id) }?.id
    return if(pref=="+" && id!=null) "+$id" else id
}

internal fun String?.reference(f:Field)=if(this?.startsWith("+@")==true)
    if(f==Field.SKY || f.precip) "#" else drop(1) else this

// Only temperature can be reconstructed without inventing an event or wind direction.
internal fun Forecast.atCurrent(target:ZonedDateTime):Weather? {
    val t=target.toEpochSecond()
    if(now.time.toEpochSecond()==t) return now
    if(abs(now.time.toEpochSecond()-t)>3600) return null
    return temperatureAt(target)
}

internal fun Forecast.temperatureAt(target:ZonedDateTime):Weather? {
    val t=target.toEpochSecond()
    val start=Math.floorDiv(t,3600L)*3600
    val a=byTime[start]?.temp ?: return null
    val b=if(t==start) a else byTime[start+3600]?.temp ?: return null
    return Weather(target,a+(b-a)*(t-start)/3600.0,null,null,null,null,null,null,null,null,null)
}

internal class ForecastEngine(private val original:PersonalResult,private val primary:ForecastModel,
    private val reports:Map<ForecastModel,Report>,rows:List<Point>,val station:String?,
    val now:Long,private val adjust:Boolean,days:Int,loader:((Int)->List<Point>)?=null) {
    private val advisors=mutableMapOf<String?,Advisor>()
    private val advisorFor:(Field)->Advisor={ f ->
        val id=station.reference(f)
        advisors.getOrPut(id) { Advisor(rows,id,reports.keys.toList(),now,primary,days,loader) }
    }
    private val siteLabel=stations(rows,now).find { it.id==station.reference(Field.TEMP) }?.siteName()
    private val localBias by lazy {
        val site=rows.filter { it.id==station.reference(Field.TEMP) && it.temp!=null && it.issued<=now }.sortedBy { it.t }
        val offsets=rows.filter { it.id=="#" && it.temp!=null && it.issued<=now }.mapNotNull { p ->
            nearest(site,p.t)?.let { it.t to (it.temp!!-p.temp!!) }
        }.distinctBy { it.first }
        val n=offsets.map { it.first.date(original.forecast.now.time.zone) }.distinct().size
        if(n>=7 && offsets.size>=30) (offsets.map { it.second }.median()*n/(n+14.0)).coerceIn(-3.0,3.0) else null
    }
    private val age=reports.mapValues { (now-it.value.stamp/1000)/3600.0 }
    private val cache=mutableMapOf<Pair<Long,Boolean>,Frame>()
    val forecast get()=original.forecast
    val issue get()=when {
        station==null -> "Нет свежей станции. Проверьте источник в «Подборе»."
        primary !in reports -> "Основной прогноз устарел."
        reports.size<2 -> "Нужно обновить хотя бы две модели."
        else -> ""
    }
    fun frame(w:Weather):Frame {
        val current=w===forecast.now
        return cache.getOrPut(w.time.toEpochSecond() to current) { Frame(w,current) }
    }
    inner class Frame(val w:Weather,private val current:Boolean) {
        private val t=w.time.toEpochSecond()
        private val lead=if(current) 0 else ratingLead(t-now)
        private val samples=reports.mapNotNull { (m,r) ->
            val value=if(current) r.forecast.atCurrent(w.time) else r.forecast.byTime[t]
            value?.let { m to it }
        }.toMap()
        private val temps=samples.mapNotNull { (m,s)->s.temp?.let { m to it } }.toMap()
        val spread get()=if(temps.size>=2) temps.values.max()-temps.values.min() else null
        private val choices=mutableMapOf<Field,Choice>()
        private fun choice(f:Field)=choices.getOrPut(f) {
            when {
                issue.isNotEmpty() -> Choice(null,issue)
                lead==null -> Choice(null,"Вне срока подбора")
                else -> advisorFor(f).select(lead,f,w.time,samples.filterValues {
                    when(f) { Field.SKY -> it.clouds;Field.RAIN -> it.mm;Field.WIND -> it.speed;else -> it.temp }!=null
                }.keys)
            }
        }
        private val smart by lazy { blend(choice(Field.TEMP),temps,age) }
        private val picks=mutableMapOf<Int,Pick>()
        fun pick(mode:Int):Pick=picks.getOrPut(mode) {
            if(mode==0 || lead==null || issue.isNotEmpty()) return@getOrPut Pick(w)
            val used=mutableMapOf<Field,Advice>()
            val reasons=mutableMapOf<Field,String>()
            val mix=if(mode==3) smart else null
            for(f in if(mode==1) listOf(Field.TEMP) else factors) {
                val c=choice(f)
                var a=if(f==Field.TEMP && mix!=null) mix.advice else c.advice
                if(mode==1 && current && a!=null && reports[a.source]?.forecast?.now?.time?.toEpochSecond()!=t) {
                    reasons[f]="Для замены всего прогноза нужно совпадение времени. Обновите все модели."
                    continue
                }
                if(f==Field.TEMP && adjust && station?.startsWith("+")==true) a=a?.copy(bias=localBias ?: 0.0)
                if(a!=null) used[f]=a
                reasons[f]=if(a==null) c.why else buildString {
                    append(if(a.contributors.size>1) a.contributors.entries.joinToString { "${it.key.label} ${(it.value*100).roundToInt()}%" } else a.source.label)
                    append(" · ${leadLabel(lead)} · ${a.count} проверок за ${a.days} дн.")
                    if(a.archive) append(" · архив")
                    if(f==Field.TEMP && adjust) append(" · поправка ${(-a.bias).fmt()} °C")
                }
            }
            val c=choice(Field.TEMP)
            val context=buildString {
                append("Температура на ${w.time.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))}: ${temps.size} из ${reports.size} моделей.")
                val interpolated=temps.keys.filter { current && reports.getValue(it).forecast.now.time.toEpochSecond()!=t }
                if(interpolated.isNotEmpty()) append(" По часовым данным: ${interpolated.joinToString { it.label }}.")
                if(adjust && station?.startsWith("+")==true && localBias==null) append(" Для поправки нужны 30 пар термометр / станция за 7 дат.")
                if(c.members.isEmpty()) return@buildString
                append("\n")
                val block=w.time.hour/6*6
                append("Температура · в интервале $block–${block+6} ч: ${c.localCount} из ${c.count} проверок.")
                append(" Все кандидаты ошибались в одну сторону в ${c.sameSide} случаях.")
                append("\nЗагружены: ")
                append(c.members.joinToString { "${it.model.label} ${(reports.getValue(it.model).stamp/1000).local(w.time.zone)}" })
            }
            if(used.isEmpty()) return@getOrPut Pick(w,reasons=reasons,context=context)
            fun sample(f:Field)=samples[used[f]?.source]
            val heat=sample(Field.TEMP)
            val raw=mix?.temp ?: heat?.temp ?: w.temp
            val temp=raw?.minus(if(adjust) used[Field.TEMP]?.bias ?: 0.0 else 0.0)
            if(mode==1 && heat!=null) {
                val value=if(raw==temp) heat else heat.copy(temp=temp,feels=null)
                Pick(value,factors.associateWith { used.getValue(Field.TEMP) },reasons,raw,context)
            } else Pick(combineFields(w,heat,temp,sample(Field.WIND),sample(Field.SKY),sample(Field.RAIN)),used,reasons,raw,context)
        }
        fun variants():List<Weather?> {
            val p=(0..3).map { pick(it) }
            val median=temps.values.takeIf { it.size>=2 }?.toList()?.median()
            return p.map { it.weather }+listOf(samples[ForecastModel.AUTO],median?.let { w.copy(temp=it) },
                if(adjust) w.copy(temp=p[1].raw) else null,if(adjust) w.copy(temp=p[3].raw) else null)
        }
        fun trace():String=(1..3).joinToString(";") { mode ->
            val p=pick(mode)
            factors.joinToString("/") { f ->
                val a=p.used[f]
                if(a==null) (if(t in original.filled) "AUTO" else primary.name)+":"+(p.reasons[f] ?: "основная")
                else a.contributors.entries.joinToString("+") { "${it.key.name}:${(it.value*100).roundToInt()}" }+
                    if(a.archive) "*" else ""
            }
        }
        fun sources()=samples.keys.joinToString(",") { "${it.name}:${reports.getValue(it).stamp/1000}" }
    }
    fun result(mode:Int):PersonalResult {
        if(mode==0 || issue.isNotEmpty()) return original.copy(problem=issue)
        val current=frame(forecast.now).pick(mode)
        val hours=mutableMapOf<Long,Map<Field,Advice>>()
        val why=mutableMapOf<Long,Map<Field,String>>()
        val contexts=mutableMapOf<Long,String>()
        val values=forecast.hours.map { w ->
            val p=frame(w).pick(mode)
            val t=w.time.toEpochSecond()
            if(p.used.isNotEmpty()) hours[t]=p.used
            if(p.reasons.isNotEmpty()) why[t]=p.reasons
            if(p.context.isNotBlank()) contexts[t]=p.context
            p.weather
        }
        return original.copy(forecast=Forecast(current.weather,values),current=current.used,hours=hours,mixed=mode>=2,
            reasons=why,currentReasons=current.reasons,contexts=contexts,currentContext=current.context,
            factSource=if(station=="#") "Мои отметки" else (siteLabel ?: "Станция ${station?.removePrefix("+")?.drop(1)}")+
                if(station?.startsWith("+")==true) " + мои отметки" else "")
    }
}
