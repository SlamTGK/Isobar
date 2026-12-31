package app.isobar.weather

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class ChartMarksTest {
    private val start=ZonedDateTime.parse("2026-12-30T00:00:00+05:00")
    private val hours=List(384) { i ->
        Weather(start.plusHours(i.toLong()),i.toDouble(),null,0,2.0,90,50,.5,15,40,0)
    }
    private val f=Forecast(hours[14],hours)
    private val all=Features(enabled=temperatureTools.toSet())

    @Test fun graphMarksAreIndependentAndPersisted() {
        for(feature in temperatureTools) {
            assertFalse(feature in Features())
            val one=Features(enabled=setOf(feature))
            assertEquals(one,Features.decode(one.encode()))
            assertTrue(validSetting("features",one.encode()))
        }
    }

    @Test fun drillDownUsesLocalMidnightAndIncludesTheLastDate() {
        val last=f.timeline(false,Mode.NOW_DAYS,2,15).last()
        val date=last.w.time.toLocalDate()
        val slots=f.hoursOn(date,5)
        assertEquals(listOf(0,5,10,15,20),slots.map { it.w.time.hour })
        assertTrue(slots.all { it.w.time.toLocalDate()==date })
        assertEquals(4,slots.last().span)
        assertEquals(12.0,slots.sumOf { it.w.mm!! },.001)
        assertEquals(slots.last(),f.match(slots.last(),true,Mode.NOW_DAYS,5,24,fixedDay=true))
        assertEquals(slots,slots.alignedForecast(f,f.now))
        assertEquals(24,f.hoursOn(date,1).size)
        assertTrue(f.hoursOn(date.plusDays(2),1).isEmpty())
    }

    @Test fun fixedDatePreservesBothOccurrencesOfTheRepeatedHour() {
        for((date,count) in listOf("2026-03-29" to 23,"2026-10-25" to 25)) {
            val local=LocalDate.parse(date)
            val t=local.atStartOfDay(ZoneId.of("Europe/Berlin"))
            val samples=hours.take(60).mapIndexed { i,w -> w.copy(time=t.plusHours(i-24L)) }
            val forecast=Forecast(samples.first(),samples)
            val slots=forecast.hoursOn(local,1)
            assertEquals(count,slots.size)
            assertEquals(count,slots.distinctBy { it.w.time.toInstant() }.size)
            assertEquals(slots,slots.alignedForecast(forecast,forecast.now))
        }
    }

    @Test fun previousUpdateMatchesTargetsAcrossMidnightAndBreaksAtTheHorizon() {
        val newer=f.copy(now=hours[38].copy(time=hours[38].time.plusMinutes(30)))
        val earlier=f.copy(hours=hours.take(80))
        val days=newer.timeline(false,Mode.NOW_DAYS,2,5)
        val old=days.alignedForecast(earlier,newer.now,previous=true)
        assertEquals(38.5,old[0]!!.w.temp)
        assertEquals(65.0,old[1]!!.w.temp)
        assertEquals(66.0,old[1]!!.night)
        assertNull(old.last())
        assertNull(days.alignedForecast(earlier,newer.now).first())
        val points=newer.timeline(true,Mode.MIX,3,12)
        val missing=earlier.copy(hours=earlier.hours.filterNot { it.time==points[1].w.time })
        val line=points.alignedForecast(missing,newer.now,previous=true)
        assertEquals(listOf(38.0,null,44.0,47.0),line.map { it?.w?.temp })
    }

    @Test fun previousUpdateSurvivesRestartAndWidgetRefreshWithoutComparingWithItself() {
        val cache=mapOf("cache" to "recent","updated" to 20L,
            "cachePrevious" to "older","updatedPrevious" to 10L)
        assertEquals("older",cache.previousUpdate(20L) { f }?.raw)
        assertEquals("recent",cache.previousUpdate(25L) { f }?.raw)
        assertNull(cache.previousUpdate(10L) { f })
        assertEquals("older",cache.previousUpdate(25L) { require(it!="recent"); f }?.raw)
        assertNull(cache.previousUpdate(25L) { error("Broken data") })
    }

    @Test fun disagreementUsesUnroundedCelsiusForDayAndNightSeparately() {
        val slots=f.timeline(false,Mode.DOUBLE,1,2)
        val spreadOnly=Features(enabled=setOf(Feature.DISAGREEMENT))
        val alt=f.copy(hours=hours.map { w ->
            w.copy(temp=w.temp!!+if(w.time.hour in 6..17) 5.0 else 5.01)
        })
        for(units in listOf(Units(),Units(fahrenheit=true))) {
            val ranges=slots.corridor(listOf(f,alt),f.now,units)
            assertFalse(ranges.first().main!!.wide)
            assertTrue(ranges.first().night!!.wide)
            assertEquals(listOf(Mark.SPREAD),f.chartMarks(slots,Rules(),spreadOnly,ranges).first().symbols)
            assertFalse(f.chartMarks(slots,Rules(),Features(),ranges).first().active)
            val single=slots.corridor(listOf(f),f.now,units)
            assertFalse(f.chartMarks(slots,Rules(),spreadOnly,single).first().active)
        }
    }

    @Test fun warningsUseAllHoursAndRespectCustomThresholdsAndDisabledRisks() {
        val samples=hours.toMutableList()
        samples[1]=samples[1].copy(code=66,temp=-.1)
        samples[2]=samples[2].copy(gust=18.0)
        samples[3]=samples[3].copy(code=99,temp=-2.0)
        samples[4]=samples[4].copy(code=57,speed=25.0)
        val forecast=Forecast(samples[0],samples)
        val slots=forecast.timeline(true,Mode.MIX,4,8)
        val hits=forecast.chartMarks(slots,Rules(),all,emptyList()).first().hits
        assertEquals(samples[1],hits[Mark.ICE])
        assertEquals(samples[2],hits[Mark.WIND])
        assertEquals(samples[3],hits[Mark.COLD])
        assertEquals(samples[3],hits[Mark.STORM])
        val custom=Rules(custom=mapOf(Risk.WIND to 19.0,Risk.COLD to -3.0)).set(Risk.ICE,-1)
        val marks=forecast.chartMarks(slots,custom,all,emptyList())
        assertEquals(listOf(Mark.STORM),marks[0].symbols)
        assertEquals(listOf(Mark.WIND),marks[1].symbols)
        val daily=forecast.timeline(false,Mode.SINGLE,1,1)
        assertEquals(samples[4],forecast.chartMarks(daily,custom,all,emptyList()).single().hits[Mark.WIND])
    }

    @Test fun thawRequiresFullUnbrokenCycleAndIgnoresRoundedZero() {
        fun series(vararg temps:Double?)=f.copy(hours=temps.mapIndexed { i,t -> hours[i].copy(temp=t) })
        val forecast=series(-.1,0.0,.1,0.0,-.1)
        assertEquals(listOf(Thaw(hours[2].time,hours[4].time)),forecast.thaws())
        assertTrue(series(-1.0,0.0,-1.0).thaws().isEmpty())
        assertTrue(series(1.0,0.0,-1.0).thaws().isEmpty())
        assertTrue(series(-1.0,1.0,null,-1.0).thaws().isEmpty())
        assertTrue(forecast.copy(hours=forecast.hours.filterIndexed { i,_ -> i!=3 }).thaws().isEmpty())
    }

    @Test fun thawCrossesMidnightButNotBeyondOneDay() {
        fun forecast(end:Int)=f.copy(hours=hours.take(end+1).mapIndexed { i,w ->
            w.copy(temp=if(i in 23 until end) 1.0 else -1.0)
        })
        val day=forecast(47)
        val slots=day.timeline(false,Mode.SINGLE,1,2)
        assertTrue(day.chartMarks(slots,Rules(),all,emptyList()).all { it.thaws.size==1 })
        assertTrue(forecast(48).thaws().isEmpty())
    }
}
