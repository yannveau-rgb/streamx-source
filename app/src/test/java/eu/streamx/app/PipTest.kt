package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PipTest {
    @Test fun formatToujoursAccepteParAndroid() {
        assertEquals(16 to 9, pipRatio(0, 0))
        assertEquals(1920 to 1080, pipRatio(1920, 1080))
        for ((w, h) in listOf(1920 to 800, 3840 to 1080, 1080 to 1920, 200 to 1920)) {
            val (a, b) = pipRatio(w, h)
            assertTrue("$w x $h", a.toDouble() / b in 0.4185..2.39)
        }
    }
}
