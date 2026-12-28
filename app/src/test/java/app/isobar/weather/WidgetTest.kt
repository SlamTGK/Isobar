package app.isobar.weather

import org.junit.Assert.*
import org.junit.Test

class WidgetTest {
    @Test fun smallDisplaysUseSmallerImages() {
        assertEquals(1,widgetScale(WidgetKind.DAYS,320,640))
        assertEquals(2,widgetScale(WidgetKind.DAYS,360,854))
        assertEquals(3,widgetScale(WidgetKind.DAYS,1080,2400))
    }
    @Test fun styleRoundTrip() {
        for(period in WidgetStyle.periods) {
            val style=WidgetStyle(0,false,2,period)
            assertEquals(style,WidgetStyle.decode(style.encode()))
        }
        assertEquals(WidgetStyle(),WidgetStyle.decode("bad"))
        assertEquals(WidgetStyle(100,true,3,60),WidgetStyle.decode("130:true:9:-1"))
    }
    @Test fun hoursCoverOneDay() {
        val forecast=demo()
        val slots=forecast.widgetSlots(WidgetKind.HOURS)
        assertEquals(8,slots.size)
        assertEquals(24,slots.sumOf { it.span })
        assertEquals(forecast.now.time,slots.first().w.time)
    }
    @Test fun currentAndWeek() {
        val forecast=demo()
        assertEquals(forecast.now,forecast.widgetSlots(WidgetKind.NOW).single().w)
        val days=forecast.widgetSlots(WidgetKind.DAYS)
        assertEquals(7,days.size)
        assertTrue(days.all { it.day && it.night!=null })
    }
}
