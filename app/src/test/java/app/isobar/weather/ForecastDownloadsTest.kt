package app.isobar.weather

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ForecastDownloadsTest {
    private val city=City("A",1.0,2.0)
    private val model=ForecastModel.GFS
    private val calls=AtomicInteger()
    private val forecast=demo()

    private fun source(load:()->String)=object:WeatherSource {
        override fun fetch(city:City,model:ForecastModel):String {
            calls.incrementAndGet()
            return load()
        }
        override fun decode(raw:String)=forecast
        override fun search(query:String)=emptyList<City>()
    }

    @Test fun concurrentRequestsShareWorkEvenIfOneScreenCloses()=runBlocking {
        val gate=CountDownLatch(1)
        val downloads=ForecastDownloads(this,source {
            check(gate.await(5,TimeUnit.SECONDS))
            "weather"
        })
        fun request(place:City=city,mode:ForecastModel=model)=async(start=CoroutineStart.UNDISPATCHED) {
            downloads.get(place,mode)
        }
        val overlay=request()
        val chart=request(city.copy(name="Same coordinates"))
        val comparison=request()
        val otherCity=request(city.copy(lon=3.0))
        val otherModel=request(mode=ForecastModel.ICON)
        overlay.cancel()
        gate.countDown()
        assertSame(chart.await(),comparison.await())
        assertNotSame(chart.await(),otherCity.await())
        assertNotSame(chart.await(),otherModel.await())
        assertEquals(3,calls.get())
        assertNotSame(chart.await(),downloads.get(city,model))
        assertEquals(4,calls.get())
    }

    @Test fun failedDownloadDoesNotBlockRetry()=runBlocking {
        supervisorScope {
            val downloads=ForecastDownloads(this,source {
                if(calls.get()==1) throw IOException()
                "retry"
            })
            assertTrue(runCatching { downloads.get(city,model) }.exceptionOrNull() is IOException)
            assertEquals("retry",downloads.get(city,model).raw)
            assertEquals(2,calls.get())
        }
    }
}
