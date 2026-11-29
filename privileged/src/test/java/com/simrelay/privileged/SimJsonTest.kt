package com.simrelay.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimJsonTest {

    @Test fun parsesSubscriptionsWithMissingFields() {
        val json = """{"ok":true,"defaultDataSubId":3,"canDisablePhysicalSubscription":false,"subscriptions":[
            {"subId":3,"key":"abc","hasIccid":true,"slotIndex":0,"displayName":"UAE","carrierName":"Etisalat",
             "isEmbedded":true,"cardId":2,"portIndex":0,"uiccAppsEnabled":false,"inAvailable":true,"inActive":false},
            {"subId":9,"key":"def","slotIndex":-1,"inAvailable":false,"inActive":false}]}"""
        val r = SimJson.parseSubscriptions(json)
        assertEquals(2, r.subscriptions.size)
        val esim = r.subscriptions[0]
        assertEquals("UAE", esim.label)
        assertEquals("eSIM", esim.typeLabel)
        assertEquals(false, esim.uiccAppsEnabled)
        assertEquals(3, r.defaultDataSubId)
        assertNull(r.defaultVoiceSubId)
        assertEquals(false, r.canDisablePhysicalSubscription)
        assertNull("campo assente = sconosciuto, non false", r.subscriptions[1].uiccAppsEnabled)
        assertEquals("SIM 9", r.subscriptions[1].label)
    }

    @Test(expected = IllegalStateException::class)
    fun errorResultThrows() {
        SimJson.parseSubscriptions("""{"ok":false,"error":"SecurityException: x"}""")
    }

    @Test fun serviceStateRegistrationUsesWwanOnly() {
        // Registrata solo su IWLAN (Wi-Fi calling): NON conta come registrazione cellulare
        val iwlanOnly = """{"ok":true,"slotIndex":0,"serviceState":{"voiceState":1,"dataState":1,
            "nri":[{"domain":2,"transport":2,"registered":true,"searching":false}]}}"""
        assertFalse(SimJson.parseServiceState(iwlanOnly).registeredCellular)

        // dataState IN_SERVICE con sola registrazione IWLAN (combinePsRegistrationStates): non cellulare
        val iwlanData = """{"ok":true,"slotIndex":0,"serviceState":{"voiceState":1,"dataState":0,
            "nri":[{"domain":2,"transport":2,"registered":true,"searching":false},
                   {"domain":2,"transport":1,"registered":false,"searching":false}]}}"""
        assertFalse(SimJson.parseServiceState(iwlanData).registeredCellular)

        val wwan = """{"ok":true,"slotIndex":1,"serviceState":{"voiceState":1,"dataState":1,
            "nri":[{"domain":1,"transport":1,"registered":true,"searching":false}]}}"""
        assertTrue(SimJson.parseServiceState(wwan).registeredCellular)

        val searching = """{"ok":true,"slotIndex":1,"serviceState":{"voiceState":1,"dataState":1,
            "nri":[{"domain":1,"transport":1,"registered":false,"searching":true}]}}"""
        val s = SimJson.parseServiceState(searching)
        assertFalse(s.registeredCellular)
        assertTrue(s.searchingCellular)
    }

    @Test fun opResult() {
        val op = SimJson.parseOp("""{"ok":true,"method":"ISub.setUiccApplicationsEnabled"}""")
        assertTrue(op.ok)
        assertEquals("ISub.setUiccApplicationsEnabled", op.method)
        assertNull(op.error)
    }
}
