package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryMaskTest {
    private val acc = Account(server = "http://old.com:80", user = "bob", pass = "p@ss w", name = "bob")

    @Test fun maskCompteNul() {
        assertEquals("http://h/live/a/b/1.ts", maskUrl(null, "http://h/live/a/b/1.ts"))
    }
    @Test fun maskMasqueIdentifiants() {
        assertEquals("http://old.com:80/movie/{u}/{p}/9.mkv", maskUrl(acc, "http://old.com:80/movie/bob/p%40ss+w/9.mkv"))
    }
    @Test fun maskNeTouchePasLesAutres() {
        assertEquals("http://old.com/movie/alice/x/9.mkv", maskUrl(acc, "http://old.com/movie/alice/x/9.mkv"))
    }
    @Test fun unmaskReinjecteEtChangeOrigine() {
        val a = acc.copy(server = "http://new.com:81")
        assertEquals("http://new.com:81/movie/bob/p%40ss+w/9.mkv", unmaskUrl(a, "http://old.com:80/movie/{u}/{p}/9.mkv"))
    }
    @Test fun maskPuisUnmaskAller_retour() {
        val url = "http://old.com:80/series/bob/p%40ss+w/5.mp4"
        assertEquals(url, unmaskUrl(acc, maskUrl(acc, url)))
    }
}
