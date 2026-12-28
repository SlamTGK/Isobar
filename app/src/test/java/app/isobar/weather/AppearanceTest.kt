package app.isobar.weather

import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    @Test fun convertBeforeRounding() {
        val units=Units(fahrenheit=true,wind=WindUnit.KMH)
        assertEquals(32,units.temp(0.0))
        assertEquals(15,units.temp(-9.4))
        assertEquals(-40,units.temp(-40.0))
        assertEquals(9,units.speed(2.4))
        assertEquals(22,Units(wind=WindUnit.MPH).speed(10.0))
        assertEquals(19,Units(wind=WindUnit.KT).speed(10.0))
        assertNull(units.speed(null))
        assertNull(units.temp(null))
    }
    @Test fun amountsAndDistances() {
        val units=Units(inches=true,miles=true)
        assertEquals("1,00",units.amount(25.4))
        assertEquals("<0,01",units.amount(0.1))
        assertEquals("0,00",units.amount(0.0))
        assertEquals("—",units.rainText(null))
        assertEquals("1,0 ми",units.visibility(1609))
        assertEquals("700 м",Units().visibility(700))
    }
    @Test fun appearanceSurvivesRestart() {
        val style=Appearance(3,16,30,4,Units(true,WindUnit.KT,true,true,true))
        assertEquals(style,Appearance.decode(style.encode()))
        assertEquals(Appearance(),Appearance.decode("bad"))
        assertEquals(16,Appearance.decode(null,true).font)
    }
    @Test fun orderIsIndependentOfVisibility() {
        val original=Options()
        val moved=original.move(2,-1)
        assertEquals(listOf(4,3,5),moved.plotRows(Metric.TEMP))
        assertEquals(listOf(3,4,5),original.plotRows(Metric.TEMP))
        assertEquals(moved.order,parseRows(moved.order.joinToString("")))
        assertEquals(defaultRows,parseRows("333333"))
        assertEquals(original,original.move(0,-1))
    }
}
