package app.isobar.weather

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime
import java.time.ZonedDateTime

class PlotLayersTest {
    private fun List<Slot>.temperatureLabels(values:List<Int?>,selected:Int):Map<Int,Float> {
        val labels=TemperatureLabels(this,values)
        return indices.mapNotNull { i -> labels.position(i,selected)?.let { i to it } }.toMap()
    }

    private val f=demo()

    @Test fun fogInAnIntervalSurvivesNoonAndPrecipitation() {
        val start=ZonedDateTime.parse("2026-12-31T00:00:00Z")
        val hours=List(49) { i ->
            f.now.copy(time=start.plusHours(i.toLong()),code=when(i) {
                3 -> 45
                12 -> 71
                24 -> 48
                else -> 0
            },mm=if(i==12) 1.0 else 0.0)
        }
        val forecast=Forecast(hours.first(),hours)
        val days=forecast.timeline(false,Mode.SINGLE,1,2)
        assertEquals(71,days.first().w.code)
        assertTrue(days.first().description().contains("туман"))
        assertEquals(0,days.last().w.code)
        assertTrue(days.last().fog)
        assertEquals(listOf(false,true,false),forecast.timeline(true,Mode.MIX,2,6).map { it.fog })
        assertTrue(Slot(hours[24]).fog)
        assertFalse(Slot(hours.first().copy(visibilityM=200)).fog)
    }

    @Test fun strongWindUsesSpeedBeforeUnitConversionAndIgnoresGusts() {
        assertTrue(f.now.copy(speed=15.0).strongWind)
        assertFalse(f.now.copy(speed=14.99,gust=25.0).strongWind)
        assertFalse(f.now.copy(speed=null,gust=20.0).strongWind)
        val units=Units(wind=WindUnit.KMH)
        val slot=Slot(f.now.copy(speed=15.0,gust=20.0))
        assertEquals("54 км/ч",GraphLayer.WIND.reading(slot,units))
        assertEquals("72 км/ч",GraphLayer.GUST.reading(slot,units))
        assertEquals(listOf(.75f),GraphLayer.WIND.fractions(listOf(slot),pairedWind=true))
        assertEquals(listOf(1f),GraphLayer.GUST.fractions(listOf(slot),pairedWind=true))
    }

    @Test fun overlayScalesKeepMissingPointsAndUseDifferentUnits() {
        val slots=listOf(Slot(f.now.copy(pressureHpa=1000.0,speed=3.0,humidity=15)),
            Slot(f.now.copy(pressureHpa=null,speed=0.0,humidity=null)),
            Slot(f.now.copy(pressureHpa=1020.0,speed=6.0,humidity=60)))
        assertEquals(listOf(0f,null,1f),GraphLayer.PRESSURE.fractions(slots))
        assertEquals(listOf(.5f,0f,1f),GraphLayer.WIND.fractions(slots))
        assertEquals(listOf(.15f,null,.6f),GraphLayer.HUMIDITY.fractions(slots))
        assertEquals(listOf(.5f),GraphLayer.PRESSURE.fractions(slots.take(1)))
        assertEquals(listOf(null),GraphLayer.PRESSURE.fractions(listOf(slots[1])))
        assertEquals(listOf(0f),GraphLayer.WIND.fractions(listOf(slots[1])))
    }

    @Test fun layerPreferencesAreOptionalAndValidatedOnRestore() {
        assertTrue(GraphLayer.decode(null).isEmpty())
        assertEquals(listOf(GraphLayer.WIND,GraphLayer.PRESSURE),
            GraphLayer.decode("WIND,OTHER,WIND,PRESSURE,GUST"))
        assertTrue(validSetting("graphLayers","WIND,PRESSURE"))
        assertTrue(validSetting("graphLayers",""))
        assertFalse(validSetting("graphLayers","WIND,WIND"))
        assertFalse(validSetting("graphLayers","WIND,HUMIDITY,GUST"))
    }

    @Test fun repeatedTemperaturesUseTheMiddleUntilSelected() {
        val slots=List(5) { Slot(f.now) }
        val temps=listOf(-15,-15,-15,-14,-14)
        assertEquals(mapOf(1 to 1f,3 to 3.5f),slots.temperatureLabels(temps,-1))
        assertEquals(mapOf(0 to 0f,3 to 3.5f),slots.temperatureLabels(temps,0))
        assertEquals(mapOf(1 to 1f,4 to 4f),slots.temperatureLabels(temps,4))
    }

    @Test fun missingValuesAndDailyBoundaryBreakGroups() {
        val slots=List(5) { Slot(f.now,day=it>0) }
        assertEquals(mapOf(0 to 0f,1 to 1f,3 to 3.5f),slots.temperatureLabels(listOf(4,4,null,4,4),-1))
        assertEquals(mapOf(2 to 2.5f),slots.temperatureLabels(listOf(null,-2,-2,-2,-2),-1))
        assertFalse(Feature.GROUP_TEMP in Features())
        val settings=Features(enabled=setOf(Feature.GROUP_TEMP))
        assertEquals(settings,Features.decode(settings.encode()))
    }

    @Test fun lightUsesTickCentreAndExactMinutes() {
        val w=f.now.copy(time=ZonedDateTime.parse("2026-12-31T16:00:00Z"),
            sun=Daylight(LocalTime.of(9,0),LocalTime.of(16,36),456))
        val s=Slot(w,span=2)
        val sections=s.lightSections()
        assertEquals(2,sections.size)
        assertEquals(LightSection(0f,.8f,true),sections.first())
        assertEquals(LightSection(.8f,1f,false),sections.last())
        assertEquals(.375f,s.copy(day=true).lightSections().first().end,0.00001f)
        assertEquals("16",s.hourTick())
        assertEquals("16:15",Slot(w.copy(time=w.time.withMinute(15))).hourTick())
    }

    @Test fun daylightCanCrossMidnightOrBeMissing() {
        val w=f.now.copy(time=ZonedDateTime.parse("2026-12-31T00:00:00Z"),
            sun=Daylight(LocalTime.of(21,0),LocalTime.of(3,0),360))
        assertEquals(listOf(LightSection(0f,1f,true)),Slot(w,span=4).lightSections())
        assertEquals(listOf(LightSection(0f,1f,false)),Slot(w.copy(sun=Daylight(null,null,0))).lightSections())
        assertTrue(Slot(w.copy(sun=null)).lightSections().isEmpty())
    }

    @Test fun modelSummaryIgnoresOrderingAndWeights() {
        val source=ThermalSource(mapOf(ForecastModel.MET to .4,ForecastModel.ICON to .6),
            mapOf(ForecastModel.ICON to .75,ForecastModel.MET to .25))
        assertEquals("2 модели",source.models.sourceTitle())
        assertEquals("75%",source.percent(ForecastModel.ICON,true))
        assertEquals("Нет данных",ThermalSource(emptyMap()).models.sourceTitle())
    }

    @Test fun snowSumRequiresCompleteIntervalButMixedTypeUsesPeakHour() {
        val line=f.copy(hours=f.hours.map { it.copy(mm=1.0,snowfall=.4,liquid=.2) })
        val slot=line.timeline(true,Mode.MIX,3,3).first()
        assertTrue(slot.w.mixedWet)
        assertEquals(1.2,slot.w.snowfall!!,.001)
        assertEquals("1,2 см",Units().reading(Metric.SNOWFALL,slot))
        assertNull(f.timeline(true,Mode.MIX,3,3).first().w.snowfall)
    }

    @Test fun corridorRequiresTwoSamplesForEachExtremum() {
        val slots=f.timeline(false,Mode.SINGLE,1,5)
        val warm=f.copy(hours=f.hours.map { it.copy(temp=it.temp?.plus(4)) })
        val partial=warm.copy(hours=warm.hours.filter { it.time.hour in 6..17 })
        val band=slots.corridor(listOf(f,partial),f.now,Units())
        assertEquals(4,band.first().main!!.run { high-low })
        assertNull(band.first().night)
        assertTrue(slots.corridor(listOf(f),f.now,Units()).all { it.main==null })
    }

    @Test fun revisionsCompareOnlyDistinctIssuesForSameTarget() {
        val t=f.now.time.toEpochSecond()
        fun point(target:Long,issue:Long,v:Double)=Point("GFS",target,issued=issue,temp=v)
        val history=listOf(point(t,t-3,2.0),point(t,t-1,-3.0),point(t,t+1,70.0),
            point(t+3600,t,20.0),point(t+3600,t,10.0)).revisionRanges()
        assertEquals(mapOf(t to 5.0),history)
        val s=Slot(f.now).withVariation(history)
        assertEquals(9,Units(fahrenheit=true).lines(Metric.CHANGE,s).first)
    }

    @Test fun sourcesTrackWeightedCurrentAndFallback() {
        val base=ForecastModel.GFS
        val advice=Advice(base,40,0.0,false,mapOf(base to .6,ForecastModel.ICON to .4))
        val result=PersonalResult(f,mapOf(Field.TEMP to advice),emptyMap(),true,setOf(f.now.time.toEpochSecond()))
        assertEquals("60%",Slot(f.now).thermalSource(base,result).percent(base))
        assertEquals(ForecastModel.AUTO.label,Slot(f.now.copy()).thermalSource(base,result).models.sourceTitle())
    }

    @Test fun newLayersAreOptInAndRoundTrip() {
        val old=Features.decode("ZERO|TEMP,WIND|||")
        assertEquals(setOf(Feature.ZERO),old.enabled)
        val config=old.copy(enabled=setOf(Feature.BAND,Feature.MAE,Feature.THERMAL),
            tabs=listOf(Metric.TEMP,Metric.CHANCE,Metric.LIGHT,Metric.CHANGE),stacked=listOf(Metric.LIGHT))
        assertEquals(config,Features.decode(config.encode()))
    }
}
