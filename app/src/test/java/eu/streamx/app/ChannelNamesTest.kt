package eu.streamx.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Noms de chaînes réels de l'abonnement (relevés par la revue) : plus jamais de « s. », « port4. » ou « E KIDS ». */
class ChannelNamesTest {
    private fun ch(raw: String, expected: String) = assertEquals(raw, expected, cleanChannelName(raw))
    private fun cat(raw: String, expected: String) = assertEquals(raw, expected, cleanLiveCategoryName(raw))

    @Test fun canalFoot() { ch("FR:Canal+Foot.SD", "Canal+ Foot"); ch("FR:Canal+Foot.QHD", "Canal+ Foot") }
    @Test fun bein() { ch("FR:beINSport4.HD", "beIN Sports 4") }
    @Test fun chainesSimples() {
        ch("FR:Mangas.SD", "Mangas"); ch("FR:Disney.Channel.HD", "Disney Channel"); ch("FR:TF1.HD", "TF1")
        ch("FR:France2.FHD", "France 2"); ch("FR:Arte.HD", "Arte"); ch("FR:BFM.TV.HD", "BFM TV"); ch("FR:M6.4k", "M6")
    }
    @Test fun autresPrefixes() {
        ch("KID:Cartoon.Network", "Cartoon Network"); ch("UK: ITV1", "ITV1"); ch("DSTV: SuperSport Variety 1", "SuperSport Variety 1")
        ch("|FR| TF1 FHD HEVC", "TF1"); ch("FR - TF1 HD", "TF1"); ch("FR:Disney+Cinema", "Disney+ Cinema")
    }
    @Test fun categories() {
        cat("SPORTS FR", "SPORTS FR"); cat("FRANCE KIDS", "FRANCE KIDS"); cat("NO Category", "NO Category")
        cat("FR: SPORT", "SPORT"); cat("|FR| CHAINES TNT", "CHAINES TNT")
    }

    @Test fun nonFrTagDetection() {
        assertTrue(nonFrTagRx.containsMatchIn(normalize("CH: TF1 FHD")))
        assertTrue(nonFrTagRx.containsMatchIn(normalize("TF1 SUISSE FHD")))
        assertTrue(nonFrTagRx.containsMatchIn(normalize("SWISS: M6 HD")))
        assertTrue(nonFrTagRx.containsMatchIn(normalize("FR: TF1 Belgique")))
        assertFalse(nonFrTagRx.containsMatchIn(normalize("FR: TF1 FHD")))
        assertFalse(nonFrTagRx.containsMatchIn(normalize("FR: Chérie 25 HD")))
        assertFalse(nonFrTagRx.containsMatchIn(normalize("FR: Disney Channel HD")))
    }

    @Test fun frenchPrioritizedOverSwiss() {
        assertTrue(streamQualityScore("FR: TF1 SD", false) > streamQualityScore("CH: TF1 FHD", false))
        assertTrue(streamQualityScore("FR: TF1 HD", true) > streamQualityScore("FR: TF1 SUISSE FHD", true))
    }

    @Test fun groupLiveQualitiesPrefersFrenchOverSwiss() {
        val swiss = Item(id = "ch1", name = "CH: TF1 FHD", image = null, kind = Kind.LIVE)
        val french = Item(id = "fr1", name = "FR: TF1 HD", image = null, kind = Kind.LIVE)
        val grouped = groupLiveQualities(listOf(swiss, french))
        assertEquals(1, grouped.size)
        val main = grouped[0]
        assertEquals("fr1", main.id)
        assertEquals(listOf("ch1"), main.alts)
        assertEquals(listOf("HD", "FHD · CH"), main.variants.map { it.label })
    }
}
