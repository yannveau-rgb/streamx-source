package eu.streamx.app

import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import eu.streamx.app.LiveGuard.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveGuardTest {
    @Test fun unAccrocIsoleNeChangeRien() {
        val g = LiveGuard(3)
        assertEquals(Step.WAIT, g.onStall(0))
        assertEquals(Step.WAIT, g.onStall(310_000))
        assertEquals(Step.WAIT, g.onStall(620_000))
    }

    @Test fun troisAccrocsEnCinqMinutesChangentDeVersion() {
        val g = LiveGuard(2)
        assertEquals(4_000L, g.resumeBufferMs(0))
        g.onStall(0); g.onStall(30_000)
        assertEquals(6_000L, g.resumeBufferMs(30_000))
        assertEquals(Step.NEXT_VERSION, g.onStall(60_000))
        assertEquals(1, g.switchVersion(60_000))
        // La seconde accroche davantage : retour à la première, et on n'en bouge plus.
        g.rewound(30_000)
        g.onStall(70_000)
        assertEquals(Step.WAIT, g.onStall(80_000))
        assertEquals(Step.NEXT_VERSION, g.onStall(90_000))
        assertEquals(0, g.switchVersion(90_000))
        repeat(20) { assertTrue(g.onStall(100_000L + it * 20_000L) != Step.NEXT_VERSION) }
        // Une vraie coupure lève ce blocage.
        g.onFailure(600_000, serverDown = false)
        assertEquals(Step.NEXT_VERSION, g.onFailure(601_000, serverDown = false)); g.switchVersion(601_000); g.onPlaying()
        g.onStall(610_000); g.onStall(620_000)
        // La première vient d'être coupée : on attend cinq minutes avant d'y revenir.
        assertTrue(g.onStall(630_000) != Step.NEXT_VERSION)
        g.onStall(910_000)
        assertEquals(Step.NEXT_VERSION, listOf(920_000L, 930_000L).map { g.onStall(it) }.first { it == Step.NEXT_VERSION })
    }

    @Test fun unSeulReculMemeSiLesAccrocsContinuent() {
        val g = LiveGuard(1)
        val steps = (0..8).map { i -> g.onStall(i * 65_000L).also { if (it == Step.REWIND) g.rewound(i * 65_000L) } }
        assertEquals(Step.REWIND, steps[1])
        assertEquals(1, steps.count { it == Step.REWIND })
    }

    @Test fun peuDeChangementsSiToutAccroche() {
        for (versions in 2..6) for (gap in listOf(65_000L, 100_000L, 140_000L)) {
            val g = LiveGuard(versions)
            var changes = 0
            for (t in gap..3_600_000L step gap) {
                if (g.onStall(t) == Step.NEXT_VERSION) { g.switchVersion(t); g.onPlaying(); changes++ }
                if (t % (2 * gap) == 0L && g.onHole(t + 1) == Step.NEXT_VERSION) { g.switchVersion(t + 1); g.onPlaying(); changes++ }
            }
            assertTrue("$versions versions, $gap ms : $changes", changes <= 10)
        }
    }

    @Test fun laSeuleBonneVersionEstTrouvee() {
        for (good in 0..4) {
            val g = LiveGuard(5)
            var stalls = 0
            for (t in 20_000L..3_600_000L step 20_000L) if (g.current != good) {
                stalls++
                if (g.onStall(t) == Step.NEXT_VERSION) { g.switchVersion(t); g.onPlaying() }
            }
            assertEquals(good, g.current)
            assertTrue("bonne version $good : $stalls accrocs", stalls <= 12)
        }
    }

    @Test fun jamaisCoinceApresUneCoupure() {
        // Seule la troisième est bonne ; coupures à divers moments.
        for (versions in 3..7) for (cut in 60_000L..3_000_000L step 60_000L) {
            val g = LiveGuard(versions)
            for (t in 20_000L..10_800_000L step 20_000L) {
                if (t == cut || t == cut + 20_000L) { if (g.onFailure(t, serverDown = false) == Step.NEXT_VERSION) g.switchVersion(t); g.onPlaying(); if (t != cut) g.onStable() }
                else if (g.current != 2 && g.onStall(t) == Step.NEXT_VERSION) { g.switchVersion(t); g.onPlaying() }
            }
            assertEquals("$versions versions, coupure à $cut", 2, g.current)
        }
    }

    @Test fun fluxTroueChangeDeVersionAvantLaPanne() {
        val g = LiveGuard(3)
        assertEquals(Step.WAIT, g.onHole(0))
        assertEquals(Step.WAIT, g.onHole(200_000))
        assertEquals(Step.NEXT_VERSION, g.onHole(235_000)); g.switchVersion(235_000); g.onPlaying()
        // Un trou puis un arrêt : inutile d'attendre d'autres accrocs.
        assertEquals(Step.WAIT, g.onHole(300_000))
        assertEquals(Step.NEXT_VERSION, g.onStall(310_000))
        g.switchVersion(310_000); g.onPlaying()
        // Toutes trouées : la troisième l'est le moins, on y reste.
        assertEquals(Step.WAIT, g.onHole(360_000))
        assertEquals(Step.WAIT, g.onHole(420_000))
        assertEquals(2, g.current)
        for (m in 8..36) assertEquals(Step.WAIT, g.onHole(m * 60_000L))
        val pinned = LiveGuard(3, pinned = true)
        repeat(4) { assertEquals(Step.WAIT, pinned.onHole(it * 1000L)) }
    }

    @Test fun uneCoupureReconnecteDAbord() {
        val g = LiveGuard(2)
        assertEquals(Step.RECONNECT, g.onFailure(0, serverDown = false))
        assertEquals(0L, g.backoffMs())
        assertEquals(Step.NEXT_VERSION, g.onFailure(5_000, serverDown = false))
        g.switchVersion(5_000)
        g.onPlaying()
        assertEquals(Step.RECONNECT, g.onFailure(9_000, serverDown = false))
        g.onStable()
        assertEquals(Step.RECONNECT, g.onFailure(60_000, serverDown = false))
        assertEquals(0L, g.backoffMs())
    }

    @Test fun siToutTombeOnRevientALaMeilleureVersion() {
        val g = LiveGuard(3)
        g.onFailure(0, serverDown = false)
        assertEquals(Step.NEXT_VERSION, g.onFailure(1_000, serverDown = false)); g.switchVersion(1_000)
        assertEquals(Step.NEXT_VERSION, g.onFailure(2_000, serverDown = false)); g.switchVersion(2_000)
        assertEquals(Step.BACK, g.onFailure(3_000, serverDown = false))
        assertEquals(0, g.current)
        assertEquals(Step.RECONNECT, g.onFailure(4_000, serverDown = false))
        g.onPlaying(); g.onStable()
        assertEquals(Step.RECONNECT, g.onFailure(90_000, serverDown = false))
        assertEquals(Step.NEXT_VERSION, g.onFailure(91_000, serverDown = false)); g.switchVersion(91_000)
        assertEquals(Step.BACK, g.onFailure(92_000, serverDown = true))
        assertEquals(0, g.current)
    }

    @Test fun beaucoupDeVersionsNEpuisentPasLesEssais() {
        val g = LiveGuard(14)
        g.onFailure(0, serverDown = false)
        repeat(LiveGuard.MAX_TRIES) { assertEquals(Step.NEXT_VERSION, g.onFailure(it + 1L, serverDown = false)); g.switchVersion(it + 1L) }
        assertEquals(Step.BACK, g.onFailure(9_000, serverDown = false))
        assertEquals(0, g.current)
    }

    @Test fun repliAuLancementSuivi() {
        val g = LiveGuard(3)
        g.startedOn(1, 0)
        assertEquals(1, g.current)
        g.onStall(1_000); g.onStall(2_000)
        assertEquals(Step.NEXT_VERSION, g.onStall(3_000))
        assertEquals(2, g.switchVersion(3_000))
        g.startedOn(-1, 0)
        assertEquals(2, g.current)
    }

    @Test fun serveurInjoignableOuQualiteChoisieNeChangePasDeVersion() {
        val down = LiveGuard(3)
        val pinned = LiveGuard(3, pinned = true)
        repeat(LiveGuard.MAX_FAILURES) {
            assertEquals(Step.RECONNECT, down.onFailure(it * 1000L, serverDown = true))
            assertEquals(Step.RECONNECT, pinned.onFailure(it * 1000L, serverDown = false))
            assertTrue(down.backoffMs() <= 8_000L)
        }
        assertEquals(Step.GIVE_UP, pinned.onFailure(99_000, serverDown = false))
        repeat(LiveGuard.MAX_FAILURES_DOWN - LiveGuard.MAX_FAILURES) { assertEquals(Step.RECONNECT, down.onFailure(99_000, serverDown = true)) }
        assertEquals(Step.GIVE_UP, down.onFailure(99_000, serverDown = true))
        repeat(5) { assertTrue(pinned.onStall(it * 1000L) != Step.NEXT_VERSION) }
    }

    @Test fun laVersionQuiMarcheEstReprise() {
        val urls = listOf("http://a.tv/live/u/p/1.m3u8", "http://a.tv/live/u/p/2.m3u8")
        assertEquals(0, LiveStable.startIndex(urls, 0))
        LiveStable.remember(urls[0], "http://a.tv/live/u/p/2.ts", 0)
        assertEquals(1, LiveStable.startIndex(urls.map { it.replace("a.tv", "b.tv") }, 1_000))
        assertEquals(0, LiveStable.startIndex(urls, 1_800_000))
        LiveStable.forget(urls[0])
        assertEquals(0, LiveStable.startIndex(urls, 1_000))
        assertEquals(0, LiveStable.startIndex(emptyList(), 0))
    }

    private fun list(seq: Long, n: Int = 5): HlsMediaPlaylist {
        val s = (0 until n).map {
            HlsMediaPlaylist.Segment("$it.ts", null, "", 6_000_000L, 0, it * 6_000_000L, null, null, null, 0, -1, false, emptyList())
        }
        return HlsMediaPlaylist(0, "http://x/", emptyList(), -9223372036854775807L, false, 0, false, 0, seq, 3, 6_000_000L, -9223372036854775807L,
            false, false, false, null, s, emptyList(), HlsMediaPlaylist.ServerControl(-9223372036854775807L, false, -9223372036854775807L, -9223372036854775807L, false), emptyMap(), emptyList())
    }

    @Test fun repriseAuMemeEndroit() {
        val spot = liveSpot(list(100), 14_000, "u", 0)!!
        assertEquals(102L, spot.segment)
        // Deux segments plus tard, la même image est 12 s plus tôt dans la liste : trop près du bord sorti, sinon exactement là.
        assertEquals(8_000L, resumePositionMs(spot, list(101), "u", 6_000))
        assertNull(resumePositionMs(spot, list(102), "u", 12_000))
        assertNull(resumePositionMs(spot, list(140), "u", 240_000))
        // Tout vu : deux segments d'avance, pas davantage.
        val end = liveSpot(list(100), 29_900, "u", 0)!!
        assertEquals(18_000L, resumePositionMs(end, list(100), "u", 1_000))
        assertEquals(18_000L, resumePositionMs(end, list(101), "u", 6_000))
        // Déjà revu une fois : on attend la suite à la fin de la liste.
        assertEquals(29_000L, resumePositionMs(end, list(100), "u", 20_000, replay = false))
        assertEquals(23_900L, resumePositionMs(end, list(101), "u", 20_000, replay = false))
        assertEquals(17_900L, resumePositionMs(end, list(102), "u", 12_000))
    }

    @Test fun repriseSurUneAutreVersion() {
        val spot = liveSpot(list(100), 20_000, "u", 0)!! // 10 s de retard sur le direct
        assertEquals(17_000L, resumePositionMs(spot, list(7), "v", 3_000))
        assertEquals(17_000L, resumePositionMs(spot, list(3), "u", 3_000)) // numérotation repartie de zéro
        val end = liveSpot(list(100), 30_000, "u", 0)!!
        assertEquals(24_000L, resumePositionMs(end, list(7), "v", 0, replay = false))
        assertEquals(18_000L, resumePositionMs(end, list(7), "v", 0))
        assertEquals(14_000L, rewindPositionMs(list(7), 20_000))
        assertNull(rewindPositionMs(list(7), 14_000)) // assez d'avance : reculer n'apporterait rien
    }
}
