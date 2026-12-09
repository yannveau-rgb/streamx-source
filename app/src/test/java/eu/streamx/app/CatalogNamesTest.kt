package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogNamesTest {
    @Test fun cleanTitleAnneeEtPrefixe() {
        assertEquals("Verity", cleanTitle("TOP - Verity (2026)"))
        assertEquals("Avatar", cleanTitle("Avatar (2009)"))
        assertEquals("Film", cleanTitle("FR | Film (2019) (FR)"))
        assertEquals("Film", cleanTitle("  Film  "))
    }
    @Test fun cleanTitleNeVideJamais() {
        assertEquals("(2019)", cleanTitle("(2019)"))
        assertEquals("Blade Runner 2049", cleanTitle("Blade Runner 2049"))
    }
    @Test fun yearOfExtrait() {
        assertEquals("2019", yearOf("Film (2019)"))
        assertNull(yearOf("Film 2019"))
    }
    @Test fun normalizeAccentsEtCasse() {
        assertEquals("", normalize(""))
        assertEquals("ete", normalize("Été"))
        assertEquals("amelie poulain", normalize("Amélie Poulain"))
        assertEquals("hello", normalize("HeLLo"))
        assertEquals("hello", normalize("hello"))
    }
}
