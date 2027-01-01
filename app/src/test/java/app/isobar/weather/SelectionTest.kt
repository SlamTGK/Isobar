package app.isobar.weather

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class SelectionTest {
    private val zone=ZoneOffset.UTC
    private val start=LocalDate.of(2026,12,29).atStartOfDay(zone)
    private val now=start.toEpochSecond()
    private val models=listOf(ForecastModel.GFS,ForecastModel.ICON,ForecastModel.GEM)
    private val notes=List(40) { Point("#",now-it*21600L,temp=0.0) }
    private fun rows(m:ForecastModel,error:Double,lead:Int=24)=notes.map {
        Point(m.name,it.t,lead,it.t-absHours(lead),temp=error)
    }
    private fun absHours(lead:Int)=kotlin.math.abs(lead)*3600L
    private val gfs=rows(models[0],3.0)
    private val icon=rows(models[1],1.0)
    private fun advisor(extra:List<Point>)=Advisor(notes+gfs+extra,"#",models,now,models.first())

    @Test fun sparseModelDoesNotEraseRecommendation() {
        val a=advisor(icon+rows(models[2],0.0).first())
        assertEquals(models[1],a.choose(24,Field.TEMP,start)?.source)
        assertEquals(40,a.choose(24,Field.TEMP,start)?.count)
        assertNull(a.select(24,Field.TEMP,start,setOf(models[2],models[0])).advice)
    }
    @Test fun tinyAdvantageAndRealTieDoNotFallBackToArchive() {
        val tie=rows(models[1],3.0)
        val archive=rows(models[0],4.0,-24)+rows(models[1],1.0,-24)
        assertNull(advisor(tie+archive).choose(24,Field.TEMP,start))
        assertNull(advisor(tie.drop(1)+tie.first().copy(temp=2.9)).choose(24,Field.TEMP,start))
        assertTrue(advisor(archive).choose(24,Field.TEMP,start)!!.archive)
    }
    @Test fun reversalsBetweenWeeksDoNotPassStabilityGate() {
        val a=advisor(icon.mapIndexed { i,p -> if(i<20) p.copy(temp=3.3) else p })
        assertNull(a.choose(24,Field.TEMP,start))
    }
    @Test fun equivalentChallengersCanBothBeatWeakPrimary() {
        val a=advisor(icon+rows(models[2],1.02))
        assertEquals(ForecastModel.ICON,a.choose(24,Field.TEMP,start)?.source)
        val b=Advisor(notes+gfs+icon+rows(models[2],1.02),"#",models,now,models[1])
        assertNull(b.choose(24,Field.TEMP,start))
    }
    @Test fun noLateCurrentReadingsForEitherSource() {
        for(id in listOf("@A","#")) {
            val obs=listOf(Point(id,now-900,temp=2.0))
            val forecasts=listOf(Point("GFS",now-900,issued=now,temp=2.0))
            assertTrue(ranking(forecasts,obs,0,now,Field.TEMP,models).isEmpty())
        }
    }
    @Test fun halfHourNeverConnectsDifferentTargets() {
        val obs=listOf(Point("#",now-1800,temp=2.0))
        val other=icon.first().copy(t=now-3600,issued=now-90000)
        val result=ranking(listOf(gfs.first(),other),obs,24,now,Field.TEMP,models)
        assertEquals(listOf(ForecastModel.GFS),result.map { it.model })
    }
    @Test fun rainfallIsAggregatedBeforeMatching() {
        val dry=Point("#",now-3000,rain=0)
        val wet=Point("#",now-40,rain=3)
        val model=listOf(gfs.first().copy(rain=3))
        fun rank(obs:List<Point>)=ranking(model,obs,24,now,Field.RAIN,models)
        assertEquals(1,rank(listOf(dry,wet)).single().hits)
        assertEquals(1,rank(listOf(wet,dry)).single().hits)
        assertTrue(rank(listOf(dry)).isEmpty())
        assertEquals(1,rank(listOf(dry.copy(t=now,fullHour=true))).single().falseAlarm)
        assertTrue(rank(listOf(wet.copy(suggested=2))).isEmpty())
        assertNull(Facts(listOf(wet),Field.CHANCE,now).at(now,now-86400))
    }
    @Test fun precipitationUsesForecastIntervalsAndKeepsTheOriginalDiaryHour() {
        for(offset in listOf(900L,1800L,2700L)) {
            val end=now+offset
            val time=end+300
            val note=Point("#",time,rain=2,mm=1.2,fullHour=true,rainEnd=end,temp=7.0)
            assertTrue(note.validNote(time))
            assertEquals(note,Point.decode("#",time,0,time,note.encode()))
            validateHistoryRow(0,listOf("1,2","#","$time","0","$time",note.encode()),time)
            assertFalse(note.copy(rainEnd=time+1).validNote(time))
            assertFalse(note.copy(rainEnd=time-3600).validNote(time))
            assertFalse(note.copy(fullHour=false,mm=null).validNote(time))
            val totals=Facts(listOf(note),Field.AMOUNT,time)
            assertNull(totals.at(now,now-86400))
            assertEquals(note,totals.at(end,end-3600))
            assertNull(totals.at(end,end-3599))
            assertEquals(note,Facts(listOf(note),Field.TEMP,time).at(time,time-1))
            val old=note.copy(rainEnd=null)
            assertEquals(12,old.encode().split('|').size)
            val legacy=Facts(listOf(old),Field.RAIN,time)
            assertNull(legacy.at(end,now-86400))
            assertEquals(old,legacy.at(now,now-86400))
        }
    }
    @Test fun precipitationObservationsFollowEachForecastGrid() {
        val end=now+1800
        val wet=Point("#",end-60,rain=3)
        val facts=Facts(listOf(wet),Field.RAIN,now+3600)
        assertEquals(wet,facts.at(end,now-86400))
        assertEquals(wet,facts.at(now+3600,now-86400))
        assertNull(facts.at(now,now-86400))
        assertNull(Facts(listOf(wet),Field.AMOUNT,end).at(end,now-86400))
        val station=Point("@ABCD",end-900,rain=7,mm=2.0,fullHour=true)
        val outside=station.copy(t=end+901,mm=3.0)
        val sums=Facts(listOf(station,outside),Field.AMOUNT,now+3600)
        assertEquals(station,sums.at(end,now-86400))
        assertNull(sums.at(end,station.t-3599))
        assertNull(Facts(listOf(outside),Field.AMOUNT,now+3600).at(end,now-86400))
    }
    @Test fun currentAndNearTermHaveSeparateLeads() {
        assertEquals(listOf(0,1,1,3,3,6,6), (0L..6L).map { ratingLead(it*3600) })
    }
    @Test fun migratedAndExtendedNotes() {
        val legacy=Point.decode("#",now,0,now,"1.5|2|3|1|0|4.0||")
        assertEquals(1.5,legacy.temp)
        assertFalse(legacy.fullHour)
        val updated=legacy.copy(fullHour=true,mm=1.1,gust=9.0,suggested=1)
        assertEquals(updated,Point.decode("#",now,0,now,updated.encode()))
        assertTrue(updated.validNote(now))
        assertFalse(updated.copy(mm=-1.0).validNote(now))
        assertFalse(updated.copy(suggested=4).validNote(now))
        assertNull(Facts(listOf(updated),Field.SKY,now).at(now,now-86400))
        assertNotNull(Facts(listOf(updated),Field.TEMP,now).at(now,now-86400))
    }
    @Test fun fixedStationNeverSilentlyChanges() {
        val obs=listOf(Point("@A",now-10801,km=1.0),Point("@B",now,km=3.0))
        assertNull(activeSource(obs,"@A",now))
        assertNull(activeSource(obs,"@C",now))
        assertEquals("@B",activeSource(obs,"",now))
        assertEquals("#",activeSource(obs,"#",now))
    }
    @Test fun ensembleLimitsOutlierAndDuplicates() {
        val choice=advisor(icon+rows(models[2],2.0)).select(24,Field.TEMP,start)
        val xs=models.zip(listOf(40.0,2.0,3.0)).toMap()
        val result=blend(choice,xs,emptyMap())!!
        assertTrue(result.temp in 2.0..4.0)
        assertEquals(1.0,result.advice.contributors.values.sum(),1e-8)
        val copies=advisor(rows(models[1],3.0)).select(24,Field.TEMP,start)
        assertNull(blend(copies,models.associateWith { 2.0 },emptyMap()))
    }
    @Test fun combinationDoesNotBorrowMissingValues() {
        val w=demo().now.copy(temp=1.0,feels=-3.0,chance=90,gust=15.0,speed=3.0)
        val out=combineFields(w,null,7.0,w.copy(gust=null,speed=10.0),w.copy(clouds=99),w.copy(mm=0.0,code=0,chance=null))
        assertNull(out.gust);assertNull(out.chance);assertNull(out.feels)
        assertEquals(3,out.code)
    }
    @Test fun symbolAndRainUseTheSameInterval() {
        val w=demo().now.copy(time=start,code=0,mm=0.0,clouds=0)
        val fc=Forecast(w,listOf(w,w.copy(time=start.plusHours(1),mm=2.0,code=63),
            w.copy(time=start.plusHours(2))))
        val slots=fc.timeline(true,Mode.SINGLE,1,2)
        assertEquals(63,slots[0].w.code)
        assertEquals(0,slots[1].w.code)
    }
    @Test fun displayedSmartTemperatureIsFrozenWithItsSpread() {
        val w=demo().now.copy(time=start)
        fun report(temp:Double)=Report("",Forecast(w,List(60) { w.copy(time=start.plusHours(it.toLong()),temp=temp) }),now*1000)
        val reports=mapOf(models[0] to report(5.0),models[1] to report(1.0))
        val original=extendForecast(reports.getValue(models[0]).forecast,null)
        fun engine()=ForecastEngine(original,models[0],reports,notes,"#",now,false,30) { lead ->
            if(lead==24) gfs+icon else emptyList()
        }
        val engine=engine()
        val result=engine.result(3)
        val trial=engine.trials(models[0],3).single { it.lead==24 }
        assertEquals(result.forecast.byTime.getValue(trial.t).temp,trial.values[3].temp)
        assertEquals(4.0,trial.values.first().spread)
        assertEquals(5.0,trial.values.first().temp)
        assertEquals(3.0,trial.values[5].temp)
        assertEquals(1.0,trial.values[1].temp)
        assertEquals("MIX",origin(models.first(),result,Slot(result.forecast.hours[24]),3).name)
        assertEquals(3,trial.shown)
        assertEquals(trial,engine().trials(models[0],3).single { it.lead==24 })
    }
    @Test fun nowChecksRequireAFactAfterDecision() {
        val v=EstimateValue(0.0)
        val trial=Trial(now-300,0,now,"#","GFS",2,listOf(v,v),"")
        fun score(t:Long)=verify(listOf(trial),listOf(Point("#",t,temp=0.0)),"#",Field.TEMP,now+120,zone)
        assertTrue(score(now-1).isEmpty())
        assertEquals(1,score(now+10).size)
    }
    @Test fun referenceFrequencyCannotUseOutcomeBeforeLeadElapsed() {
        val pairs=List(20) { Check(now+it*3600L,.1,0.0) }
        assertNull(probabilityBaseline(pairs,24))
        assertEquals(0.0,probabilityBaseline(pairs,1)!!.second,1e-8)
        assertNull(probabilityBaseline(pairs.map { it.copy(received=now+86400) },1))
    }
    @Test fun hourlyStationAmountsRequireAlignedCompleteMeasurements() {
        val p=Point("@A",now-420,mm=1.0,fullHour=true,rain=7)
        fun at(o:Point,issued:Long=now-86400)=Facts(listOf(o),Field.RAIN,now).at(now,issued)
        assertNotNull(at(p))
        assertNull(at(p,now-3600))
        assertNull(at(p.copy(t=now-1000)))
        assertNull(at(p.copy(fullHour=false)))
        assertNull(at(p.copy(issued=now+1)))
        assertNull(Facts(listOf(p),Field.RAIN,now,true).at(now,now-600))
        assertNull(activeSource(listOf(p.copy(km=25.1)),"",now))
        assertNull(activeSource(listOf(p.copy(km=1.0,issued=now+1)),"",now))
    }
    @Test fun rainNeedsWetDaysAndDryHours() {
        val hours=listOf(0,1,1,0,1).mapIndexed { i,x -> Check(now-3600*i,1.0,x.toDouble()) }
        assertEquals(2,Rank(models.first(),hours,Field.RAIN).wetEpisodes)
        fun leader(wet:Int,split:Boolean=false):Advice? {
            val obs=notes.mapIndexed { i,p -> p.copy(rain=if(i<wet && !(split && i==16)) 2 else 0,fullHour=true) }
            val candidates=gfs.map { it.copy(rain=0) }+icon.mapIndexed { i,p -> p.copy(rain=obs[i].rain) }
            return Advisor(obs+candidates,"#",models,now,models.first()).choose(24,Field.RAIN,start)
        }
        assertNull(leader(4))
        assertNull(leader(40))
        assertNull(leader(32))
        assertEquals(models[1],leader(32,true)?.source)
    }
    @Test fun correctionIsDampedCappedAndSavedSeparately() {
        val w=demo().now.copy(time=start)
        fun report(temp:Double)=Report("",Forecast(w,List(30) { w.copy(time=start.plusHours(it.toLong()),temp=temp) }),now*1000)
        val reports=mapOf(models[0] to report(15.0),models[1] to report(10.0))
        val engine=ForecastEngine(extendForecast(reports.getValue(models[0]).forecast,null),models[0],reports,
            notes+rows(models[0],20.0)+rows(models[1],10.0),"#",now,true,30)
        val values=engine.trials(models[0],1).single { it.lead==24 }.values
        assertEquals(7.0,values[1].temp)
        assertEquals(10.0,values[6].temp)
        assertEquals(3.0,values[7].temp!!-values[3].temp!!,1e-8)
        assertTrue(advisor(icon).choose(24,Field.TEMP,start)!!.bias in 0.1..0.9)
    }
    @Test fun comparisonCountsUnchangedHoursAndRequiresFutureFacts() {
        fun trial(t:Long,prediction:Double)=Trial(t,24,t-86400,"#","ICON",1,
            listOf(EstimateValue(3.0),EstimateValue(prediction)),"")
        val trials=listOf(trial(now,1.0),trial(now-21600,3.0),trial(now+3600,0.0))
        val p=verify(trials,notes,"#",Field.TEMP,now,zone).single()
        assertEquals(2,p.result.pairs.size)
        assertEquals(1,p.changes)
        assertEquals(1.0,p.evidence.gain,1e-8)
        assertEquals(2.0,p.gainOnChanges)
        assertEquals(2,p.shownCount)
        assertTrue(verify(trials,notes,"@A",Field.TEMP,now,zone).isEmpty())
    }
    @Test fun extremesRequireEveryObservationAcrossClockChange() {
        val berlin=ZoneId.of("Europe/Berlin")
        val evening=ZonedDateTime.of(2026,3,28,18,0,0,0,berlin)
        val times=intervalHours(evening)
        assertEquals(11,times.size)
        assertEquals(13,intervalHours(evening.withMonth(10).withDayOfMonth(24)).size)
        val obs=times.mapIndexed { i,t->Point("@A",t,temp=-i.toDouble()) }
        val v=EstimateValue(-9.0,peak=9)
        val trials=listOf(Trial(times.first(),NIGHT_LOW,times.first()-86400,"@A","GFS",1,listOf(v,v),""))
        fun score(rows:List<Point>)=verify(trials,rows,"@A",Field.TEMP,now,berlin)
        assertTrue(score(obs.drop(1)).isEmpty())
        assertEquals(1.0,score(obs).single().timing)
        assertEquals(1.0,score(obs).single().result.error,1e-8)
        assertEquals(v,EstimateValue.decode(v.encode()))
    }
}
