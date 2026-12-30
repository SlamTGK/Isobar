package app.isobar.weather

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class AccuracyTest {
    @Test fun dailyRatingsUseNearestAvailableHorizon() {
        assertEquals(6,ratingLead(12*3600L))
        assertEquals(24,ratingLead(12*3600L+1))
        assertEquals(24,ratingLead(36*3600L))
        assertEquals(48,ratingLead(36*3600L+1))
        assertEquals(72,ratingLead(61*3600L))
        for(day in 1..15) assertEquals(day*24,ratingLead(day*86400L))
        assertNull(ratingLead(360*3600L+1))
    }
    @Test fun shortModelIsExtendedWithoutChangingSavedForecasts() {
        val w=demo().now.copy(time=LocalDate.of(2026,1,1).atStartOfDay(ZoneOffset.UTC))
        val hours=List(384) { w.copy(time=w.time.plusHours(it.toLong()),temp=12.0) }
        val short=Forecast(w,hours.take(72).mapIndexed { i,h -> h.copy(temp=if(i==27) null else 1.0) })
        val long=Forecast(w,hours)
        val merged=extendForecast(short,long)
        assertEquals(1.0,merged.forecast.hours[26].temp)
        assertEquals(12.0,merged.forecast.hours[27].temp)
        assertEquals(384,merged.forecast.hours.size)
        assertEquals(72,short.hours.size)
        val days=merged.forecast.timeline(false,Mode.SINGLE,1,15)
        assertEquals(15,days.size)
        assertEquals("ICON",origin(ForecastModel.ICON,merged,Slot(w),0).name)
        // 03:00 on the following date contributes to the first night's minimum.
        assertEquals("MIX",origin(ForecastModel.ICON,merged,days.first(),0).name)
        assertEquals("MIX",origin(ForecastModel.ICON,merged,days[2],0).name)
        assertEquals("Open-Meteo",origin(ForecastModel.ICON,merged,days.last(),0).name)
        assertEquals(4,merged.periods(ForecastModel.ICON,Field.TEMP).size)
        assertSame(short,extendForecast(short,null).forecast)
        val stamp=w.time.toEpochSecond()*1000
        val saved=snapshots(mapOf(ForecastModel.ICON to Report("",short,stamp),ForecastModel.AUTO to Report("",long,stamp)))
        assertFalse(saved.any { it.id=="ICON" && it.lead>=72 })
        assertEquals(horizons.toSet(),saved.filter { it.id=="AUTO" }.map { it.lead }.toSet())
    }
    @Test fun longTermAdviceRequiresItsOwnObservations() {
        val rows=(0 until 40).flatMap { i ->
            val t=now-i*21600L
            listOf(Point("@TEST",t,temp=3.0),Point("ICON",t,168,t-168*3600L,temp=3.1),
                Point("GFS",t,168,t-168*3600L,temp=5.0))
        }
        val advisor=Advisor(rows,"@TEST",models,now)
        val target=Instant.ofEpochSecond(now).atZone(ZoneOffset.UTC)
        assertEquals(ForecastModel.ICON,advisor.choose(168,Field.TEMP,target)?.source)
        assertNull(advisor.choose(192,Field.TEMP,target))
    }
    @Test fun autoAndPersonalSourcesAreDistinct() {
        val fc=demo()
        val a=Advice(ForecastModel.ICON,90,0.5,false)
        val result=PersonalResult(fc,factors.associateWith { a },emptyMap(),false)
        assertEquals("Open-Meteo",origin(ForecastModel.AUTO,null,Slot(fc.now),0).name)
        val picked=origin(ForecastModel.AUTO,result,Slot(fc.now),1)
        assertEquals("ICON",picked.name)
        assertEquals("★ Лучшая",picked.shortMode)
        val fallback=origin(ForecastModel.GFS,result,Slot(fc.hours.last()),1)
        assertEquals("GFS",fallback.name)
        assertEquals(picked.fullMode,fallback.fullMode)
        val mixed=origin(ForecastModel.GFS,result.copy(current=mapOf(Field.TEMP to a),mixed=true),Slot(fc.now),2)
        assertEquals("MIX",mixed.name)
        assertEquals("★ Комбинация",mixed.shortMode)
        assertEquals(setOf(ForecastModel.ICON,ForecastModel.GFS),mixed.sources)
    }
    @Test fun sourceUsesEndOfRainInterval() {
        val fc=demo()
        val w=fc.hours.first()
        val a=Advice(ForecastModel.GEM,50,0.0,false)
        val result=PersonalResult(fc,emptyMap(),mapOf((w.time.toEpochSecond()+3600) to mapOf(Field.RAIN to a)),true)
        val source=origin(ForecastModel.GFS,result,Slot(w),2)
        assertEquals("MIX",source.name)
        assertTrue(source.details.contains("Осадки: GEM"))
    }
    @Test fun springDayUsesLocalHoursForSources() {
        val start=LocalDate.of(2026,3,29).atStartOfDay(ZoneId.of("Europe/Berlin"))
        val sample=demo().now
        val hours=(0L..30L).map { sample.copy(time=start.plusHours(it)) }
        val fc=Forecast(hours.first(),hours)
        val day=fc.timeline(false,Mode.SINGLE,1,1).first()
        val a=Advice(ForecastModel.ICON,35,0.0,false)
        fun source(i:Int)=origin(ForecastModel.GFS,PersonalResult(fc,emptyMap(),
            mapOf(hours[i].time.toEpochSecond() to mapOf(Field.TEMP to a)),true),day,2).name
        assertEquals("MIX",source(5))
        assertEquals("GFS",source(29))
    }
    @Test fun eventQualityIgnoresDryHours() {
        val r=Rank(ForecastModel.GFS,listOf(Check(1,1.0,1.0),Check(2,0.0,1.0),Check(3,0.0,0.0)),Field.RAIN)
        assertEquals(50.0,r.quality(),.001)
    }
    private val now=1798502400L
    private val models=listOf(ForecastModel.GFS,ForecastModel.ICON)
    private fun sample(id:String,t:Long,v:Double)=Point(id,t,24,t-86400,temp=v)

    @Test fun fairRankingUsesSameHours() {
        val obs=listOf(Point("#",now,temp=-5.0),Point("#",now-3600,temp=0.0))
        val ranks=ranking(listOf(sample("GFS",now,-1.0),sample("GFS",now-3600,0.0),
            sample("ICON",now-3600,1.0)),obs,24,now,Field.TEMP,models)
        assertEquals(models,ranks.map { it.model })
        assertEquals(listOf(0.0,1.0),ranks.map { it.error })
        assertTrue(ranks.all { it.pairs.size==1 })
    }
    @Test fun noIntersectionNoWinner() {
        val obs=listOf(Point("#",now,temp=1.0),Point("#",now-3600,temp=1.0))
        assertTrue(ranking(listOf(sample("GFS",now,0.0),sample("ICON",now-3600,0.0)),obs,24,now,Field.TEMP,models).isEmpty())
    }
    @Test fun archivedForecastsStaySeparate() {
        val rows=listOf(sample("GFS",now,0.0),sample("GFS",now,2.0).copy(lead=-24))
        val obs=listOf(Point("@UAUU",now,temp=0.0))
        assertEquals(2.0,ranking(rows,obs,-24,now,Field.TEMP,models).single().error,0.0)
        assertEquals(0.0,ranking(rows,obs,24,now,Field.TEMP,models).single().error,0.0)
    }
    @Test fun inactiveStationsLosePriority() {
        val stations=stations(listOf(Point("@A",now-10801,km=3.0),Point("@B",now,km=7.0),Point("#",now)),now)
        assertEquals("@B",stations.first().id)
    }
    @Test fun unknownRainIsNotDry() {
        val obs=listOf(Point("#",now,sky=2))
        assertTrue(ranking(listOf(sample("ICON",now,0.0).copy(rain=0)),obs,24,now,Field.RAIN,models).isEmpty())
    }
    @Test fun laterReportCannotVerifyNote() {
        val rows=listOf(Point("ICON",now,issued=now+1,sky=2))
        assertTrue(ranking(rows,listOf(Point("#",now,sky=2)),0,now,Field.SKY,models).isEmpty())
    }
    @Test fun rainRewardsDetection() {
        val a=Rank(models[0],listOf(Check(now,0.0,1.0),Check(now-3600,0.0,0.0)),Field.RAIN)
        val b=Rank(models[1],listOf(Check(now,1.0,1.0),Check(now-3600,1.0,0.0)),Field.RAIN)
        assertTrue(a.loss>b.loss)
        assertEquals(1,b.falseAlarm)
        assertEquals(1,a.missed)
    }
    @Test fun chanceUsesBrier() {
        val rows=listOf(sample("GFS",now,0.0).copy(chance=80))
        assertTrue(ranking(rows,listOf(Point("#",now,rain=2)),24,now,Field.CHANCE,models).isEmpty())
        val result=ranking(rows,listOf(Point("#",now,rain=2,fullHour=true,mm=.5)),24,now,Field.CHANCE,models)
        assertEquals(.04,result.single().loss,.00001)
    }
    @Test fun validateNotes() {
        val p=Point("#",now,temp=-1.5,sky=2,rain=3,strength=2,wind=3.2)
        assertEquals(p,Point.decode("#",now,0,now,p.encode()))
        assertTrue(p.validNote(now))
        assertFalse(p.copy(temp=Double.NaN).validNote(now))
        assertFalse(p.copy(rain=0).validNote(now))
        assertFalse(p.copy(t=now+1).validNote(now))
        assertFalse(Point("#",now).validNote(now))
    }
    @Test fun recommendationNeedsSeveralDays() {
        val target=Instant.ofEpochSecond(now).atZone(ZoneOffset.UTC)
        fun rows(step:Long)=models.mapIndexed { i,m ->
            Rank(m,(0..39).map { Check(now-step*it,i.toDouble(),0.0) },Field.TEMP)
        }
        assertNull(advice(rows(3600),target,false))
        assertEquals(models.first(),advice(rows(86400),target,false)?.source)
    }
    @Test fun compositeRequiresTwoIndicatorsAndNormalizesWeights() {
        val temp=models.mapIndexed { i,m -> Rank(m,(0..30).map { Check(now-it*43200,3.0*i,0.0) },Field.TEMP) }
        val sky=models.mapIndexed { i,m -> Rank(m,(0..30).map { Check(now-it*43200,3.0*(1-i),0.0) },Field.SKY) }
        assertTrue(composite(listOf(temp),ZoneOffset.UTC).scores.isEmpty())
        val scores=composite(listOf(temp,sky),ZoneOffset.UTC).scores
        assertEquals(listOf(60.0,40.0),scores.map { it.second })
    }
    @Test fun hourlyRainMatchesEndOfIntervalOnlyOnce() {
        val p=sample("GFS",now,0.0).copy(rain=3)
        val obs=listOf(Point("#",now-3200,rain=3),Point("#",now-100,rain=3))
        assertEquals(1,ranking(listOf(p),obs,24,now,Field.RAIN,models).single().hits)
        assertTrue(ranking(listOf(p),obs,24,now-1,Field.RAIN,models).isEmpty())
    }
}
