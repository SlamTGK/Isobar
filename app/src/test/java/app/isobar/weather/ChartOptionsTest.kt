package app.isobar.weather

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class ChartOptionsTest {
    @Test fun optInAndRoundTrip() {
        val added=setOf(Feature.TICKS,Feature.LENS,Feature.LEGIBLE,Feature.PRESENT,Feature.OUTLOOK,
            Feature.CONDITIONS,Feature.RETRY)
        val old=Features.decode("ZERO,PREVIOUS|TEMP,WIND|||")
        assertTrue(added.none { it in old || it in Features() })
        for(option in added) {
            val next=old.copy(enabled=old.enabled+option)
            assertEquals(next,Features.decode(next.encode()))
        }
    }

    @Test fun timeMarkerRespectsCityDateAndRepeatedHours() {
        val t=ZonedDateTime.parse("2026-10-25T00:00+02:00[Europe/Berlin]")
        val sample=demo().now
        val slots=List(25) { Slot(sample.copy(time=t.plusHours(it.toLong()))) }
        assertEquals(2,slots.presentColumn(t.toEpochSecond()+10800-1))
        assertEquals(3,slots.presentColumn(t.toEpochSecond()+10800))
        val days=listOf(slots.first().copy(day=true))
        assertEquals(0,days.presentColumn(t.toEpochSecond()+86400))
        assertEquals(-1,days.presentColumn(t.toEpochSecond()+90000))
        assertEquals(-1,days.presentColumn(t.toEpochSecond()-1))
    }

    @Test fun crowdedLabelsMoveOrYieldToFirstLabel() {
        val space=LabelSpace()
        assertEquals(40f,space.place(10f,40f,9f,16f,-1,80f))
        assertEquals(24f,space.place(24f,40f,9f,16f,-1,80f))
        assertNull(space.place(17f,40f,9f,16f,-1,80f))
        assertEquals(56f,space.place(17f,40f,9f,16f,1,80f))
        space.reset()
        assertEquals(40f,space.place(17f,40f,9f,16f,-1,80f))
    }

    @Test fun agreementUsesCelsiusBeforeRoundingAndSeparatesNight() {
        assertEquals("высокое",agreementLevel(2.0))
        assertEquals("среднее",agreementLevel(2.01))
        assertEquals("среднее",agreementLevel(5.0))
        assertEquals("низкое",agreementLevel(5.01))
        val forecast=demo()
        val other=forecast.copy(hours=forecast.hours.map {
            it.copy(temp=it.temp!!+if(it.time.hour in 6..17) 1.0 else 5.01)
        })
        val slots=forecast.timeline(false,Mode.SINGLE,1,1)
        val agreement=slots.single().agreement(listOf(forecast,other))
        assertEquals("Согласие · день: высокое (2) · ночь: низкое (2)",agreement)
        val partial=other.copy(hours=other.hours.filter { it.time.hour!=20 })
        assertEquals("Согласие · день: высокое (2) · ночь: мало данных",slots.single().agreement(listOf(forecast,partial)))
        assertNull(slots.corridor(listOf(forecast),forecast.now,Units()).single().main)
    }

    @Test fun conditionsUseActualTemperatureAndIndependentRainOnly() {
        val t=ZonedDateTime.parse("2026-01-01T06:00+05:45").toEpochSecond()
        val obs=listOf(Point("@A",t,instantRain=1),Point("@A",t+1,rain=1),
            Point("#",t+2,rain=7,suggested=2),Point("#",t+3,rain=1))
        assertEquals(setOf(t+3),obs.wetObservations("#"))
        assertEquals(setOf(t),obs.wetObservations("@A"))
        val groups=listOf(Check(t,3.0,-1.0),Check(t+43200,28.0,30.0))
            .byConditions(ZoneId.of("Asia/Kathmandu"),obs.wetObservations("@A"))
        assertEquals(listOf(4.0,-2.0,4.0,-2.0,4.0),groups.map { it.bias })
        assertTrue(groups.all { it.count==1 && it.dates==1 })
    }

    @Test fun fullYearOfHourlyChecksWithPartialModel() {
        val from=1700000000L
        val rows=buildList {
            repeat(365*24) { hour ->
                val t=from+hour*3600L
                add(Point("@A",t,temp=1.0))
                for(m in ForecastModel.entries) if(m!=ForecastModel.GEM || hour%2==0)
                    add(Point(m.name,t,24,t-86400,temp=m.ordinal.toDouble()))
            }
        }
        val ranks=ranking(rows,rows.filter { it.id=="@A" },24,from+YEAR,Field.TEMP,ForecastModel.entries,365)
        assertEquals(7,ranks.size)
        assertEquals(ForecastModel.GFS,ranks.first().model)
        assertTrue(ranks.all { it.pairs.size==4380 })
    }
}
