package app.isobar.weather

import java.time.*
import kotlin.math.abs

internal const val DAY_HIGH=1001
internal const val NIGHT_LOW=1002
internal val verificationLeads=listOf(24,48,DAY_HIGH,NIGHT_LOW)+horizons.filter { it!=24 && it!=48 }
internal fun trialLabel(lead:Int)=when(lead) {
    DAY_HIGH -> "Максимум дня"
    NIGHT_LOW -> "Минимум ночи"
    else -> leadLabel(lead)
}

// Each row freezes simultaneous alternatives before any observations for the target.
// peak is the elapsed hour from the local start of the day/night interval.
internal data class EstimateValue(val temp:Double?,val wind:Double?=null,val sky:Int?=null,val wet:Int?=null,
    val peak:Int?=null,val spread:Double?=null) {
    fun encode()=listOf(temp,wind,sky,wet,peak,spread).joinToString(","){ it?.toString().orEmpty() }
    fun value(f:Field)=when(f) {
        Field.TEMP -> temp
        Field.WIND -> wind
        Field.SKY -> sky?.toDouble()
        Field.RAIN -> wet?.toDouble()
        else -> null
    }
    companion object {
        fun decode(text:String):EstimateValue {
            val s=text.split(',')
            return EstimateValue(s[0].toDoubleOrNull(),s[1].toDoubleOrNull(),s[2].toIntOrNull(),
                s[3].toIntOrNull(),s[4].toIntOrNull(),s.getOrNull(5)?.toDoubleOrNull())
        }
    }
}
internal data class Trial(val t:Long,val lead:Int,val issued:Long,val station:String,val primary:String,
    val shown:Int,val values:List<EstimateValue>,val trace:String) {
    fun encode()=values.joinToString("|") { it.encode() }
}
private fun extreme(temps:List<Double?>,high:Boolean):EstimateValue {
    if(temps.isEmpty() || temps.any { it==null }) return EstimateValue(null)
    val peak=temps.indices.maxBy { if(high) temps[it]!! else -temps[it]!! }
    return EstimateValue(temps[peak],peak=peak)
}
internal fun intervalHours(start:ZonedDateTime):List<Long> {
    val end=start.toLocalDateTime().plusHours(12).atZone(start.zone).toEpochSecond()
    return (start.toEpochSecond() until end step 3600L).toList()
}
internal fun ForecastEngine.trials(primary:ForecastModel,shown:Int):List<Trial> {
    val site=station ?: return emptyList()
    if(issue.isNotEmpty()) return emptyList()
    val zone=forecast.now.time.zone
    val first=(now+3599)/3600*3600
    return buildList {
        for(lead in horizons) {
            val w=if(lead==0) forecast.now else forecast.byTime[first+lead*3600L] ?: continue
            val t=w.time.toEpochSecond()
            val f=frame(w)
            val values=f.variants().mapIndexed { i,w ->
                if(i>=5) EstimateValue(w?.temp) else EstimateValue(w?.temp,w?.speed,w?.skyCode(),
                    w?.mm?.let { if(it>=.1) 1 else 0 },spread=if(i==0) f.spread else null)
            }
            add(Trial(t,lead,now,site,primary.name,shown,values,f.sources()+"|"+f.trace()))
        }
        val tomorrow=now.date(zone).plusDays(1)
        for(lead in listOf(DAY_HIGH,NIGHT_LOW)) {
            val start=tomorrow.atTime(if(lead==DAY_HIGH) 6 else 18,0).atZone(zone)
            val times=intervalHours(start)
            val frames=times.mapNotNull { forecast.byTime[it]?.let(::frame) }
            if(frames.size!=times.size) continue
            val hours=frames.map { it.variants() }
            val values=strategies.indices.map { i -> extreme(hours.map { it[i]?.temp },lead==DAY_HIGH) }
            add(Trial(times.first(),lead,now,site,primary.name,shown,values,
                frames.joinToString("|") { it.sources()+";"+it.trace() }))
        }
    }
}

internal data class Performance(val index:Int,val baseline:Rank,val result:Rank,val evidence:Evidence,
    val changes:Int,val gainOnChanges:Double?,val timing:Double?,val shownCount:Int,
    val bySpread:Map<String,List<Check>>)

internal fun verify(trials:List<Trial>,obs:List<Point>,station:String,field:Field,now:Long,zone:ZoneId):List<Performance> {
    val facts=Facts(obs.filter { it.id==station.reference(field) },field,now,trials.firstOrNull()?.lead==0)
    val used=mutableSetOf<Long>()
    val actual=trials.filter { it.station==station && it.t<=now && it.issued<=now && (it.lead==0 || it.issued<it.t) }
        .sortedByDescending { it.t }.mapNotNull { trial ->
        if(trial.lead==DAY_HIGH || trial.lead==NIGHT_LOW) {
            if(field!=Field.TEMP) return@mapNotNull null
            val times=intervalHours(Instant.ofEpochSecond(trial.t).atZone(zone))
            if(times.last()+3600>now) return@mapNotNull null
            val peak=extreme(times.map { facts.at(it,trial.issued)?.temp },trial.lead==DAY_HIGH)
            Triple(trial,peak.temp ?: return@mapNotNull null,peak.peak)
        } else {
            val o=facts.at(trial.t,trial.issued) ?: return@mapNotNull null
            if(!used.add(o.t)) return@mapNotNull null
            val real=o.value(field) ?: return@mapNotNull null
            Triple(trial,real,null)
        }
    }
    return strategies.indices.drop(1).mapNotNull { i ->
        val pairs=mutableListOf<Check>()
        val baseline=mutableListOf<Check>()
        val times=mutableListOf<Double>()
        val spread=mutableMapOf<String,MutableList<Check>>()
        var shown=0
        for((trial,real,peak) in actual) {
            val base=trial.values.first().value(field) ?: continue
            val item=trial.values.getOrNull(i) ?: continue
            val prediction=item.value(field) ?: continue
            if(peak!=null && item.peak!=null) times.add(abs(peak-item.peak).toDouble())
            if(trial.shown==i) shown++
            baseline.add(Check(trial.t,base,real))
            pairs.add(Check(trial.t,prediction,real))
            if(field==Field.TEMP) trial.values.first().spread?.let {
                val level=when { it<=2 -> "до 2 °C";it<=5 -> "от 2 до 5 °C";else -> "выше 5 °C" }
                spread.getOrPut(level) { mutableListOf() }.add(pairs.last())
            }
        }
        if(pairs.isEmpty()) return@mapNotNull null
        val changes=pairs.indices.filter { abs(pairs[it].predicted-baseline[it].predicted)>1e-8 }
        fun rank(rows:List<Check>)=Rank(ForecastModel.AUTO,rows,field)
        val gain=if(changes.isEmpty()) null else {
            val before=rank(changes.map { baseline[it] })
            val after=rank(changes.map { pairs[it] })
            if(before.hasScore && after.hasScore) before.loss-after.loss else null
        }
        Performance(i,rank(baseline),rank(pairs),evidence(baseline,pairs,field,zone),changes.size,gain,
            times.takeIf { it.isNotEmpty() }?.average(),shown,spread)
    }
}
