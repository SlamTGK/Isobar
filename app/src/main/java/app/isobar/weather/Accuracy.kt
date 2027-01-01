package app.isobar.weather

import kotlin.math.*

internal const val MONTH=30*86400L
internal const val YEAR=365*86400L
internal val historyPeriods=listOf(7,14,30,90,365)
internal val personalLeads=listOf(6)+(1..15).map { it*24 }
internal val horizons=listOf(0,1,3)+personalLeads
internal fun leadLabel(hours:Int)=when {
    hours==0 -> "Сейчас"
    abs(hours)<=48 -> "${abs(hours)} ч"
    else -> "${abs(hours)/24} сут."
}
internal fun epoch()=System.currentTimeMillis()/1000

// Sources: model name, @ICAO or # (personal). Negative leads are historical runs.
internal data class Point(val id:String,val t:Long,val lead:Int=0,val issued:Long=t,
    val temp:Double?=null,val sky:Int?=null,val rain:Int?=null,val strength:Int?=null,
    val flags:Int?=null,val wind:Double?=null,val chance:Int?=null,val km:Double?=null,
    val mm:Double?=null,val fullHour:Boolean=false,val suggested:Int=0,val gust:Double?=null,
    val instantRain:Int?=null,val instantLevel:Int?=null,val stationName:String?=null,
    val rainEnd:Long?=null) {
    // Earlier diaries explicitly showed a UTC-aligned interval. Keep that interval
    // when editing or importing them, even if the provider uses a different grid.
    val completedHour get()=rainEnd ?: t/3600*3600
    fun encode()=listOf(temp,sky,rain,strength,flags,wind,chance,km,mm,if(fullHour) 1 else 0,suggested,gust)
        .joinToString("|"){it?.toString().orEmpty()} + when {
            id.startsWith("@") -> "|${instantRain ?: ""}|${instantLevel ?: ""}|${stationName.orEmpty().replace('|',' ')}"
            id=="#" && rainEnd!=null -> "|$rainEnd"
            else -> ""
        }
    companion object {
        fun decode(id:String,t:Long,lead:Int,issued:Long,v:String):Point {
            val a=v.split('|')
            require(a.size==8 || a.size==12 || a.size==15 && id.startsWith("@") || a.size==13 && id=="#")
            fun number(i:Int)=a.getOrNull(i)?.takeIf { it.isNotEmpty() }?.toDouble()?.also { require(it.isFinite()) }
            fun int(i:Int)=a.getOrNull(i)?.takeIf { it.isNotEmpty() }?.toInt()
            require(int(9) in listOf(null,0,1))
            return Point(id,t,lead,issued,number(0),int(1),int(2),int(3),int(4),number(5),int(6),number(7),
                number(8),int(9)==1,int(10) ?: 0,number(11),if(a.size==15) int(12) else null,int(13),
                a.getOrNull(14)?.ifBlank { null },if(a.size==13) a[12].toLong() else null)
        }
    }
}

internal fun Weather.point(m:ForecastModel,lead:Int,issued:Long):Point {
    val kind=when(code) {
        0,1,2,3,45,48 -> 0
        51,53,55 -> 1
        61,63,65,80,81,82 -> 2
        71,73,75,77,85,86 -> 3
        56,57,66,67 -> 5
        96,99 -> 6
        else -> null
    }
    val level=when(code) {
        51,56,61,66,71,80,85 -> 1
        53,63,73,81 -> 2
        55,57,65,67,75,82,86 -> 3
        else -> null
    }
    val sky=clouds?.let { when { it<13 -> 0; it<38 -> 1; it<88 -> 2; else -> 3 } }
        ?: code?.takeIf { it in 0..3 }
    val flags=code?.let { (if(it==45 || it==48) 1 else 0) or (if(it in listOf(95,96,99)) 2 else 0) or
        (if((speed ?: 0.0)>=15) 4 else 0) or (if(kind==3 && (speed ?: 0.0)>=15) 8 else 0) }
    val rain=when {
        mm==null -> kind
        mm<.1 -> 0
        else -> kind?.takeIf { it>0 } ?: 7
    }
    return Point(m.name,time.toEpochSecond(),lead,issued,temp,sky,rain,level.takeIf { rain!=0 },flags,speed,chance,
        mm=mm,gust=gust)
}

internal fun snapshots(reports:Map<ForecastModel,Report>)=reports.flatMap { (m,r) ->
    val issued=r.stamp/1000
    horizons.drop(1).mapNotNull { lead ->
        r.forecast.byTime[r.forecast.leadTime(issued,lead)]?.point(m,lead,issued)
    } + r.forecast.now.point(m,0,issued)
}

internal fun nearest(sorted:List<Point>,t:Long,tolerance:Long=900):Point? {
    val i=sorted.binarySearchBy(t){it.t}
    if(i>=0) return sorted[i]
    return listOfNotNull(sorted.getOrNull(-i-2),sorted.getOrNull(-i-1))
        .minByOrNull { abs(t-it.t) }?.takeIf { abs(t-it.t)<=tolerance }
}

internal enum class Field(val label:String) {
    TEMP("Температура"),SKY("Облачность"),RAIN("Осадки"),TYPE("Вид осадков"),LEVEL("Сила осадков"),
    WIND("Ветер"),FOG("Туман"),STORM("Гроза"),GALE("Сильный ветер"),BLIZZARD("Снег с ветром ≥15 м/с"),CHANCE("Вероятность"),
    GUST("Порывы"),AMOUNT("Осадки, мм")
}
internal val Field.precip get()=this==Field.RAIN || this==Field.TYPE || this==Field.LEVEL || this==Field.CHANCE || this==Field.AMOUNT
internal val Field.numeric get()=this==Field.TEMP || this==Field.WIND || this==Field.GUST || this==Field.AMOUNT
internal val Field.event get()=this==Field.RAIN || this in Field.FOG..Field.BLIZZARD
internal fun Point.value(field:Field):Double?=when(field) {
    Field.TEMP -> temp
    Field.WIND -> wind
    Field.SKY -> sky?.toDouble()
    Field.RAIN -> rain?.let { if(it==0) 0.0 else 1.0 }
    Field.CHANCE -> mm?.let { if(it>.1) 1.0 else 0.0 }
    Field.AMOUNT -> mm
    Field.GUST -> gust
    Field.TYPE -> rain?.toDouble()
    Field.LEVEL -> strength?.toDouble()
    else -> if(id!="#" && wind==null && field in listOf(Field.GALE,Field.BLIZZARD)) null else
        flags?.let { if(it and (1 shl (field.ordinal-Field.FOG.ordinal))!=0) 1.0 else 0.0 }
}
internal data class Check(val t:Long,val predicted:Double,val actual:Double,val observed:Long=t,
    val received:Long=observed,val issued:Long?=null) {
    val delta get()=predicted-actual
}
internal data class Rank(val model:ForecastModel,val pairs:List<Check>,val field:Field) {
    val error=pairs.map { abs(it.delta) }.average()
    val bias=pairs.map { it.delta }.average()
    val hits=pairs.count { it.predicted==1.0 && it.actual==1.0 }
    val missed=pairs.count { it.predicted==0.0 && it.actual==1.0 }
    val falseAlarm=pairs.count { it.predicted==1.0 && it.actual==0.0 }
    val hasScore get()=!field.event || hits+missed+falseAlarm>0
    val wetEpisodes by lazy { pairs.wetEpisodes() }
    fun percent(limit:Double)=100.0*pairs.count { abs(it.delta)<=limit+1e-8 }/pairs.size
    val loss=when(field) {
        Field.CHANCE -> pairs.map { it.delta*it.delta }.average()
        Field.TEMP,Field.WIND,Field.GUST,Field.AMOUNT -> error
        Field.SKY -> pairs.map { skyLoss(it.delta) }.average()
        Field.RAIN,Field.FOG,Field.GALE,Field.STORM,Field.BLIZZARD -> 1.0-hits.toDouble()/max(1,hits+missed+falseAlarm)
        else -> 1-percent(0.0)/100
    }
}

// Only split an episode on a verified dry interval. A gap may hide continued rain.
internal fun List<Check>.wetEpisodes():Int {
    var wet=false
    return sortedBy { it.t }.count {
        val start=!wet && it.actual==1.0
        wet=it.actual==1.0
        start
    }
}

internal fun skyLoss(delta:Double)=when(abs(delta).toInt()) {0->0.0;1->.35;2->.75;else->1.0}

// A note about a completed hour describes its precipitation only. Other fields
// always belong to the instant of measurement. Never turn a dry instant into a dry hour.
internal class Facts(observations:List<Point>,val field:Field,val now:Long,val current:Boolean=false) {
    private val interval=field.precip && !current
    private val obs=observations.map {
        if(current && field.precip && it.id.startsWith("@"))
            it.copy(rain=it.instantRain,strength=it.instantLevel,mm=null,fullHour=false) else it
    }.filter { o ->
        o.t<=now && o.issued<=now && o.value(field)!=null && (field!=Field.TYPE || o.rain in 1..6) &&
            !(field==Field.SKY && o.suggested and 1!=0 || field.precip && o.suggested and 2!=0) &&
            (!field.precip || if(current) !o.fullHour else o.fullHour || (o.rain ?: 0)>0 && field!=Field.CHANCE && field!=Field.AMOUNT)
    }.sortedBy { it.t }
    private val tolerance=if(obs.firstOrNull()?.id=="#") 1800L else 900L
    private val totals=mutableMapOf<Long,Map<Long,Point>>()
    private fun totalAt(t:Long):Point? {
        val offset=Math.floorMod(t,3600L)
        return totals.getOrPut(offset) {
            // A station total may be reported up to 15 minutes off the forecast
            // grid. A positive instantaneous note belongs to the hour ending next.
            val priority=compareBy<Point> { field==Field.RAIN && it.rain!=0 }.thenBy { it.fullHour }
                .thenBy { it.strength ?: 0 }.thenBy { it.t }
            buildMap {
                for(p in obs) {
                    val end=when {
                        p.id.startsWith("@") -> {
                            val nearest=hourFloor(p.t+1800,offset)
                            if(!p.fullHour || abs(p.t-nearest)>900) continue
                            nearest
                        }
                        p.fullHour -> p.completedHour
                        else -> hourFloor(p.t+3599,offset)
                    }
                    val old=get(end)
                    if(old==null || priority.compare(p,old)>0) put(end,p)
                }
            }
        }[t]
    }
    fun at(t:Long,issued:Long):Point? {
        if(t>now) return null
        if(interval) return totalAt(t)?.takeIf {
            if(it.id.startsWith("@")) issued<=minOf(t,it.t)-3600
            else issued<=t-3600
        }
        if(current) {
            val from=maxOf(issued,t-tolerance)
            val i=obs.binarySearchBy(from){it.t}
            return obs.getOrNull(if(i<0) -i-1 else i)?.takeIf { it.t<=t+tolerance }
        }
        val o=nearest(obs,t,tolerance) ?: return null
        return o.takeIf { issued<=it.t && it.t-t<1800 }
    }
}

// Compare probability against the frequency observed before each forecast.
internal fun probabilityBaseline(pairs:List<Check>,lead:Int):Pair<Double,Double>? {
    val ordered=pairs.sortedBy { it.received }
    var n=0;var wet=0.0
    val losses=mutableListOf<Pair<Double,Double>>()
    fun cutoff(p:Check)=p.issued ?: p.t-(abs(lead)+1)*3600L
    for(p in pairs.sortedBy(::cutoff)) {
        while(n<ordered.size && ordered[n].received<cutoff(p)) wet+=ordered[n++].actual
        if(n>=10) losses.add(p.delta*p.delta to (wet/n-p.actual).pow(2))
    }
    return if(losses.isEmpty()) null else losses.map { it.first }.average() to losses.map { it.second }.average()
}

internal typealias Matched=Map<ForecastModel,Map<Long,Check>>
internal fun matches(points:List<Point>,facts:Facts,lead:Int,field:Field,models:List<ForecastModel>,since:Long):Matched {
    val groups=points.filter { it.t in since..facts.now && it.lead==lead &&
        (lead==0 || it.t-it.issued in abs(lead)*3600L until (abs(lead)+1)*3600L) }.groupBy { it.id }
    return models.associateWith { m ->
        val checks=mutableMapOf<Long,Check>()
        val used=mutableSetOf<Long>()
        for(p in groups[m.name].orEmpty().sortedByDescending { it.t }) {
            val pred=(if(field==Field.CHANCE) p.chance?.div(100.0) else p.value(field)) ?: continue
            val o=facts.at(p.t,p.issued) ?: continue
            if(used.add(o.t)) checks[p.t]=Check(p.t,pred,o.value(field)!!,o.t,o.issued,p.issued)
        }
        checks
    }.filterValues { it.isNotEmpty() }
}

internal fun Matched.commonRanks(field:Field):List<Rank> {
    val first=values.minByOrNull { it.size } ?: return emptyList()
    val common=first.keys.filter { t -> values.all { it[t]?.observed==first.getValue(t).observed } }.sorted()
    if(common.isEmpty()) return emptyList()
    return map { (m,v) -> Rank(m,common.map { v.getValue(it) },field) }.sortedBy { it.loss }
}
internal fun ranking(points:List<Point>,observations:List<Point>,lead:Int,now:Long,field:Field,
                     models:List<ForecastModel>,days:Int=30):List<Rank> {
    val since=now-days*86400L
    val facts=Facts(observations.filter { it.t>=since },field,now,lead==0)
    return matches(points,facts,lead,field,models,since).commonRanks(field)
}

internal data class ErrorGroup(val title:String,val count:Int,val dates:Int,val mae:Double,val bias:Double)

// Only split the common checks already used for the ranking. A missing weather
// report is not evidence of dry conditions; the groups may overlap.
internal fun List<Check>.byConditions(zone:java.time.ZoneId,wet:Set<Long>):List<ErrorGroup> {
    val (day,night)=partition { java.time.Instant.ofEpochSecond(it.t).atZone(zone).hour in 6..17 }
    return buildList {
        fun addGroup(name:String,checks:List<Check>) {
            if(checks.isEmpty()) return
            add(ErrorGroup(name,checks.size,checks.map { it.t.date(zone) }.distinct().size,
                checks.sumOf { abs(it.delta) }/checks.size,checks.sumOf { it.delta }/checks.size))
        }
        addGroup("День · 06–18",day)
        addGroup("Ночь · 18–06",night)
        addGroup("Мороз · ниже 0 °C",this@byConditions.filter { it.actual<0 })
        addGroup("Жара · от 30 °C",this@byConditions.filter { it.actual>=30 })
        addGroup("Осадки",this@byConditions.filter { it.observed in wet })
    }
}

internal fun List<Point>.wetObservations(station:String)=asSequence().filter {
    val rain=if(it.id.startsWith("@")) it.instantRain else it.rain
    it.id==station && it.suggested and 2==0 && (rain ?: 0)>0
}.map { it.t }.toSet()

internal val weights=mapOf(Field.TEMP to 30,Field.RAIN to 30,Field.SKY to 20,Field.WIND to 10,
    Field.FOG to 5,Field.STORM to 5)
internal data class Composite(val scores:List<Pair<ForecastModel,Double>>,val fields:List<Field>)
internal fun composite(groups:List<List<Rank>>,zone:java.time.ZoneId):Composite {
    val usable=groups.filter { group ->
        val r=group.firstOrNull() ?: return@filter false
        group.size>=2 && r.pairs.size>=30 &&
            r.pairs.map { java.time.Instant.ofEpochSecond(it.t).atZone(zone).toLocalDate() }.distinct().size>=7 &&
            (r.field !in listOf(Field.RAIN,Field.FOG,Field.STORM) || r.hits+r.missed>=5)
    }
    val fields=usable.map { it.first().field }
    val common=usable.map { group -> group.map { it.model }.toSet() }.reduceOrNull { a,b -> a.intersect(b) }.orEmpty()
    if(fields.size<2 || common.size<2) return Composite(emptyList(),fields)
    val scores=common.map { m ->
        val total=usable.sumOf { group ->
            val rank=group.first { it.model==m }
            val score=when(rank.field) {
                Field.TEMP,Field.WIND -> rank.percent(2.0)
                else -> (1-rank.loss)*100
            }
            score*weights.getValue(rank.field)
        }
        m to total/fields.sumOf { weights.getValue(it) }
    }
    return Composite(scores.sortedByDescending { it.second },fields)
}
