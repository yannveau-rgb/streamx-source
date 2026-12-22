package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TonightIntroTest {
    private fun p(t: String, h: Int, m: Int, dur: Int) = ((h * 60 + m) * 60_000L).let { EpgProg(t, "", it, it + dur * 60_000L, "") }

    private val plain = { h: Int, m: Int -> (h * 60 + m) * 60_000L }

    @Test fun resteJusteAuxChangementsDHeure() {
        val old = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Paris"))
        try {
            for ((y, mo, d) in listOf(Triple(2026, 11, 22), Triple(2027, 2, 28), Triple(2026, 9, 25))) {
                val day = java.util.Calendar.getInstance().apply { clear(); set(y, mo, d, 0, 0) }.timeInMillis
                val film = clockTime(day, 21, 10)
                val jt = clockTime(day, 20, 0)
                val l = listOf(EpgProg("JT", "", jt, jt + 45 * 60_000L, ""), EpgProg("Film", "", film, film + 60 * 60_000L, ""), EpgProg("Suite", "", film + 60 * 60_000L, film + 120 * 60_000L, ""))
                assertEquals("Film", eveningPick(l, day)?.title)
            }
        } finally {
            java.util.TimeZone.setDefault(old)
        }
    }

    @Test fun choisitLaPremierePartieDeSoiree() {
        val tf1 = listOf(p("Journal", 20, 0, 45), p("Météo", 20, 50, 10), p("Le film", 21, 10, 120), p("Suite", 23, 10, 60))
        assertEquals("Le film", eveningPick(tf1, 0, plain)?.title)
        val long = listOf(p("Grand soir", 20, 0, 150))
        assertEquals("Grand soir", eveningPick(long, 0, plain)?.title)
        assertNull(eveningPick(listOf(p("Matin", 8, 0, 60)), 0, plain))
    }

    @Test fun neChercheUneImageQueSiLeGuideEstClair() {
        assertEquals(Kind.SERIES to "NCIS", eveningArtTitle("NCIS S20 E03", ""))
        assertEquals(Kind.SERIES to "Astrid et Raphaëlle", eveningArtTitle("Astrid et Raphaëlle (Saison 5)", ""))
        assertEquals(Kind.VOD to "Le Dîner de cons (1998)", eveningArtTitle("Le Dîner de cons", "Comédie de Francis Veber, 1998. Avec…"))
        assertNull(eveningArtTitle("Koh-Lanta", "Jeu d'aventure"))
        assertNull(eveningArtTitle("Cash investigation", "Magazine de 2024"))
    }

    @Test fun placeLEpisodeSuivantAuGenerique() {
        assertEquals(3_250_000L, nextEpisodeFrom(3_400_000, 3_250_000))
        assertEquals(3_360_000L, nextEpisodeFrom(3_400_000, null))
        assertEquals(3_360_000L, nextEpisodeFrom(3_400_000, 1_000_000))
        assertEquals(3_360_000L, nextEpisodeFrom(3_400_000, 3_500_000))
    }

    @Test fun proposeLeSautPendantLIntro() {
        val s = Segments(5_006L..106_014L, 0L..4_000L, null)
        assertEquals(106_014L, s.at(6_000)?.last)
        assertNull(s.at(104_000))
        assertNull(s.at(200_000))
    }
}
