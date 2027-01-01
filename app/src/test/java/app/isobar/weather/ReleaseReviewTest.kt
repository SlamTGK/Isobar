package app.isobar.weather

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class ReleaseReviewTest {
    private val start=ZonedDateTime.parse("2026-01-01T08:00+05:00")
    private val base=Weather(start,1.0,0.0,1,3.0,0,50,0.0,10,20,1)
    private val data=Forecast(base,List(48) { base.copy(time=start.plusHours(it.toLong())) })

    @Test fun crossingRequiresDifferentSignsAndUnbrokenReadings() {
        val rules=Rules().set(Risk.ZERO,0)
        fun crossing(vararg temperatures:Double?)=Forecast(base,temperatures.mapIndexed { i,t ->
            base.copy(time=start.plusHours(i.toLong()),temp=t)
        }).warnings(rules).find { it.risk==Risk.ZERO }
        assertNull(crossing(-1.0,0.0,-1.0))
        assertNull(crossing(1.0,0.0,1.0))
        assertNull(crossing(-1.0,null,1.0))
        assertEquals(start.plusHours(3),crossing(-1.0,0.0,0.0,1.0)?.start)
        assertEquals(start.plusHours(1),crossing(1.0,-1.0)?.start)
    }

    @Test fun delayedEveningBelongsToPreviousDayEvenAfterNewYear() {
        val midnight=start.withHour(0)
        val plan=Schedule(evening=23)
        val scheduled=midnight.minusHours(1)
        assertEquals(scheduled,plan.scheduledAt(midnight.plusMinutes(119),23))
        assertNull(plan.scheduledAt(midnight.plusHours(2),23))
        assertNull(plan.copy(from=22,until=7).scheduledAt(midnight,23))
        assertNull(plan.scheduledAt(midnight,-1))
    }

    @Test fun deliveryWindowUsesRealElapsedTimeDuringClockChanges() {
        val now=ZonedDateTime.parse("2026-03-29T04:50+02:00[Europe/Berlin]")
        assertEquals(1,Schedule().scheduledAt(now,1)?.hour)
        val autumn=ZonedDateTime.parse("2026-10-25T03:00+01:00[Europe/Berlin]")
        assertNull(Schedule().scheduledAt(autumn,1))
    }

    @Test fun missingFavoritesFreeNotificationSlots() {
        val city=City("A",10.0,15.0)
        val plan=Schedule(7,19,true,22,6,setOf(city.key,"20.0,12.0"))
        assertEquals(plan.copy(extra=setOf(city.key)),plan.forFavorites(listOf(city)))
    }

    @Test fun nightEndsAtSixOnClockChangeDays() {
        for(date in listOf("2026-03-28","2026-10-24")) {
            val t=ZonedDateTime.parse("${date}T12:00:00${if(date.contains("-03-")) "+01:00" else "+02:00"}[Europe/Berlin]")
            val hours=List(36) {
                val time=t.plusHours(it.toLong())
                base.copy(time=time,temp=when(time.hour) { 5 -> -5.0; 6 -> -10.0; else -> 3.0 })
            }
            val forecast=Forecast(hours.first(),hours)
            assertTrue(forecast.brief(Units()).first().contains("ночью до −5°"))
            assertEquals(-5.0,forecast.timeline(false,Mode.SINGLE,1,1).single().night)
        }
    }

    @Test fun iceWarningUsesFutureRainOnly() {
        fun ice(index:Int)=data.copy(hours=data.hours.mapIndexed { i,w ->
            if(i==index) w.copy(mm=2.0,temp=-1.0) else w
        }).brief(Units()).any { it.contains("гололедица") }
        assertFalse(ice(0))
        assertTrue(ice(24))
    }

    @Test fun walkAvoidsStormAtEndOfInterval() {
        val hours=data.hours.take(3).mapIndexed { i,w -> if(i==2) w.copy(code=95) else w }
        assertFalse(Forecast(base,hours).brief(Units()).any { it.contains("прогулки") })
    }

    @Test fun cacheExpiresOnLocalDateChange() {
        val time=start.withHour(23).withMinute(45)
        val stamp=time.toInstant().toEpochMilli()
        val report=Report("cached",data.copy(now=base.copy(time=time)),stamp)
        assertTrue(report.fresh(stamp+14*60000))
        assertFalse(report.fresh(stamp+15*60000))
        assertFalse(report.fresh(stamp-1))
    }

    @Test fun namedWidgetCacheWinsOnlyWhenNewerAndReadable() {
        val suffix=ForecastModel.GFS.suffix(City("A",1.0,2.0))
        val prefs=mapOf("cache$suffix" to "older","updated$suffix" to 30L,
            "widgetCache$suffix" to "recent","widgetStamp$suffix" to 40L,"widgetStamp" to 80L,"widgetCache" to "other")
        assertEquals("recent",prefs.cachedReport(suffix) { data }?.raw)
        assertEquals("older",prefs.cachedReport(suffix) { require(it!="recent"); data }?.raw)
        val newest=Report("memory",data,60)
        assertSame(newest,prefs.cachedReport(suffix,newest) { error("Unexpected decode") })
    }

    @Test fun restoreFromOneSnapshotWithBrokenOrMissingCaches() {
        val suffix=ForecastModel.GFS.suffix(City("A",1.0,2.0))
        val snapshot=mapOf("cache" to "main","updated" to 20L,
            "cachePrevious" to "old","updatedPrevious" to 10L,"cache:other" to "unrelated","updated:other" to 99L)
        val read=mutableListOf<String>()
        fun decode(s:String):Forecast { read.add(s);require(s!="bad");return data }
        assertNull(snapshot.restoreReports(suffix,null,::decode).second)
        assertEquals(listOf("main"),read)
        val widget=snapshot+mapOf("widgetCache" to "new","widgetStamp" to 30L)
        val (current,old)=widget.restoreReports(suffix,null,::decode)
        assertEquals("new",current!!.raw)
        assertEquals("main",old!!.raw)
        val damaged=widget+mapOf("widgetCache" to "bad","cache" to "bad")
        assertEquals("old",damaged.restoreReports(suffix,null,::decode).first!!.raw)
        assertNull((damaged+("cachePrevious" to "bad")).restoreReports(suffix,null,::decode).first)
        val saved=damaged+mapOf("cache$suffix" to "saved","updated$suffix" to 20L)
        assertEquals("saved",saved.restoreReports(suffix,null,::decode).first!!.raw)
    }

    @Test fun fallbackPicksNewestReadableCopyWhenMainTimestampIsLost() {
        val suffix=":city"
        val snapshot=mapOf("cachePrevious" to "previous","updatedPrevious" to 20L,
            "cache$suffix" to "favorite","updated$suffix" to 10L,"widgetStamp" to 50L,"widgetCache" to "broken")
        fun decode(raw:String):Forecast { require(raw!="broken");return data }
        val (recovered,old)=snapshot.restoreReports(suffix,null,::decode)
        assertEquals("previous",recovered?.raw)
        assertNull(old)
        val (newer,previous)=(snapshot+("updated$suffix" to 30L)).restoreReports(suffix,null,::decode)
        assertEquals("favorite",newer?.raw)
        assertEquals("previous",previous?.raw)
    }

    @Test fun graphClicksKeepInheritingTheCommonStyle() {
        val common=WidgetStyle(opacity=50,hours=48,minutes=180)
        val prefs=mapOf("widgets" to common.encode(),"widgetMetric:9" to "PRESSURE")
        assertEquals(common.copy(metric=Metric.PRESSURE),WidgetConfig(prefs).style(9))
        assertEquals(common,WidgetConfig(prefs).style(10))
        val changed=common.copy(hours=72,dark=false)
        val config=WidgetConfig(prefs+("widgets" to changed.encode()))
        assertEquals(changed.copy(metric=Metric.PRESSURE),config.style(9))
    }

    @Test fun modelOverrideUsesIndependentCacheAfterCityChange() {
        val prefs=mapOf("lat" to "1.0","lon" to "2.0","instance:5" to WidgetStyle(model="gfs_global").encode())
        assertEquals(":gfs_global:1.0,2.0",WidgetConfig(prefs).target(5).suffix)
        assertEquals(":gfs_global:3.0,2.0",WidgetConfig(prefs+("lat" to "3.0")).target(5).suffix)
        assertEquals("",WidgetConfig(prefs+("forecastModel" to "gfs_global")).target(5).suffix)
    }

    @Test fun metarNearestReadingIncludesBothFifteenMinuteBoundaries() {
        val sample=Estimate(ForecastModel.GFS,0,21600,6,5.0)
        fun error(vararg offsets:Int)=scores(listOf(sample),offsets.map {
            Observation("A",21600L+it,5.0+it,1.0)
        },6,25000).singleOrNull()?.error
        assertEquals(900.0,error(-900))
        assertEquals(900.0,error(900))
        assertNull(error(-901,901))
        assertEquals(10.0,error(100,-10,500))
        assertEquals(0.0,error(90,0,-100))
    }

    @Test fun backupAcceptsLegacySettingsButRejectsDamagedEncodings() {
        assertTrue(validSetting("rules","0,0,1,0,0"))
        assertTrue(validSetting("widgets","85:true:0:60"))
        assertTrue(validSetting("appearance","0:13:0:2:0:false:false:false:false"))
        assertTrue(validSetting("features",Features().encode()))
        assertTrue(validSetting("schedule",Schedule().encode()))
        assertFalse(validSetting("rules","0,0,1,0,99"))
        assertFalse(validSetting("schedule","7|23|true"))
        assertFalse(validSetting("order:h","666666"))
        assertFalse(validSetting("profile1","broken"))
        assertFalse(validSetting("features","BROKEN|TEMP|||"))
    }
}
