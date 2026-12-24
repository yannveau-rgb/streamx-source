package eu.streamx.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogSwitchTest {
    @After fun nettoie() = Catalog.clear()

    @Test fun changerDAbonnementVideLesListes() {
        Catalog.switchTo("A")
        Catalog.publish("A", Kind.VOD, emptyList())
        Catalog.publishCats("A", Kind.VOD, emptyList())
        assertTrue(Catalog.loaded(Kind.VOD))
        val e = Catalog.epoch
        Catalog.switchTo("B")
        assertFalse(Catalog.loaded(Kind.VOD))
        assertNull(Catalog.categoriesOf(Kind.VOD))
        assertNotEquals(e, Catalog.epoch)
    }

    @Test fun lAncienChargementNePubliePlusRien() {
        Catalog.switchTo("A")
        Catalog.switchTo("B")
        Catalog.publish("A", Kind.VOD, emptyList())
        Catalog.publishCats("A", Kind.VOD, emptyList())
        assertFalse(Catalog.loaded(Kind.VOD))
        assertNull(Catalog.categoriesOf(Kind.VOD))
        Catalog.publish("B", Kind.VOD, emptyList())
        assertTrue(Catalog.loaded(Kind.VOD))
    }

    @Test fun apresDeconnexionRienNeRevient() {
        Catalog.switchTo("A")
        Catalog.clear()
        Catalog.publish("A", Kind.VOD, emptyList())
        assertFalse(Catalog.loaded(Kind.VOD))
    }

    @Test fun memeAbonnementGardeSesListes() {
        Catalog.switchTo("A")
        Catalog.publish("A", Kind.VOD, emptyList())
        val e = Catalog.epoch
        Catalog.switchTo("A")
        assertTrue(Catalog.loaded(Kind.VOD))
        assertEquals(e, Catalog.epoch)
    }
}
