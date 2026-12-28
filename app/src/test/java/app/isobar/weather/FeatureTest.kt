package app.isobar.weather

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlin.math.abs

class FeatureTest {
    private val start=ZonedDateTime.parse("2026-01-01T00:00:00+05:00")
    private val samples=List(96) { i ->
        Weather(start.plusHours(i.toLong()),i.toDouble(),i-4.0,0,0.0,0,50,1.0,30,60,3,
            pressureHpa=1000.0+i,dew=-5.0,visibilityM=18000,snowCm=12.3,soil=-2.0)
    }
    private val forecast=Forecast(samples[36],samples)

    @Test fun oldPreferencesKeepTheOldTabs() {
        val f=Features.decode(null)
        assertEquals(Metric.entries.take(5),f.tabs)
        assertTrue(f.stacked.isEmpty())
        assertFalse(Feature.MAP in f)
        assertEquals(f,Features.decode("invalid"))
    }
    @Test fun featuresRoundTripIncludingEmptySets() {
        val f=Features(setOf(Feature.ZOOM,Feature.LUNAR),Metric.entries,listOf(Metric.MOON,Metric.WIND),
            setOf(Metric.WIND),emptySet())
        assertEquals(f,Features.decode(f.encode()))
        assertEquals(Features(),Features.decode(Features().encode()))
    }
    @Test fun pressureChangesUseElapsedHours() {
        assertEquals(12,forecast.pressureDelta(samples[36].time,12,Units(hpa=true)))
        assertEquals(9,forecast.pressureDelta(samples[36].time.plusMinutes(45),12,Units()))
        assertNull(forecast.pressureDelta(start,3,Units()))
    }
    @Test fun dailyApparentTemperatureUsesDayThenNextNight() {
        val slot=forecast.timeline(false,Mode.SINGLE,1,1).single()
        assertEquals(37.0,slot.w.feels)
        assertEquals(38.0,slot.feelsNight)
    }
    @Test fun yesterdayUsesMatchingLocalHoursAndSpans() {
        val list=forecast.today(5)
        assertEquals(24,list.sumOf { it.span })
        val prev=forecast.previous(list.last())!!
        assertEquals(4.0,prev.w.mm)
        assertEquals(20,prev.w.time.hour)
        assertEquals(1,prev.w.time.dayOfMonth)
        assertNull(forecast.previous(prev))
    }
    @Test fun dayLengthFollowsDst() {
        val s=ZonedDateTime.parse("2026-10-25T00:00+02:00[Europe/Berlin]")
        val data=samples.mapIndexed { i,w -> w.copy(time=s.plusHours(i.toLong())) }
        assertEquals(25,Forecast(data[10],data).today(1).size)
    }
    @Test fun newMetricUnitsAndMissingValues() {
        val slot=Slot(samples.first())
        assertEquals(12,Metric.SNOW.lines(slot).first)
        assertEquals(23,Units(fahrenheit=true).lines(Metric.DEW,slot).first)
        assertEquals(11,Units(miles=true).lines(Metric.VISIBILITY,slot).first)
        assertNull(Metric.SOIL.lines(slot.copy(w=slot.w.copy(soil=null))).first)
    }
    @Test fun nightIncludesSunsetButNotSunrise() {
        val sun=Daylight(LocalTime.of(9,0),LocalTime.of(17,0),480)
        assertFalse(samples[9].copy(sun=sun).isNight())
        assertTrue(samples[17].copy(sun=sun).isNight())
        assertFalse(samples[0].copy(sun=Daylight(null,null,1440)).isNight())
    }
    @Test fun knownNewAndFullMoon() {
        assertTrue(moonLight(ZonedDateTime.parse("2024-04-08T18:21Z")).percent<2)
        assertTrue(moonLight(ZonedDateTime.parse("2024-04-23T23:49Z")).percent>98)
    }
    @Test fun projectionAndDateLine() {
        val center=GeoPoint.at(53.21,179.99)
        val grid=Bounds(center,.04,.02).grid()
        assertEquals(25,grid.size)
        assertEquals(53.21,grid[12].lat,.0001)
        assertEquals(179.99,grid[12].lon,.0001)
        assertTrue(grid[14].lon<0)
        assertTrue(grid[0].lat>grid[24].lat)
        assertTrue(distanceKm(City("",0.0,179.99),0.0,-179.99)<3)
    }
    @Test fun contoursCrossPressureGradientAndSkipGaps() {
        val points=Bounds(GeoPoint(.5,.5),.4,.4).grid()
        var count=0
        contours(points,List(25) { 1001.0+2*(it%5) }) { a,b ->
            assertTrue(abs(a.x-b.x)<1e-6)
            count++
        }
        assertTrue(count>0)
        contours(points,List(25) { null }) { _,_ -> fail() }
    }
    @Test fun magneticStormThresholds() {
        assertEquals("ниже порога бури",storm(4.67))
        assertTrue(storm(5.0).endsWith("G1"))
        assertTrue(storm(9.0).endsWith("G5"))
    }
}
