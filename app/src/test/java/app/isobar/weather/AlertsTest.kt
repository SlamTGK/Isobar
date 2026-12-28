package app.isobar.weather

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class AlertsTest {
    private val hour=Weather(ZonedDateTime.parse("2026-12-31T23:00+05:00"),null,null,null,null,null,null,null,null,null,null)
    private fun sample(i: Int)=hour.copy(time=hour.time.plusHours(i.toLong()))
    private fun check(vararg entries: Weather,rules: Rules=Rules())=Forecast(hour,entries.toList()).warnings(rules)

    @Test fun rainUsesPrecedingHour() {
        val rain=check(hour.copy(mm=9.0),sample(1).copy(mm=.1),sample(24).copy(mm=3.0),sample(25).copy(mm=8.0)).single()
        assertEquals(hour.time,rain.start)
        assertEquals(3.0,rain.peak,0.0)
    }
    @Test fun coldStartsAtZeroAndKeepsLowestTemperature() {
        val cold=check(hour.copy(temp=0.0),sample(8).copy(temp=-6.0),sample(24).copy(temp=-15.0)).single()
        assertEquals(hour.time,cold.start)
        assertEquals(-6.0,cold.peak,0.0)
    }
    @Test fun windIncludesGustsWithoutSpeed() {
        assertEquals(18.0,check(hour.copy(gust=15.0),sample(1).copy(speed=18.0)).single().peak,0.0)
        assertTrue(check(hour.copy(gust=14.99)).isEmpty())
    }
    @Test fun warningsFollowStartTime() {
        assertEquals(listOf(Risk.ICE,Risk.STORM),check(sample(2).copy(code=96),hour.copy(code=67)).map { it.risk })
    }
    @Test fun disabledAndMissing() {
        val rules=Rules().set(Risk.COLD,-1).set(Risk.WET,2)
        assertEquals(rules,Rules.decode(rules.encode()))
        assertTrue(check(hour.copy(temp=-25.0),sample(1).copy(mm=4.99),rules=rules).isEmpty())
        assertTrue(check(hour).isEmpty())
        assertEquals(Rules(),Rules.decode("broken"))
    }
    @Test fun repeatAfterTwelveHours() {
        val warning=check(hour.copy(code=95)).single()
        assertFalse(warning.due(100,101))
        assertTrue(warning.due(100,100+12*3600000L))
    }
    @Test fun partialHourStillShowsCurrentConditions() {
        val now=hour.copy(time=hour.time.plusMinutes(45))
        val risks=Forecast(now,listOf(hour.copy(temp=-9.0),sample(1).copy(code=95))).warnings(Rules())
        assertTrue(risks.first().ongoing)
        assertFalse(risks.last().ongoing)
        assertTrue(risks.first().due(0,100))
    }
}
