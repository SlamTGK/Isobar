package app.isobar.weather

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class UpdateTest {
    private val base=Weather(ZonedDateTime.parse("2026-01-02T08:00+05:00"),1.0,0.0,1,3.0,0,50,0.0,10,20,1,1000.0)
    private val hours=(-32..48).map { base.copy(time=base.time.plusHours(it.toLong())) }

    @Test fun briefPrecipitationUsesEndOfAccumulation() {
        val data=Forecast(base,hours.map { if(it.time==base.time.plusHours(2)) it.copy(mm=1.0,code=71) else it })
        val lines=data.brief(Units())
        assertTrue(lines.any { it.startsWith("Снег с 09:00 до 10:00") })
        assertTrue(lines.none { it.contains("08:00–10:00") })
        assertTrue(data.brief(Units(),true).first().startsWith("Завтра"))
    }
    @Test fun missingRainIsNotDryWeather() {
        val lines=Forecast(base,hours.map { it.copy(mm=null) }).brief(Units())
        assertFalse(lines.any { it.contains("без заметных") || it.contains("прогулки") })
    }
    @Test fun deltaInFahrenheitDoesNotAdd32() {
        val data=Forecast(base,hours.map { if(it.time.dayOfMonth==1) it.copy(temp=-4.0) else it })
        assertTrue(data.brief(Units(fahrenheit=true)).any { it.contains("на 9° теплее") })
    }
    @Test fun modelChangesUseSameTime() {
        val data=Forecast(base,hours)
        val old=Forecast(base,hours.map { it.copy(temp=4.0) })
        val lines=data.brief(Units(),old=old,other=old)
        assertEquals(2,lines.count { it.contains("на 3° холоднее") })
    }
    @Test fun oldRulesLeaveNewWarningsOff() {
        assertEquals(Rules(),Rules.decode("0,0,1,0,0"))
        assertFalse(Forecast(base,hours.map {it.copy(temp=42.0)}).warnings(Rules()).any { it.risk==Risk.HEAT })
    }
    @Test fun dropAndZeroCrossing() {
        val data=Forecast(base,hours.map { if(it.time==base.time.plusHours(1)) it.copy(pressureHpa=992.0,temp=-1.0) else it })
        val risks=data.warnings(Rules().set(Risk.DROP,1).set(Risk.ZERO,0).set(Risk.COLD,-1))
        assertEquals(listOf(Risk.DROP,Risk.ZERO),risks.map { it.risk })
        assertEquals(8.0,risks.first().peak,0.0)
    }
    @Test fun customThresholdRoundTrip() {
        val rules=Rules().set(Risk.HEAT,0).copy(custom=mapOf(Risk.HEAT to 31.5,Risk.COLD to -37.0))
        assertEquals(rules,Rules.decode(rules.encode()))
        val data=Forecast(base,hours.map { it.copy(temp=31.4) })
        assertTrue(data.warnings(rules).isEmpty())
        assertTrue(Rules.decode("=NaN").custom.isEmpty())
    }
    @Test fun quietAcrossMidnightAndMissedDelivery() {
        val s=Schedule(7,21,true,22,8,setOf("12.0,10.0","42.0,13.0"))
        assertEquals(s,Schedule.decode(s.encode()))
        assertTrue(s.quiet(23))
        assertNull(s.scheduledAt(base.time.withHour(7),s.morning))
        assertNotNull(s.scheduledAt(base.time,s.morning))
        assertNull(s.scheduledAt(base.time.withHour(10),s.morning))
        assertFalse(Schedule().quiet(1))
    }
    @Test fun accuracyRejectsLateAndDuplicateForecasts() {
        val sample=Estimate(ForecastModel.GFS,0,86400,24,-9.0)
        val obs=Observation("UAUU",86400,-12.0,6.0)
        val result=scores(listOf(sample,sample,sample.copy(issued=1,model=ForecastModel.ICON)),listOf(obs),24,87000)
        assertEquals(Score(ForecastModel.GFS,3.0,1),result.single())
        assertTrue(scores(listOf(sample),listOf(obs.copy(time=85000)),24,87000).isEmpty())
        assertTrue(scores(listOf(sample),listOf(obs),24,40*86400L).isEmpty())
    }
    @Test fun versionsCompareNumerically() {
        assertTrue(newerVersion("v1.10","1.9"))
        assertFalse(newerVersion("v1.1","1.2-dev"))
        assertFalse(newerVersion("v1.2.0","1.2"))
        assertTrue(newerVersion("v1.2","1.2-dev"))
    }
    @Test fun widgetPeriodsAndAppearance() {
        val s=WidgetStyle(hours=72,days=10,metric=Metric.WIND,city="53.2,63.5",model="gem_global")
        assertEquals(s,WidgetStyle.decode(s.encode()))
        assertEquals(72,demo().widgetSlots(WidgetKind.GRAPH,s).sumOf { it.span })
        assertEquals(10,demo().widgetSlots(WidgetKind.LONG,s).size)
        val a=Appearance(theme=2,accent=3,line=2,night=5,icons=1)
        assertEquals(a,Appearance.decode(a.encode()))
        assertEquals(Appearance(),Appearance.decode("0:13:0:2:0:false:false:false:false"))
    }
}
