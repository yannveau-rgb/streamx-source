package eu.streamx.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KidsGateTest {
    @Test fun quitterUnProfilEnfantDemandeLeCode() {
        assertTrue(KidsGate.needsPinToSelect(hasPin = true, kidsMode = false, activeIsKids = true, targetIsKids = false))
        assertFalse(KidsGate.needsPinToSelect(hasPin = true, kidsMode = false, activeIsKids = true, targetIsKids = true))
        assertFalse(KidsGate.needsPinToSelect(hasPin = true, kidsMode = false, activeIsKids = false, targetIsKids = false))
    }

    @Test fun sansCodeLeParentNestPasEnferme() {
        assertFalse(KidsGate.needsPinToSelect(hasPin = false, kidsMode = false, activeIsKids = true, targetIsKids = false))
        assertFalse(KidsGate.needsPinToManage(hasPin = false, kidsMode = false, activeIsKids = true))
    }

    @Test fun gererLesProfilsDepuisUneSessionEnfantDemandeLeCode() {
        assertTrue(KidsGate.needsPinToManage(hasPin = true, kidsMode = false, activeIsKids = true))
        assertTrue(KidsGate.needsPinToManage(hasPin = true, kidsMode = true, activeIsKids = false))
        assertFalse(KidsGate.needsPinToManage(hasPin = true, kidsMode = false, activeIsKids = false))
    }

    @Test fun unEnfantNeChoisitPasLeCode() {
        assertFalse(KidsGate.mustCreatePin(hasPin = false, activeIsKids = true, savedIsKids = true))
        assertTrue(KidsGate.mustCreatePin(hasPin = false, activeIsKids = false, savedIsKids = true))
        assertFalse(KidsGate.mustCreatePin(hasPin = true, activeIsKids = false, savedIsKids = true))
        assertFalse(KidsGate.mustCreatePin(hasPin = false, activeIsKids = false, savedIsKids = false))
    }

    @Test fun similairesFiltresPourLesEnfants() {
        assertTrue(HubMatcher.kidsVodAllowed("FR | ENFANTS", "Un film quelconque"))
        assertFalse(HubMatcher.kidsVodAllowed("FR | HORREUR", "Un film quelconque"))
        assertFalse(HubMatcher.kidsVodAllowed("FR | ACTION", "Un film quelconque"))
        assertFalse(HubMatcher.kidsVodAllowed(null, "Un film quelconque"))
    }
}
