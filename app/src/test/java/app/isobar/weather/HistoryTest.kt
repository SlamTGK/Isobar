package app.isobar.weather

import java.io.*
import java.time.*
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class HistoryTest {
    private val now=epoch()-60
    private val city="53.2,63.6"
    private val station=Point("@UAUU",now,temp=-8.0,km=4.8,instantRain=3,instantLevel=1,
        stationName="Kostanay Arpt",mm=0.0,rain=0,fullHour=true)
    private val history=listOf(city,station.id,"$now","0","$now",station.encode())

    @Test fun interpolateTemperatureOnly() {
        val t=LocalDate.of(2026,12,30).atStartOfDay(ZoneOffset.UTC)
        val a=Weather(t,-10.0,null,3,4.0,null,80,2.0,80,90,null)
        val f=Forecast(a.copy(time=t.plusMinutes(45)),listOf(a,a.copy(time=t.plusHours(1),temp=-6.0)))
        val result=f.atCurrent(t.plusMinutes(30))!!
        assertEquals(-8.0,result.temp!!,0.0)
        assertNull(result.speed)
        assertNull(result.mm)
        assertSame(f.now,f.atCurrent(f.now.time))
        assertNull(f.atCurrent(t.minusMinutes(30)))
        assertNull(f.copy(hours=listOf(a)).atCurrent(t.plusMinutes(30)))
    }

    @Test fun metarEventsAreExplicit() {
        assertEquals(3 to 1,currentPrecip("-SHSN",""))
        assertEquals(2 to 3,currentPrecip("+TSRA",""))
        assertEquals(4 to 2,currentPrecip("RASN",""))
        assertEquals(5 to 1,currentPrecip("-FZRA",""))
        assertNull(currentPrecip("VCSH","TEMPO CAVOK").first)
        assertNull(currentPrecip("","9999 OVC020").first)
        assertEquals(0,currentPrecip("","UAUU CAVOK NOSIG").first)
    }

    @Test fun currentSnowDoesNotReplaceHourlyMeasurement() {
        val p=Point.decode(station.id,now,0,now,station.encode())
        assertEquals(station,p)
        assertEquals(3,Facts(listOf(p),Field.TYPE,now,true).at(now,now)?.rain)
        assertEquals(0,p.rain)
        assertNull(Facts(listOf(p.copy(instantRain=null)),Field.RAIN,now,true).at(now,now))
        assertTrue(p.siteName().contains("Костанай"))
    }

    @Test fun jointModeKeepsReferencesSeparate() {
        val id=activeSource(listOf(station),"+",now)
        assertEquals("+@UAUU",id)
        assertEquals("@UAUU",id.reference(Field.TEMP))
        assertEquals("@UAUU",id.reference(Field.WIND))
        assertEquals("#",id.reference(Field.RAIN))
        assertEquals("#",id.reference(Field.SKY))
        assertNull(activeSource(listOf(station),"+",now+10801))
    }

    private fun archive(count:Int=2):ByteArray {
        val bytes=ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeUTF("Isobar history 1")
            out.writeByte(0)
            history.forEach(out::writeUTF)
            out.writeByte(1)
            val values=strategies.joinToString("|") { EstimateValue(-8.0).encode() }
            listOf(city,"+@UAUU","GFS","24","$now","${now-86400}","1","3",values,"тест").forEach(out::writeUTF)
            out.writeByte(255)
            out.writeInt(count)
        }
        return bytes.toByteArray()
    }
    @Test fun portableHistoryIncludesBothTables() {
        val result=mutableListOf<List<String>>()
        readHistory(archive().inputStream()) { _,r -> result.add(r) }
        assertEquals(history,result.first())
        assertEquals("тест",result.last().last())
    }
    @Test fun rejectIncompleteOrInvalidBackup() {
        val b=archive()
        for(input in listOf(b.copyOf(b.size-6),archive(1),byteArrayOf(0))) {
            assertTrue(runCatching { readHistory(input.inputStream()) { _,_ -> } }.isFailure)
        }
        assertTrue(runCatching { validateHistoryRow(0,history.dropLast(1)+"bad",now) }.isFailure)
    }
}
