package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMatchTest {
    private fun q(s: String) = SearchQuery(normalize(s))

    @Test fun accepteLesFautesCourantes() {
        for ((typed, title) in listOf(
            "yelowjackets" to "Yellowjackets", "riverdal" to "Riverdale", "breking bad" to "Breaking Bad",
            "gladiatuer" to "FR - Gladiateur (2000)", "avangers" to "Avengers : Endgame (2019)", "opennheimer" to "Oppenheimer"
        )) assertTrue(typed, q(typed).typos(title) in 0..2)
    }

    @Test fun refuseLesTitresSansRapport() {
        for ((typed, title) in listOf("dune" to "Dude", "dexter" to "Baxter", "riverdale" to "Riverside", "ncis" to "Nuit", "breking bad" to "Breaking Dawn"))
            assertEquals(typed, -1, q(typed).typos(title))
    }

    @Test fun ignoreOrdreEtTirets() {
        assertTrue(q("spiderman").matchesWords("Spider-Man : Homecoming"))
        assertTrue(q("spider man").matchesWords("Spiderman 2"))
        assertTrue(q("potter harry").matchesWords("Harry Potter à l'école des sorciers"))
        assertFalse(q("harry styles").matchesWords("Harry Potter"))
        assertFalse(q("the ring").matchesWords("The Gathering"))
        assertFalse(q("l'amant").matchesWords("Final amante"))
        assertFalse(q("").matchesWords("Harry Potter"))
    }

    @Test fun lettresInverseesEtMotEnCours() {
        assertEquals(1, typoDistance("teh", "the", 1))
        assertEquals(1, typoDistance("yelow", "yellowjackets", 1, prefix = true))
        assertEquals(-1, typoDistance("abc", "xyz", 1))
    }

    @Test fun reconnaitLesGenres() {
        assertEquals(27, searchGenreOf("films d'horreur")?.movie)
        assertEquals(35, searchGenreOf("Comédies")?.movie)
        assertEquals(878, searchGenreOf("science-fiction")?.movie)
        assertEquals(10402, searchGenreOf("comédie musicale")?.movie)
        assertEquals(27, searchGenreOf("horrur")?.movie)
        assertNull(searchGenreOf("avenger"))
        assertNull(searchGenreOf("films"))
        assertNull(searchGenreOf("Action Point"))
    }
}
