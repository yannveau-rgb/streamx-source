package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Ignore
import org.junit.Test

class ServerNetTest {
    @Test fun extractOriginBasique() {
        assertEquals("http://exemple.com:8080", extractOrigin("http://Exemple.com:8080/get.php?username=a&password=b"))
        assertEquals("https://exemple.com", extractOrigin("https://exemple.com/path"))
    }
    @Test fun extractOriginSansSchemaEtPrefixeM3u() {
        assertEquals("http://exemple.com:80", extractOrigin("exemple.com:80"))
        assertEquals("http://exemple.com", extractOrigin("m3u://exemple.com/x.m3u"))
        assertEquals("http://exemple.com", extractOrigin("  exemple.com,  "))
    }
    @Test fun extractOriginInvalide() {
        assertNull(extractOrigin(""))
        assertNull(extractOrigin("   "))
    }
    // BUG (ServerNet.kt:128-130) : « ftp://exemple.com » n'est pas refusé, il devient « http://ftp:... » car le schéma n'est pas http(s) et on préfixe http://.
    @Test fun extractOriginSchemaFtp() { assertNull(extractOrigin("ftp://exemple.com")) }
    @Test fun extractServerOriginsUniquesEtOrdonnees() {
        val txt = "Serveur 1: http://a.com:80/x\nServeur 2 : https://b.org\nRepete: http://a.com:80/y"
        assertEquals(listOf("http://a.com:80", "https://b.org"), extractServerOrigins(txt))
    }
    @Test fun extractServerOriginsHotesNus() {
        assertEquals(listOf("http://a.com:8080", "http://b.org"), extractServerOrigins("a.com:8080\nb.org"))
        assertEquals(emptyList<String>(), extractServerOrigins("rien d'utile ici"))
    }
    @Test fun originDisplayCourt() {
        assertEquals("exemple.com:8080", originDisplay("http://exemple.com:8080"))
        assertEquals("exemple.com", originDisplay("https://exemple.com/path"))
    }
    @Test fun replaceOriginConserveCheminEtParametres() {
        assertEquals("http://new.com:81/live/u/p/1.ts?x=1",
            replaceOrigin("http://old.com:80/live/u/p/1.ts?x=1", "http://new.com:81"))
    }
    @Test fun replaceOriginM3uPrefixe() {
        assertEquals("m3u://https://new.com/a.m3u", replaceOrigin("m3u://http://old.com/a.m3u", "https://new.com"))
    }
    @Test fun replaceOriginNouvelleOrigineInvalideOuUrlSansOrigine() {
        assertEquals("http://old.com/a", replaceOrigin("http://old.com/a", ""))
        assertEquals("pas une url", replaceOrigin("pas une url", "http://new.com"))
    }

    @Test fun deadImageHostSansProvider() {
        assertEquals("http://images.example/a.jpg", DeadImageHost.rewrite("http://images.example/a.jpg", null))
    }
    @Test fun deadImageHostHoteNormalInchange() {
        assertEquals("http://cdn.autre.com/a.jpg", DeadImageHost.rewrite("http://cdn.autre.com/a.jpg", "http://prov.com:80"))
    }
    @Test fun deadImageHostReecritSiEmpreinteConfiguree() {
        val url = "http://images.example:8080/img/a.jpg"
        val d = java.security.MessageDigest.getInstance("SHA-256").digest("streamx-deadhost-v1|images.example".toByteArray(Charsets.UTF_8))
        val sha = d.joinToString("") { "%02x".format(it) }
        assertEquals("http://prov.com:80/img/a.jpg", DeadImageHost.rewrite(url, "http://prov.com:80/", sha))
        assertEquals(url, DeadImageHost.rewrite(url, "http://prov.com:80/", "autre"))
    }
}
