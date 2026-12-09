package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

class QrLoginTest {
    private fun local(o: String) = assertTrue(o, isLocalOrigin(o))
    private fun remote(o: String) = assertFalse(o, isLocalOrigin(o))

    @Test fun ipv4Privees() {
        local("http://10.0.0.1:8080"); local("http://192.168.1.20"); local("http://172.16.0.1"); local("http://172.31.255.254")
        local("http://127.0.0.1:9000"); local("http://169.254.10.10"); local("http://0.0.0.0")
    }
    @Test fun localhostEtIpv6() {
        local("http://localhost:8080"); local("http://tv.localhost"); local("http://box.local")
        local("http://[::1]:8080"); local("http://[fc00::1]"); local("http://[fd12:3456::1]/x"); local("http://[fe80::1]")
    }
    @Test fun fauxPositifs() {
        remote("http://10.example.com"); remote("http://172.32.0.1"); remote("http://172.15.0.1")
        remote("http://192.169.1.1"); remote("http://8.8.8.8"); remote("https://exemple.com:8080")
        remote("http://[2001:db8::1]"); remote("http://256.1.1.1")
    }

    @Test fun pasteVideEtSansRien() {
        assertNull(parseQrPaste("   "))
        assertNull(parseQrPaste("du texte sans rien d'exploitable"))
    }
    @Test fun pasteChampsEtiquetes() {
        val p = parseQrPaste("Serveur : http://exemple.com:8080\nIdentifiant : bob\nMot de passe : s3cret") as QrPayload.Xtream
        assertEquals("http://exemple.com:8080", p.server)
        assertEquals("bob", p.user)
        assertEquals("s3cret", p.pass)
        assertTrue(p.mirrors.isEmpty())
    }
    // BUG (QrLogin.kt:90) : l'étiquette « Utilisateur » n'est pas reconnue (ni « user » ni « identifiant » ni « login » ni « compte » ni « pseudo ») ;
    // le collage retombe sur M3u au lieu de Xtream. Sortie attendue : Xtream(user = "bob").
    @Test fun pasteEtiquetteUtilisateur() {
        val p = parseQrPaste("Serveur : http://exemple.com:8080\nUtilisateur : bob\nMot de passe : s3cret") as QrPayload.Xtream
        assertEquals("bob", p.user)
    }
    @Test fun pasteChampsAvecMiroirs() {
        val raw = "URL: http://a.com:80\nUsername: bob\nPassword: \"pw\"\nMiroir 1: http://b.com:81\nMiroir 2: https://c.org"
        val p = parseQrPaste(raw) as QrPayload.Xtream
        assertEquals("pw", p.pass)
        assertEquals("http://a.com:80", p.server)
        assertEquals(listOf("http://b.com:81", "https://c.org"), p.mirrors)
    }
    @Test fun pasteM3uSimple() {
        val p = parseQrPaste("http://exemple.com/list.m3u") as QrPayload.M3u
        assertEquals("http://exemple.com/list.m3u", p.url)
    }
}
