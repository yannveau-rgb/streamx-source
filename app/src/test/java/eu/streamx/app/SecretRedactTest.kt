package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SecretRedactTest {
    @Test fun requete() {
        assertEquals("http://h/get.php?username=***&password=***&type=m3u",
            Redact.text("http://h/get.php?username=bob&password=s3cret&type=m3u"))
        assertEquals("PASSWORD=*** x", Redact.text("PASSWORD=abc x"))
    }
    @Test fun chemins() {
        assertEquals("http://h:80/live/***/***/123.ts", Redact.text("http://h:80/live/bob/s3cret/123.ts"))
        assertEquals("http://h/movie/***/***/9.mkv", Redact.text("http://h/movie/bob/pw/9.mkv"))
        assertEquals("http://h/series/***/***/9.mkv", Redact.text("http://h/series/bob/pw/9.mkv"))
    }
    @Test fun secretsExplicites() {
        assertEquals("erreur *** sur ***", Redact.text("erreur abcdef sur host", listOf("abcdef", "host")))
        // les secrets de moins de 3 caractères sont ignorés
        assertEquals("ab ab", Redact.text("ab ab", listOf("ab")))
    }
    @Test fun texteNeutreInchange() {
        val t = "Lecture impossible : timeout http://h/player_api.php?action=get_vod"
        assertEquals(t, Redact.text(t))
        assertFalse(Redact.text("username=bob").contains("bob"))
    }
}
