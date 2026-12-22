package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class EpgShiftTest {
    private fun at(h: Int, m: Int, day: Int = 22) = Calendar.getInstance(TimeZone.getTimeZone("Europe/Paris")).apply { clear(); set(2026, 11, day, h, m) }.timeInMillis

    @Test fun trouveUneHeureDeTrop() =
        assertEquals(3600_000L, detectEpgShift(listOf("JT 20h" to at(21, 0), "Journal 08h00" to at(9, 0), "Journal 13h00" to at(13, 58), "Télématin" to at(9, 17))))

    @Test fun neChangeRienQuandToutEstJuste() =
        assertEquals(0L, detectEpgShift(listOf("Journal 20h00" to at(19, 58), "Le 20h" to at(20, 0, 23), "Le JT de 13h" to at(13, 0))))

    @Test fun ditQuIlNeSaitPas() {
        assertNull(detectEpgShift(listOf("JT 20h" to at(21, 0))))
        assertNull(detectEpgShift(listOf("Koh-Lanta" to at(21, 10), "24h chrono" to at(22, 0))))
        assertNull(detectEpgShift(listOf("JT 20h" to at(21, 0), "Journal 13h" to at(13, 0))))
    }
}
