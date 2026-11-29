package com.simrelay.poc

import com.simrelay.poc.cycle.CycleConfig
import com.simrelay.poc.cycle.CycleState
import com.simrelay.poc.cycle.SimCycleResult
import com.simrelay.poc.sim.ControlMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CycleStateTest {

    @Test fun roundTripKeepsSimLeftOnForRecovery() {
        val cfg = CycleConfig(listOf("a", "b"), ControlMethod.ESIM_SWITCH, holdMinutes = 10, registrationTimeoutSec = 120)
        val s = CycleState(id = 1, trigger = "pianificato", startedAt = 1000, config = cfg,
            currentIndex = 1, phase = "permanenza", leftOnKeys = listOf("a", "b"), enabledAt = 2000,
            results = listOf(SimCycleResult("a", "SIM A", activated = true, registered = true, registrationSeconds = 42)))
        val back = CycleState.fromJson(s.toJson())!!
        assertEquals(listOf("a", "b"), back.leftOnKeys)
        assertTrue(back.needsRecovery)
        assertEquals(ControlMethod.ESIM_SWITCH, back.config.method)
        assertEquals(42L, back.results.single().registrationSeconds)
        assertFalse(back.finished)
        assertNull(back.results.single().error)
    }

    @Test fun watchdogBoundCoversRetriesAndHold() {
        val cfg = CycleConfig(listOf("a"), holdMinutes = 10, registrationTimeoutSec = 180, retries = 1)
        // 2 tentativi × 180 s + 600 s + 180 s di margine
        assertEquals((360L + 600L + 180L) * 1000L, cfg.maxPerSimMs())
    }

    @Test fun legacyFormatWithSingleKeyIsStillRecovered() {
        val legacy = """{"id":1,"trigger":"t","startedAt":1,"config":{"simKeys":["x"]},"enabledByUsKey":"x","finishedAt":5}"""
        val s = CycleState.fromJson(legacy)!!
        assertEquals(listOf("x"), s.leftOnKeys)
        assertTrue("terminato ma con SIM accesa: va recuperato", s.needsRecovery)
    }

    @Test fun corruptedJsonReturnsNull() {
        assertNull(CycleState.fromJson("{non json"))
        assertNull(CycleConfig.fromJson(null))
        assertTrue(CycleConfig.fromJson(CycleConfig(listOf("x")).toJson())!!.simKeys == listOf("x"))
    }
}
