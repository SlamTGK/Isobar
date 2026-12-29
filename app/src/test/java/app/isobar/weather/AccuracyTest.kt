package app.isobar.weather

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class AccuracyTest {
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
        val result=ranking(rows,listOf(Point("#",now,rain=2)),24,now,Field.CHANCE,models)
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
