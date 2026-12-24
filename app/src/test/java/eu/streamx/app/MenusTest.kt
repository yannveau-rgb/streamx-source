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

    @Test fun uneChaineVoisineNEstPasUneVersion() {
        for (n in listOf("BFM 2", "FR: BFM2 HD", "BFM TV 2 FHD", "BFM Business", "W9 Hits", "MTV Hits", "Gulli Max")) assertEquals(n, null, frenchChannelOf(n))
        val same = mapOf(
            "BFM TV" to listOf("|FR| BFM TV FHD HEVC", "FR: BFM HD", "BFM TV HD 2"),
            "TF1" to listOf("TF1 BACKUP 1", "TF1 BACKUP 2", "TF1 FHD 2", "TF1 HD (2)", "TF1 TNT", "TF1 50 FPS", "TF1 4K", "TF1 3840P"),
            "LCP" to listOf("LCP PUBLIC SENAT", "LCP/PS", "LCP Assemblée Nationale"),
            "Canal+" to listOf("FR:CANAL+ FHD", "CANAL PLUS HD"),
            "L'Équipe" to listOf("L'Equipe 21 HD", "L’ÉQUIPE HD", "LA CHAINE L'EQUIPE"),
            "RMC Découverte" to listOf("RMC DECOUVERTE 24"), "CStar" to listOf("CSTAR (D17)"), "T18" to listOf("T18 (EX C8)"),
            "France 2" to listOf("FRANCE 2 4K"), "beIN Sports 1" to listOf("FR:beINSport1.HD"), "TF1 Séries Films" to listOf("TF1 Séries Films HD", "TF1 SERIES-FILMS")
        )
        for ((ch, names) in same) for (n in names) assertEquals(n, ch, frenchChannelOf(n))
    }

    @Test fun lesNomsExactsPassentAvantLesVoisins() {
        fun check(ch: String, good: List<String>, bad: List<String>) = assertEquals(ch, good, versionsOf(ch, bad + good))
        check("Canal+", listOf("CANAL+ HD", "CANAL PLUS FHD"), listOf("CANAL+ POP FHD", "CANAL+ ACTION", "CANAL+ TOP 14", "CANAL+ F1", "CANAL+ 360", "CANAL+ AFRIQUE", "CANAL+ 10"))
        check("BFM TV", listOf("FR: BFM TV HD"), listOf("BFM LOCALES FHD", "BFM IMMO", "BFM 24", "BFM 1", "BFM 2"))
        check("TMC", listOf("TMC SD"), listOf("TMC +1 FHD"))
        check("Arte", listOf("ARTE HD", "ARTE FRANCAIS"), listOf("ARTE CONCERT"))
        check("TF1", listOf("TF1 FHD", "TF1 BACKUP 1", "TF1 1080P 2", "TF1 720P 3", "TF1 (2)", "TF1 [BACKUP] 2", "TF1 HD 2", "TF1 TNT", "TF1 50 FPS"), listOf("TF1 EVENT"))
        check("LCP", listOf("LCP PUBLIC SENAT", "LCP/PS", "LCP HD"), emptyList())
        check("L'Équipe", listOf("L’ÉQUIPE HD", "LA CHAINE L'EQUIPE", "L'Equipe 21"), emptyList())
        check("RMC Découverte", listOf("RMC DECOUVERTE 24", "RMC DECOUVERTE HD"), emptyList())
        check("T18", listOf("T18 (EX C8)", "T18 FHD"), emptyList())
        // Rien d'exact : mieux vaut une version approchante que pas de chaîne.
        check("Gulli", listOf("GULLI PRIME"), emptyList())
    }

    @Test fun unFluxSignaleDisparaitPuisRevient() {
        fun e(id: String, n: String) = Entry(Kind.LIVE, id, n, "c", null, null, 0L, 0f)
        val l = listOf(e("1", "FR: MTV HITS FHD"), e("2", "FR: MTV HITS HD"))
        try {
            assertEquals(l, WrongStreams.filter("a", l))
            WrongStreams.set(setOf(WrongStreams.mark("a", "1", "FR: MTV HITS FHD")))
            assertEquals(listOf("2"), groupLiveQualities(WrongStreams.filter("a", l).map { it.toItem() }).map { it.id })
            assertEquals("autre abonnement", 2, WrongStreams.filter("b", l).size)
            assertEquals("serveur miroir", WrongStreams.mark("http://a|u", "1", "x"), WrongStreams.mark("http://b|u", "1", "x"))
            assertEquals("flux renommé", 1, WrongStreams.filter("a", listOf(e("1", "FR: BFM 2 FHD"))).size)
        } finally { WrongStreams.set(emptySet()) }
    }

    @Test fun leGuideDUneBoucleDeSeriesEstReconnu() {
        assertTrue(isSeriesLoopGuide(listOf("Amandaland 01x03 - New Job", "La Vie de famille | HEVC 05x24 - Docteur Urkel et Mister Stefan")))
        for (t in listOf(emptyList(), listOf("NCIS", "Tout le monde veut prendre sa place"), listOf("100% Frontières"), listOf("Rugby 7x7 1920x1080", "Match"), listOf("Ski de fond : relais 4x10 km")))
            assertTrue(t.toString(), !isSeriesLoopGuide(t))
    }

    @Test fun uneVraieChaineDeSeriesGardeSonGuide() {
        val g = listOf("Amandaland 01x03 - New Job", "La Vie de famille | HEVC 05x24 - Docteur Urkel")
        for (n in listOf("FR: AMANDALAND", "24/7 COMEDIES", "FR| La vie de famille 24H", "SERIES NON-STOP")) assertTrue(n, isSeriesLoopChannel(n, g))
        for (n in listOf("FR: INFOSPORT+ FHD", "FR: EQUIDIA LIVE", "FR: TOONAMI", "FR: ADN HD", "FRANCE 24 FHD")) assertTrue(n, !isSeriesLoopChannel(n, g))
    }
}
