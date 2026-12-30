package app.isobar.weather

import java.time.*
import kotlin.math.*
import kotlin.random.Random

internal data class Advice(val source:ForecastModel,val count:Int,val bias:Double,val archive:Boolean,
    val contributors:Map<ForecastModel,Double> = mapOf(source to 1.0),val days:Int=0,val gain:Double=0.0) {
    val label get()=contributors.keys.joinToString(" + ") { it.label }
}
internal data class Member(val model:ForecastModel,val cost:Double,val bias:Double,val similar:Set<ForecastModel>)
internal data class Choice(val advice:Advice?,val why:String,val members:List<Member> = emptyList(),
    val count:Int=0,val days:Int=0,val archived:Boolean=false,val localCount:Int=0,val sameSide:Int=0)

internal fun List<Double>.median():Double {
    val v=sorted()
    return (v[(v.size-1)/2]+v[v.size/2])/2
}
internal fun List<Check>.p90()=map { abs(it.delta) }.sorted()[ceil(.9*size).toInt()-1]
internal fun Long.date(zone:ZoneId)=Instant.ofEpochSecond(this).atZone(zone).toLocalDate()
internal fun Field.threshold()=when(this) {
    Field.TEMP,Field.WIND,Field.GUST -> .2
    Field.SKY -> .03
    else -> .05
}

// For CSI, each model has its own denominator (no credit for dry coincidences).
private data class Portion(val sum:Double,val n:Int) {
    fun mean()=if(n==0) 0.0 else sum/n
}
private fun portion(rows:List<Check>,field:Field):Portion {
    if(field.event) {
        val relevant=rows.filter { it.actual!=0.0 || it.predicted!=0.0 }
        return Portion(relevant.count { it.actual!=it.predicted }.toDouble(),relevant.size)
    }
    return Portion(rows.sumOf {
        when(field) {
            Field.SKY -> skyLoss(it.delta)
            Field.CHANCE -> it.delta*it.delta
            else -> abs(it.delta)
        }
    },rows.size)
}

internal data class Evidence(val gain:Double,val low:Double,val high:Double,val wins:Int,val days:Int,
    val stable:Boolean)

// Resample whole two-day blocks. Use a fixed seed so reopening the screen cannot change a decision.
internal fun evidence(base:List<Check>,candidate:List<Check>,field:Field,zone:ZoneId):Evidence {
    require(base.size==candidate.size && base.isNotEmpty())
    val a=base.groupBy { it.t.date(zone) }
    val b=candidate.groupBy { it.t.date(zone) }
    val days=a.keys.sorted()
    fun gain(x:List<Check>,y:List<Check>)=portion(x,field).mean()-portion(y,field).mean()
    val daily=days.map { gain(a.getValue(it),b.getValue(it)) }
    val blocks=days.groupBy { (it.toEpochDay()-days.first().toEpochDay())/2 }.values.map { group ->
        portion(group.flatMap { a.getValue(it) },field) to portion(group.flatMap { b.getValue(it) },field)
    }
    val rng=Random(14)
    val samples=DoubleArray(200) {
        var sx=0.0;var sy=0.0;var nx=0;var ny=0
        repeat(blocks.size) {
            val (x,y)=blocks[rng.nextInt(blocks.size)]
            sx+=x.sum;nx+=x.n;sy+=y.sum;ny+=y.n
        }
        Portion(sx,nx).mean()-Portion(sy,ny).mean()
    }.sorted()
    val delta=gain(base,candidate)
    val half=days.size/2
    val stable=days.size>=7 && base.size>=30 && delta>=field.threshold()-1e-8 && samples[9]>1e-8 &&
        daily.take(half).sum()>0 && daily.drop(half).sum()>0 &&
        (!field.event || (candidate.wetEpisodes()>=2 && candidate.count { it.actual==1.0 }>=5 &&
            b.values.count { day -> day.any { it.actual==1.0 } }>=3))
    return Evidence(delta,samples[9],samples[189],daily.count { it>1e-8 },days.size,stable)
}

private fun enough(pairs:List<Check>,zone:ZoneId)=pairs.size>=30 && pairs.map { it.t.date(zone) }.distinct().size>=7
private fun score(r:Rank,target:ZonedDateTime):Double {
    val local=r.pairs.groupBy { Instant.ofEpochSecond(it.t).atZone(target.zone) }
    var loss=r.loss
    fun blend(rows:List<Check>,k:Double) {
        if(rows.isEmpty() || r.field.event && rows.count { it.actual==1.0 }<5) return
        val days=rows.map { it.t.date(target.zone) }.distinct().size
        val w=days/(days+k)
        loss+=w*(portion(rows,r.field).mean()-loss)
    }
    val last=local.keys.maxOf { it.toEpochSecond() }
    if(local.keys.minOf { it.toEpochSecond() }<last-MONTH) {
        blend(r.pairs.filter { it.t>=last-MONTH },20.0)
        blend(local.filterKeys { it.monthValue%12/3==target.monthValue%12/3 }.values.flatten(),60.0)
    }
    blend(local.filterKeys { it.hour/6==target.hour/6 }.values.flatten(),14.0)
    return loss
}

private fun decide(ranks:List<Rank>,target:ZonedDateTime,archive:Boolean,primary:ForecastModel?=null):Choice {
    if(ranks.size<2 || !enough(ranks.first().pairs,target.zone)) return Choice(null,"Мало общих проверок")
    val costs=ranks.associate { it.model to score(it,target) }
    val order=ranks.sortedBy { costs.getValue(it.model) }
    val winner=order.first()
    val days=winner.pairs.map { it.t.date(target.zone) }.distinct().size
    fun result(a:Advice?,why:String):Choice {
        val members=if(winner.field!=Field.TEMP) emptyList() else order.map { r ->
            val similar=order.filter { p->p!=r && p.pairs.indices.all { i ->
                abs(p.pairs[i].predicted-r.pairs[i].predicted)<.2
            } }.map { it.model }.toSet()
            Member(r.model,costs.getValue(r.model),r.pairs.map { it.delta }.median(),similar)
        }
        val localCount=winner.pairs.count { Instant.ofEpochSecond(it.t).atZone(target.zone).hour/6==target.hour/6 }
        val sameSide=if(members.isEmpty()) 0 else winner.pairs.indices.count { i ->
            order.all { it.pairs[i].delta>0 } || order.all { it.pairs[i].delta<0 }
        }
        return Choice(a,why,members,winner.pairs.size,days,archive,localCount,sameSide)
    }
    if(winner.field==Field.RAIN && (winner.hits+winner.missed<5 || winner.wetEpisodes<2 ||
        winner.pairs.filter { it.actual==1.0 }.map { it.t.date(target.zone) }.distinct().size<3))
        return result(null,"Нужны два эпизода осадков с сухим интервалом и замеры осадков в три разных дня")
    // A tie between two good alternatives isn't evidence for retaining a weak baseline.
    // Without a verified baseline (e.g. best_match in the archive) require a unique leader.
    val reference=order.firstOrNull { it.model==primary }
    val rivals=if(reference!=null && reference!=winner) listOf(reference) else order.drop(1)
    var minGain=Double.MAX_VALUE
    for(other in rivals) {
        val gain=costs.getValue(other.model)-costs.getValue(winner.model)
        if(gain<winner.field.threshold()-1e-8) return result(null,"Разница неубедительна")
        val e=evidence(other.pairs,winner.pairs,winner.field,target.zone)
        if(!e.stable) return result(null,"Преимущество неустойчиво")
        minGain=min(minGain,e.gain)
    }
    val bias=winner.pairs.map { it.delta }.median()*days/(days+14.0)
    return result(Advice(winner.model,winner.pairs.size,bias.coerceIn(-3.0,3.0),archive,
        days=days,gain=minGain),"Устойчивое преимущество")
}

internal fun advice(ranks:List<Rank>,target:ZonedDateTime,archive:Boolean)=decide(ranks,target,archive).advice

internal class Advisor(rows:List<Point>,selected:String?,private val models:List<ForecastModel>,private val now:Long,
    private val primary:ForecastModel?=null,private val days:Int=30,private val loader:((Int)->List<Point>)?=null) {
    private val since=now-days*86400L
    private val byLead=rows.filter { it.t in since..now }.groupBy { it.lead }.toMutableMap()
    private val observations=byLead[0].orEmpty().filter { it.id==selected }
    private val facts=mutableMapOf<Pair<Field,Boolean>,Facts>()
    private val cache=mutableMapOf<Pair<Int,Field>,Matched>()
    private data class Key(val lead:Int,val field:Field,val allowed:Set<ForecastModel>,val season:Int,val block:Int)
    private val decisions=mutableMapOf<Key,Choice>()
    private val pools=mutableMapOf<Triple<Int,Field,Set<ForecastModel>>,List<Rank>>()
    private var lastLead=-1
    private fun matched(lead:Int,f:Field)=cache.getOrPut(lead to f) {
        val points=byLead.getOrPut(lead) { loader?.invoke(lead).orEmpty() }
        matches(points,
            facts.getOrPut(f to (lead==0)) { Facts(observations,f,now,lead==0) },lead,f,models,since)
    }
    private fun pool(lead:Int,f:Field,allowed:Set<ForecastModel>,zone:ZoneId)=pools.getOrPut(Triple(lead,f,allowed)) {
        val full=matched(lead,f).filterKeys { it in allowed }
        val most=full.values.maxOfOrNull { it.size } ?: return@getOrPut emptyList()
        val viable=full.filterValues { it.size>=max(30,ceil(most*.6).toInt()) && enough(it.values.toList(),zone) }
        val anchor=primary?.takeIf { it in viable } ?: viable.maxByOrNull { it.value.size }?.key
            ?: return@getOrPut emptyList()
        // Check rivals against the same anchor before admitting them to a common final.
        val accepted=linkedMapOf(anchor to viable.getValue(anchor))
        for((m,v) in viable.entries.sortedByDescending { it.value.size }) {
            if(m==anchor) continue
            val common=v.keys.filter { t -> accepted.values.all { it[t]?.observed==v.getValue(t).observed } }
            if(common.size>=most*.5 && enough(common.map { v.getValue(it) },zone)) accepted[m]=v
        }
        accepted.commonRanks(f)
    }
    fun select(lead:Int,f:Field,target:ZonedDateTime,allowed:Set<ForecastModel> = models.toSet()):Choice {
        val key=Key(lead,f,allowed,target.monthValue%12/3,target.hour/6)
        return decisions.getOrPut(key) {
            if(allowed.size<2) return@getOrPut Choice(null,"На одно время есть данные у ${allowed.size} из ${models.size} моделей. Обновите все модели.")
            if(lead!=lastLead) {
                // Keep only the compact decisions for earlier horizons, not a year of paired samples.
                pools.clear()
                cache.clear()
                if(loader!=null) byLead.keys.removeAll { it!=0 && abs(it)!=lead }
                lastLead=lead
            }
            val live=pool(lead,f,allowed,target.zone)
            if(live.size>=2) return@getOrPut decide(live,target,false,primary)
            if(lead==24 || lead==48) {
                val archive=pool(-lead,f,allowed,target.zone)
                if(archive.size>=2) return@getOrPut decide(archive,target,true,primary)
            }
            val pairs=matched(lead,f).filterKeys { it in allowed }.values.sortedByDescending { it.size }
            val first=pairs.firstOrNull().orEmpty()
            val common=pairs.drop(1).map { other -> first.keys.filter { first[it]?.observed==other[it]?.observed } }
                .maxByOrNull { it.size }.orEmpty()
            val dates=common.map { it.date(target.zone) }.distinct().size
            Choice(null,if(common.size>=30 && dates>=7) "Недостаточное покрытие общих часов"
                else "Общих проверок: ${common.size}/30 · дней: $dates/7",count=common.size,days=dates)
        }
    }
    fun choose(lead:Int,f:Field,target:ZonedDateTime)=select(lead,f,target).advice
}

// Robust ensemble: one vote for practically identical historical and current
// forecasts, winsorisation around the median, bounded skill and freshness weights.
internal data class Blend(val temp:Double,val advice:Advice)
internal fun blend(choice:Choice,values:Map<ForecastModel,Double>,age:Map<ForecastModel,Double>):Blend? {
    val pool=mutableListOf<Member>()
    for(r in choice.members) {
        val v=values[r.model] ?: continue
        if(pool.none { p -> p.model in r.similar && abs(values.getValue(p.model)-v)<.15 }) pool.add(r)
    }
    if(pool.size<2) return null
    val xs=pool.map { values.getValue(it.model) }
    val center=xs.median()
    val limit=max(1.0,2*xs.map { abs(it-center) }.median())
    val days=choice.days
    val confidence=days/(days+14.0)
    val raw=pool.associate { r ->
        val cost=r.cost
        val fresh=1-.25*(age[r.model] ?: 0.0).coerceIn(0.0,1.0)
        r.model to fresh*((1-confidence)+confidence/(.5+cost).coerceIn(.5,5.0))
    }
    val weights=raw.mapValues { it.value/raw.values.sum() }
    val temp=weights.entries.sumOf { (m,w)->w*values.getValue(m).coerceIn(center-limit,center+limit) }
    val bias=pool.sumOf { r->weights.getValue(r.model)*r.bias }*confidence
    return Blend(temp,Advice(weights.maxBy { it.value }.key,choice.count,bias.coerceIn(-3.0,3.0),
        choice.archived,weights,days))
}
