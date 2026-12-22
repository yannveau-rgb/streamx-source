package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbArtTest {
    private fun c(id: Int, t: String, y: Int?, votes: Int = 100, o: String = t) = ArtCandidate(id, t, o, y, votes)

    @Test fun nettoieLeTitre() {
        assertEquals("Verity", artQuery("TOP - Verity (2026)"))
        assertEquals("Dune", artQuery("FR - Dune 4K VOSTFR (2021)"))
        assertEquals("Dexter: Resurrection", artQuery("Dexter: Resurrection"))
    }

    @Test fun ignoreAccentsEtPonctuation() {
        assertEquals(7, pickArt("L'institut", null, listOf(c(7, "L’Institut", 2025)))?.id)
        assertEquals(1, pickArt("Spider-Man : Brand New Day", 2026, listOf(c(1, "Spider-Man: Brand New Day", 2026)))?.id)
    }

    @Test fun refuseUnTitreVoisin() {
        assertNull(pickArt("Dune", 2021, listOf(c(1, "Dune : Deuxième partie", 2024))))
        assertNull(pickArt("Riverdale", null, listOf(c(1, "Riverdale High", 2017))))
    }

    @Test fun lAnneeDepartageLesHomonymes() {
        val l = listOf(c(1, "Dune", 1984), c(2, "Dune", 2021))
        assertEquals(2, pickArt("Dune", 2021, l)?.id)
        assertEquals(1, pickArt("Dune", 1985, l)?.id)
        assertNull(pickArt("Dune", 2000, l))
    }

    @Test fun homonymesSansAnnee() {
        assertNull(pickArt("The Office", null, listOf(c(1, "The Office", 2001, 900), c(2, "The Office", 2005, 4000))))
        assertEquals(2, pickArt("Riverdale", null, listOf(c(1, "Riverdale", 1997, 3), c(2, "Riverdale", 2017, 13000)))?.id)
    }

    @Test fun titreOriginalAccepte() = assertEquals(3, pickArt("Yellowjackets", null, listOf(c(3, "Autre", 2021, o = "Yellowjackets")))?.id)

    @Test fun titreSansLettreLatine() = assertNull(pickArt("!!!", null, listOf(c(1, "???", 2020))))

    @Test fun nomDEpisode() {
        assertEquals("Double jeu", episodeName("", "Double jeu"))
        assertEquals("Double jeu", episodeName("Épisode 3", "Double jeu"))
        assertEquals("La longue obscurité", episodeName("La longue obscurité", "The Long Bright Dark"))
        assertEquals("", episodeName("Episode 3", "Épisode 3"))
        assertEquals("", episodeName("", null))
    }

    @Test fun numerotationDecaleeEcartee() {
        val eps = (1..10).map { EpisodeArt(it, "T$it", "/s$it.jpg", "", 40) }
        assertEquals("T3", TmdbArt.matchEpisodes(listOf(1, 2, 3), eps)[3]?.name)
        assertTrue(TmdbArt.matchEpisodes((1..20).toList(), eps).isEmpty())
        assertTrue(TmdbArt.matchEpisodes(emptyList(), eps).isEmpty())
    }
}
