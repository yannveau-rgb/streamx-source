package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadOwnerTest {
    private fun item(owner: String) =
        DownloadItem(key = "vod:1", kind = "vod", id = "1", title = "t", remoteUrl = "", fileName = "f", state = "queued", owner = owner)

    @Test fun seulLAbonnementDOrigineReprendLeTelechargement() {
        assertTrue(item("a").belongsTo("a"))
        assertFalse(item("a").belongsTo("b"))
        assertFalse(item("a").belongsTo(null))
    }

    @Test fun memeAbonnementApresReconnexionOuMiroir() {
        val a = Account(server = "http://un.example", user = "u1", pass = "p", ns = "x")
        assertEquals(downloadOwner(a), downloadOwner(a.copy(ns = "y")))
        assertEquals(downloadOwner(a), downloadOwner(a.copy(server = "http://deux.example", pass = "q")))
        assertNotEquals(downloadOwner(a), downloadOwner(a.copy(user = "u2")))
    }

    @Test fun ancienTelechargementSansOrigineRepris() {
        assertTrue(item("").belongsTo("a"))
        assertFalse(item("").belongsTo(null))
    }
}
