package app.isobar.weather

// Adapt the 1.2 boundary fixtures to the multi-indicator calculation.
internal data class Estimate(val model:ForecastModel,val issued:Long,val target:Long,val lead:Int,val temp:Double)
internal data class Observation(val station:String,val time:Long,val temp:Double,val distance:Double)
internal data class Score(val model:ForecastModel,val error:Double,val count:Int)
internal fun scores(samples:List<Estimate>,observed:List<Observation>,lead:Int,now:Long):List<Score> {
    val points=samples.map { Point(it.model.name,it.target,it.lead,it.issued,it.temp) }
    val obs=observed.map { Point("@"+it.station,it.time,temp=it.temp) }
    return ranking(points,obs,lead,now,Field.TEMP,ForecastModel.entries).map { Score(it.model,it.error,it.pairs.size) }
}
