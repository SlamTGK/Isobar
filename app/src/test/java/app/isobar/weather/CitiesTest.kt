package app.isobar.weather

import org.junit.Assert.*
import org.junit.Test

class CitiesTest {
    @Test fun forecastKeysSeparateCitiesAndModels() {
        val keys=ForecastModel.entries.flatMap { listOf(it.suffix(a),it.suffix(b)) }
        assertEquals(2*ForecastModel.entries.size,keys.distinct().size)
        assertEquals(":${a.key}",ForecastModel.AUTO.suffix(a))
    }
    @Test fun nearbyFallbackDoesNotGuessDistantCities() {
        assertEquals(b,nearbyCity(listOf(a,b),1.02,3.02))
        assertNull(nearbyCity(listOf(a,b),15.0,22.0))
        assertNull(nearbyCity(emptyList(),1.0,3.0))
    }
    @Test fun positionAgeUsesElapsedTime() {
        assertEquals(8,locationAgeMinutes(510_000_000_000L,30_000_000_000L))
        assertEquals(60,locationAgeMinutes(3_600_000_000_000L,0))
    }
    private val a = City("A",1.0,2.0)
    private val b = City("B",1.0,3.0)
    private val c = City("C",1.0,4.0)

    @Test fun sameCoordinatesIdentifyFavorite() {
        val list = listOf(a,b).toggled(a.copy(name="Alias", region="Other"))
        assertEquals(listOf(b),list)
        assertEquals(listOf(b,a),list.toggled(a))
    }

    @Test fun swipeWrapsBothWays() {
        val list = listOf(a,b,c)
        assertEquals(b,list.neighbor(a,true))
        assertEquals(c,list.neighbor(a,false))
        assertEquals(a,list.neighbor(c,true))
        assertEquals(a,list.neighbor(b,false))
    }

    @Test fun swipeFromNonFavoriteAndEmptyList() {
        assertNull(emptyList<City>().neighbor(a,true))
        assertNull(listOf(a).neighbor(a,false))
        assertEquals(a,listOf(a,b).neighbor(c,true))
        assertEquals(b,listOf(a,b).neighbor(c,false))
    }
}
