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
        assertEquals(Step.WAIT, g.onStall(130_000))
        assertEquals(Step.WAIT, g.onStall(260_000))
    }

    @Test fun troisAccrocsEnDeuxMinutesChangentDeVersion() {
        val g = LiveGuard(2)
        assertEquals(4_000L, g.resumeBufferMs(0))
        g.onStall(0); g.onStall(30_000)
        assertEquals(6_000L, g.resumeBufferMs(30_000))
        assertEquals(Step.NEXT_VERSION, g.onStall(60_000))
        assertEquals(1, g.switchVersion(60_000))
        // La seconde accroche aussi : pas de va-et-vient vers la première avant cinq minutes.
        g.onStall(70_000); g.onStall(80_000)
        assertEquals(Step.WAIT, g.onStall(90_000))
        g.onStall(361_000); g.onStall(362_000)
        assertEquals(Step.NEXT_VERSION, g.onStall(363_000))
        assertEquals(0, g.switchVersion(363_000))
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
        repeat(5) { assertEquals(Step.WAIT, pinned.onStall(it * 1000L)) }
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
        // Tout vu : on repart au bout de la liste, jamais 18 s en arrière.
        val end = liveSpot(list(100), 29_900, "u", 0)!!
        assertEquals(29_000L, resumePositionMs(end, list(100), "u", 1_000))
        assertEquals(23_900L, resumePositionMs(end, list(101), "u", 6_000))
    }

    @Test fun repriseSurUneAutreVersion() {
        val spot = liveSpot(list(100), 20_000, "u", 0)!! // 10 s de retard sur le direct
        assertEquals(17_000L, resumePositionMs(spot, list(7), "v", 3_000))
        assertEquals(17_000L, resumePositionMs(spot, list(3), "u", 3_000)) // numérotation repartie de zéro
        val end = liveSpot(list(100), 30_000, "u", 0)!!
        assertEquals(24_000L, resumePositionMs(end, list(7), "v", 0))
    }
}
