package app.isobar.weather

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class ForecastTest {
    @Test fun dailyComparisonRespectsLayoutAndReusesTheSameAggregation() {
        val daily=f.timeline(false,Mode.DOUBLE,1,15)
        for(mode in Mode.entries) {
            val visible=f.timeline(false,mode,1,7).filter { it.day }
            for(day in daily) {
                assertSame(visible.find(day::sameInterval),f.match(day,false,mode,1,7))
                assertNull(f.match(day,true,mode,1,7))
            }
        }
        val newer=f.copy(hours=hours.map { it.copy(temp=42.0) })
        assertEquals(42.0,newer.match(daily.first(),false,Mode.DOUBLE,1,7)?.w?.temp)
    }

    @Test fun fixedDayKeepsTheSelectedHourInsideItsNewInterval() {
        val date=start.toLocalDate()
        val single=f.hoursOn(date,1)
        val wider=f.hoursOn(date,3)
        val keys=wider.map { it.selectionKey() }
        for(i in single.indices) {
            assertEquals(i/3,wider.selectedColumn(keys,single[i].selectionKey(),f.now,true))
        }
        assertEquals(0,wider.selectedColumn(keys,"",f.now,true))
        assertEquals(-1,wider.selectedColumn(keys,"",f.now,false))
        assertEquals(-1,emptyList<Slot>().selectedColumn(emptyList(),"",f.now,true))
    }

    @Test fun hourlyReadingEqualToCurrentWeatherIsStillAnInterval() {
        val slot=Slot(f.now.copy())
        assertEquals(-1,listOf(slot).selectedColumn(listOf(slot.selectionKey()),"",f.now,false))
        assertEquals(0,listOf(Slot(f.now)).selectedColumn(listOf(slot.selectionKey()),"",f.now,false))
    }

    @Test fun comparisonMatchesDateAcrossLayouts() {
        val day=f.timeline(false,Mode.MIX,2,7).last()
        assertEquals(day,f.match(day,false,Mode.DOUBLE,2,7))
        assertNull(f.match(day,false,Mode.MIX,2,5))
    }
    @Test fun comparisonRejectsDifferentIntervals() {
        val first=f.timeline(true,Mode.MIX,2,24).first()
        assertEquals(first,f.match(first,true,Mode.MIX,2,24))
        assertNull(f.match(first,true,Mode.MIX,4,24))
    }
    @Test fun metricsKeepTheSameForecastSlot() {
        val slot = Slot(f.now.copy(temp=5.0, speed=3.0, gust=9.0, humidity=72,pressureHpa=1013.25),
            day=true,night=-4.0)
        assertEquals(5 to -4, Metric.TEMP.lines(slot))
        assertEquals(760 to null, Metric.PRESSURE.lines(slot))
        assertEquals(3 to 9, Metric.WIND.lines(slot))
        assertEquals(72 to null, Metric.HUMIDITY.lines(slot))
    }
    @Test fun missingReadingsAndZeroAreDifferent() {
        val missing = Slot(f.now.copy(mm=null,humidity=null))
        assertNull(Metric.HUMIDITY.lines(missing).first)
        assertNull(listOf(missing).rainPeak())
        val dry = Slot(f.now.copy(mm=0.0))
        assertEquals(0.0,listOf(dry).rainPeak())
        assertEquals(0.5,listOf(missing,dry,Slot(f.now)).rainPeak())
    }
    @Test fun pressureIsConvertedOnlyWhenPresent() {
        assertNull(f.now.pressureMm)
        assertEquals(760,f.now.copy(pressureHpa=1013.25).pressureMm)
    }

    @Test fun dayUsesNoonDetailsAndDaytimePeakGust() {
        val enriched = hours.mapIndexed { i,w -> w.copy(gust=(i%24).toDouble(),dew=i%24-12.0,visibilityM=i*100) }
        val forecast = Forecast(enriched[14],enriched)
        val day = forecast.timeline(false,Mode.SINGLE,1).first().w
        assertEquals(17.0,day.gust)
        assertEquals(0.0,day.dew)
        assertEquals(1200,day.visibilityM)
        assertEquals(14.0,forecast.timeline(true,Mode.MIX,2).first().w.gust)
    }
    private val start = ZonedDateTime.parse("2026-12-27T00:00:00+05:00")
    private val hours = List(384) { i ->
        Weather(start.plusHours(i.toLong()),i%24-10.0,0.0,0,2.0,180,50,0.5,i%24,20,1)
    }
    private val f = Forecast(hours[14],hours)

    @Test fun localDaysAcrossClockChanges() {
        for((date,length) in listOf("2026-03-29" to 23,"2026-10-25" to 25)) {
            val midnight=java.time.LocalDate.parse(date).atStartOfDay(java.time.ZoneId.of("Europe/Berlin"))
            val samples=List(48) { hour -> f.now.copy(time=midnight.plusHours(hour.toLong()),mm=1.0) }
            val forecast=Forecast(samples.first(),samples)
            val today=forecast.timeline(false,Mode.SINGLE,1,1).single()
            assertEquals(length,today.span)
            assertEquals(length.toDouble(),today.w.mm)
            val hourly=forecast.timeline(true,Mode.SINGLE,1,length)
            assertEquals(length,hourly.map { it.w.time.toInstant() }.distinct().size)
            assertEquals(length.toDouble(),hourly.sumOf { it.w.mm!! },0.0)
        }
    }

    @Test fun missingHourCannotBeReplacedByDuplicate() {
        val samples=hours.toMutableList().apply { this[15]=this[16] }
        assertNull(f.copy(hours=samples).timeline(true,Mode.MIX,2,6).first().w.mm)
    }

    @Test fun nowThenTomorrowWithoutIntermediateHours() {
        for(period in dayPeriods) {
            val slots=f.timeline(false,Mode.NOW_DAYS,1,period)
            assertEquals(period,slots.size)
            assertEquals(Slot(f.now),slots.first())
            assertEquals(f.timeline(false,Mode.SINGLE,1,period).drop(1),slots.drop(1))
        }
    }
    @Test fun missingOverlayIntervalsStayEmpty() {
        val slots=f.timeline(true,Mode.MIX,2,6)
        val other=listOf(slots[2],slots[0].copy(span=1))
        assertEquals(listOf(null,null,slots[2]),slots.align(other))
        val days=f.timeline(false,Mode.NOW_DAYS,1,5)
        assertNull(days.align(f.timeline(false,Mode.SINGLE,1,5)).first())
        assertEquals(days.drop(1),days.align(days.drop(1)).drop(1))
    }

    @Test fun allModesCoverFifteenLocalDates() {
        Mode.entries.forEach { mode ->
            val slots = f.timeline(false, mode, 2)
            assertEquals(15,slots.map { it.w.time.toLocalDate() }.distinct().size)
            assertTrue(slots.zipWithNext().all { (a,b) -> a.w.time < b.w.time })
            assertEquals(-10.0,slots.last().night)
            assertEquals(7.0,slots.last().w.temp)
        }
    }
    @Test fun lateEveningJoinsTomorrowDirectly() {
        val slots = Forecast(hours[23],hours).timeline(false,Mode.MIX,2)
        assertEquals(15,slots.size)
        assertEquals(hours[23],slots.first().w)
        assertTrue(slots[1].day)
    }
    @Test fun intervalsDoNotDoubleCountRain() {
        val slots = f.timeline(true,Mode.MIX,5)
        assertEquals(24,slots.sumOf { it.span })
        assertEquals(4,slots.last().span)
        assertEquals(12.0,slots.sumOf { it.w.mm!! },0.0001)
        assertEquals(19,slots.first().w.chance)
    }
    @Test fun missingPrecipitationIsNotDry() {
        val incomplete = f.copy(hours=hours.filterIndexed { i,_ -> i!=15 })
        assertNull(incomplete.timeline(true,Mode.MIX,2).first().w.mm)
    }
    @Test fun everyHourPeriodCoversSelectedDuration() {
        for (hours in hourPeriods) for (compact in listOf(true,false)) for (requested in listOf(0,1,5,12)) {
            val step = hourStep(hours,requested,compact)
            val slots = f.timeline(true,Mode.MIX,step,hours)
            assertEquals(hours,slots.sumOf { it.span })
            assertTrue(slots.size<=18)
            assertEquals(hours*0.5,slots.sumOf { it.w.mm!! },0.0001)
        }
    }
    @Test fun dayPeriodsCountTodayOnce() {
        for (days in dayPeriods) for (mode in Mode.entries) {
            val slots = f.timeline(false,mode,2,days)
            assertEquals(days,slots.map { it.w.time.toLocalDate() }.distinct().size)
            assertEquals(start.toLocalDate().plusDays(days-1L),slots.last().w.time.toLocalDate())
        }
    }
}
