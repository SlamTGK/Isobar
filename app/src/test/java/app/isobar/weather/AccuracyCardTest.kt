package app.isobar.weather

import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class AccuracyCardTest {
    private val now=1800000000L
    private val site=Point("@UAUU",now,temp=-5.0,km=4.8)
    private val models=listOf(ForecastModel.GFS,ForecastModel.ICON)
    private fun snapshot(rows:List<Point>,source:String="",time:Long=now)=
        accuracySnapshot(rows,source,time,ZoneOffset.UTC,models,ForecastModel.GFS,30)

    @Test fun stationRespectsPinExpiryAndDiary() {
        val rows=listOf(site,site.copy(id="@UACC",km=2.0))
        assertEquals(site,snapshot(rows,"@UAUU",now+10800).site)
        assertNull(snapshot(rows,"@UAUU",now+10801).site)
        assertNull(snapshot(rows,"@UAAA").site)
        assertNull(snapshot(rows,"#").site)
        assertTrue(snapshot(rows,"#").diary)
        assertEquals("@UACC",snapshot(rows,"+").site?.id)
    }

    @Test fun onlyCommonCurrentPredictionsCount() {
        val base=Point("GFS",now,temp=-7.0)
        val other=Point("ICON",now,temp=-5.0)
        val rows=listOf(site,base,other.copy(lead=24,issued=now-86400),other.copy(t=now-3600))
        assertEquals(0,snapshot(rows).count)
        val checked=snapshot(rows+other)
        assertEquals(1,checked.count)
        assertEquals(2.0,checked.error!!,0.001)
        assertFalse(checked.caption(Units(),ForecastModel.GFS).contains("ошибка"))
    }

    @Test fun displayPrimaryErrorAfterEnoughDatesAndConvertDifference() {
        val rows=(0 until 35).flatMap { i ->
            val t=now-i*6*3600L
            listOf(site.copy(t=t,issued=t),Point("GFS",t,temp=-7.0),Point("ICON",t,temp=-5.0))
        }
        val s=snapshot(rows,"+")
        assertEquals(35,s.count)
        assertTrue(s.caption(Units(true),ForecastModel.GFS).contains("GFS: 3,6 °F"))
        assertFalse(s.copy(dates=6).caption(Units(),ForecastModel.GFS).contains("ошибка"))
    }
}
