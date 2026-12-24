package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MenusTest {
    private val day = 86_400_000L
    private fun w(at: Long) = Watch("k", "t", null, "u", 1, 2, at = at)

    @Test fun repriseSurTrenteJours() {
        val now = 1_000 * day
        assertTrue(History.isRecent(w(now - 29 * day), now))
        assertFalse(History.isRecent(w(now - 30 * day), now))
        assertFalse(History.isRecent(w(0), now))
    }

    @Test fun chainesClasseesParTempsSurTrenteJours() {
        var all = LiveStats.plus(emptyMap(), "vieille", 100, 9_000)
        all = LiveStats.plus(all, "a", 125, 600)
        all = LiveStats.plus(all, "b", 126, 400)
        all = LiveStats.plus(all, "b", 127, 400)
        all = LiveStats.plus(all, "zappee", 127, 60)
        assertEquals(listOf("vieille", "b", "a"), LiveStats.rank(all, 127))
        assertEquals(listOf("b", "a"), LiveStats.rank(all, 131))
        assertFalse("vieille" in LiveStats.plus(all, "a", 131, 10))
    }

    @Test fun laChaineAjouteeEstToujoursGardee() {
        var all = emptyMap<String, Map<Long, Int>>()
        for (i in 0 until 90) all = LiveStats.plus(all, "c$i", 10, 200)
        all = LiveStats.plus(all, "nouvelle", 11, 200)
        assertEquals(80, all.size)
        assertTrue("nouvelle" in all)
    }

    @Test fun cleDeChaineSansIdentifiants() {
        assertEquals("1234", LiveStats.key("http://srv:80/live/user/pass/1234.m3u8"))
        assertEquals("1234", LiveStats.key("http://miroir/live/user/pass/1234.ts"))
        assertEquals("1234", LiveStats.key("1234"))
        val m3u = LiveStats.key("http://srv/x/user/pass/9")
        assertFalse("user" in m3u || "pass" in m3u)
        assertEquals(m3u, LiveStats.key("http://autre/x/user/pass/9"))
    }

    @Test fun numerosTntActuels() {
        fun z(t: String) = ZapItem(t, "u")
        assertEquals(4, LiveNumbers.of(z("France 4")))
        assertEquals(40, LiveNumbers.of(z("Canal+")))
        assertEquals(12, LiveNumbers.of(z("Gulli")))
        assertEquals(19, LiveNumbers.of(z("NOVO19")))
        assertEquals(0, LiveNumbers.of(z("C8")))
        val nums = FRENCH_CHANNEL_NUMBERS.map { it.first }
        assertEquals(nums.size, nums.toSet().size)
    }

    private fun e(id: Int, name: String, added: Long = 0, cat: String = "c") =
        Entry(Kind.VOD, "$id", name, cat, "i", null, added, 8f)

    @Test fun mieuxNotesRecentsSiAssez() {
        val old = (1..20).map { e(it, "Vieux $it (2012)") }
        val fresh = (21..32).map { e(it, "Neuf $it (2025)") }
        assertEquals(fresh, Catalog.preferFresh(old + fresh, year = 2026))
        assertEquals(old + fresh.take(3), Catalog.preferFresh(old + fresh.take(3), year = 2026))
    }

    @Test fun nouveautesSansDoublonNiVieuxAjout() {
        val now = 1_000L * 86_400
        val fresh = (1..9).map { e(it, "Titre $it", now - it * 86_400L) }
        val l = listOf(e(50, "Masqué", now, "x"), fresh[0], fresh[0].copy(id = "99")) + fresh.drop(1) + e(60, "Ancien", now - 90 * 86_400L)
        assertEquals(fresh, Catalog.pickNewest(l, setOf("x"), 30, now))
        assertEquals(3, Catalog.pickNewest(fresh.take(2) + e(60, "Ancien", 0), emptySet(), 30, now).size)
    }

    @Test fun ancienHistoriqueDateUneSeuleFois() {
        val old = (1..10).map { w(0).copy(key = "k$it") }
        assertEquals(listOf("k1", "k2", "k3", "k4"), History.dateUndated(old, 50).filter { it.at > 0 }.map { it.key })
        val dated = listOf(w(9)) + old
        assertEquals(dated, History.dateUndated(dated, 50))
    }

    @Test fun transfertGardeLaDerniereLecture() {
        val here = listOf(w(80).copy(key = "a", pos = 8), w(20).copy(key = "b"))
        val there = listOf(w(50).copy(key = "a", pos = 5), w(40).copy(key = "c"))
        val m = History.merge(there, here)
        assertEquals(listOf("a", "c", "b"), m.map { it.key })
        assertEquals(8L, m[0].pos)
    }

    @Test fun mieuxNotesMalgreDesCategoriesMasquees() {
        Catalog.switchTo("menus")
        val fresh = (1..40).map { e(it, "Neuf $it (${java.time.Year.now().value})", cat = "masque") }
        val old = (41..60).map { e(it, "Vieux $it (${java.time.Year.now().value - 8})") }
        Catalog.publish("menus", Kind.VOD, fresh + old)
        assertEquals(20, Catalog.topRated(Kind.VOD, setOf("masque"), 30).size)
        assertTrue(Catalog.topRated(Kind.VOD, emptySet(), 30).all { it.cat == "masque" })
    }

    @Test fun plusRegardeesSansDeuxFoisLeMemeFlux() {
        Catalog.switchTo("menus2")
        fun live(id: String, n: String, cat: String = "c") = Entry(Kind.LIVE, id, n, cat, null, null, 0, 0f)
        Catalog.publish("menus2", Kind.LIVE, listOf(live("1", "LCP / France 4"), live("2", "LCP"), live("3", "TMC"), live("4", "Masquée", "x")))
        val x = live("1", "LCP / France 4").toItem()
        val data = LiveComputedData(featuredFrench = listOf(
            FeaturedFrenchChannel(4, "France 4", x), FeaturedFrenchChannel(8, "LCP", x.copy(alts = listOf("2")))
        ))
        val l = LiveCatalogCache.mostWatched(listOf("1", "2", "3", "4", "disparue"), 1, data, setOf("x"))
        assertEquals(listOf("1", "3"), l.map { it.item.id })
    }
}
