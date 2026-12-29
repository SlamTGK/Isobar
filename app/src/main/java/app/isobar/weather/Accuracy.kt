package app.isobar.weather

import kotlin.math.*

internal const val MONTH=30*86400L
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
    val flags:Int?=null,val wind:Double?=null,val chance:Int?=null,val km:Double?=null) {
    fun encode()=listOf(temp,sky,rain,strength,flags,wind,chance,km).joinToString("|"){it?.toString().orEmpty()}
    companion object {
        fun decode(id:String,t:Long,lead:Int,issued:Long,v:String):Point {
            val a=v.split('|')
            fun number(i:Int)=a[i].takeIf { it.isNotEmpty() }?.toDouble()?.also { require(it.isFinite()) }
            fun int(i:Int)=a[i].takeIf { it.isNotEmpty() }?.toInt()
            return Point(id,t,lead,issued,number(0),int(1),int(2),int(3),int(4),number(5),int(6),number(7))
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
    val sky=code?.takeIf { it in 0..3 }
        ?: clouds?.let { when { it<13 -> 0; it<38 -> 1; it<88 -> 2; else -> 3 } }
    val flags=code?.let { (if(it==45 || it==48) 1 else 0) or (if(it in listOf(95,96,99)) 2 else 0) or
        (if((speed ?: 0.0)>=15) 4 else 0) or (if(kind==3 && (speed ?: 0.0)>=15) 8 else 0) }
    return Point(m.name,time.toEpochSecond(),lead,issued,temp,sky,kind,level,flags,speed,chance)
}

internal fun snapshots(reports:Map<ForecastModel,Report>)=reports.flatMap { (m,r) ->
    val issued=r.stamp/1000
    horizons.drop(1).mapNotNull { lead ->
        val start=issued+lead*3600L
        r.forecast.hours.firstOrNull { it.time.toEpochSecond() in start until start+3600 }?.point(m,lead,issued)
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
    WIND("Ветер"),FOG("Туман"),STORM("Гроза"),GALE("Сильный ветер"),BLIZZARD("Снег с ветром ≥15 м/с"),CHANCE("Вероятность")
}
internal fun Point.value(field:Field):Double?=when(field) {
    Field.TEMP -> temp
    Field.WIND -> wind
    Field.SKY -> sky?.toDouble()
    Field.RAIN,Field.CHANCE -> rain?.let { if(it==0) 0.0 else 1.0 }
    Field.TYPE -> rain?.toDouble()
    Field.LEVEL -> strength?.toDouble()
    else -> if(id!="#" && wind==null && field in listOf(Field.GALE,Field.BLIZZARD)) null else
        flags?.let { if(it and (1 shl (field.ordinal-Field.FOG.ordinal))!=0) 1.0 else 0.0 }
}
internal data class Check(val t:Long,val predicted:Double,val actual:Double) {
    val delta get()=predicted-actual
}
internal data class Rank(val model:ForecastModel,val pairs:List<Check>,val field:Field) {
    val error=pairs.map { abs(it.delta) }.average()
    val bias=pairs.map { it.delta }.average()
    val hits=pairs.count { it.predicted==1.0 && it.actual==1.0 }
    val missed=pairs.count { it.predicted==0.0 && it.actual==1.0 }
    val falseAlarm=pairs.count { it.predicted==1.0 && it.actual==0.0 }
    fun percent(limit:Double)=100.0*pairs.count { abs(it.delta)<=limit+1e-8 }/pairs.size
    val loss=when(field) {
        Field.CHANCE -> pairs.map { it.delta*it.delta }.average()
        Field.TEMP,Field.WIND -> error
        Field.RAIN,Field.FOG,Field.GALE,Field.STORM,Field.BLIZZARD -> 1.0-hits.toDouble()/max(1,hits+missed+falseAlarm)
        else -> 1-percent(0.0)/100
    }
}

internal fun ranking(points:List<Point>,observations:List<Point>,lead:Int,now:Long,field:Field,
                     models:List<ForecastModel>):List<Rank> {
    val window=now-MONTH..now
    val obs=observations.filter { it.t in window && it.value(field)!=null && (field!=Field.TYPE || it.rain in 1..6) }
        .sortedBy { it.t }
    if(obs.isEmpty()) return emptyList()
    val groups=points.filter { it.t in window && it.lead==lead &&
        (lead==0 || it.t-it.issued in abs(lead)*3600L until (abs(lead)+1)*3600L) }.groupBy { it.id }
    val perModel=models.associateWith { m ->
        val rows=groups[m.name].orEmpty().sortedBy { it.t }
        val checks=mutableMapOf<Long,Check>()
        val used=mutableSetOf<Long>()
        for(o in obs) {
            val tolerance=if(o.id=="#") 1800L else 900L
            // Hourly precipitation describes the interval ending at the timestamp.
            val interval=lead!=0 && o.id=="#" && field in listOf(Field.RAIN,Field.CHANCE,Field.TYPE,Field.LEVEL)
            val p=when {
                lead==0 && o.id=="#" -> rows.lastOrNull { it.issued<=o.t && abs(it.t-o.t)<=tolerance }
                interval -> {
                    val i=rows.binarySearchBy(o.t) { it.t }
                    rows.getOrNull(if(i>=0) i else -i-1)?.takeIf { it.t-o.t<3600 }
                }
                else -> nearest(rows,o.t,tolerance)
            }
            if(p==null || (p.issued>o.t && (lead!=0 || o.id=="#"))) continue
            if(!interval && nearest(obs,p.t,tolerance)?.t!=o.t && lead!=0) continue
            val pred=if(field==Field.CHANCE) p.chance?.div(100.0) else p.value(field)
            if(pred!=null && used.add(p.t)) checks[o.t]=Check(o.t,pred,o.value(field)!!)
        }
        checks
    }.filterValues { it.isNotEmpty() }
    val common=perModel.values.map { it.keys.toSet() }.reduceOrNull { a,b -> a.intersect(b) }.orEmpty()
    if(common.isEmpty()) return emptyList()
    return perModel.map { (m,v) -> Rank(m,common.sorted().map { v.getValue(it) },field) }.sortedBy { it.loss }
}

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
                Field.SKY -> rank.pairs.map { listOf(100,65,25,0)[abs(it.delta).toInt()] }.average()
                else -> (1-rank.loss)*100
            }
            score*weights.getValue(rank.field)
        }
        m to total/fields.sumOf { weights.getValue(it) }
    }
    return Composite(scores.sortedByDescending { it.second },fields)
}
