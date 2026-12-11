package com.simrelay.poc

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.simrelay.poc.core.AppClock
import com.simrelay.poc.fake.FakePrivilegedService
import com.simrelay.poc.fake.FakeSim
import com.simrelay.poc.sim.ControlMethod
import com.simrelay.poc.sim.SimController
import com.simrelay.poc.sim.Target
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 36, 37])
class SimControllerTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @After fun tearDown() { AppClock.now = System::currentTimeMillis }

    private fun TestScope.controller(fake: FakePrivilegedService): SimController {
        AppClock.now = { 1_800_000_000_000L + testScheduler.currentTime }
        return SimController(app, serviceProvider = { fake }, io = StandardTestDispatcher(testScheduler))
    }

    private fun esim(subId: Int, port: Int, enabled: Boolean) = FakeSim(subId, "8997100000000000${subId}00",
        "eSIM $subId", embedded = true, homeSlot = 1, port = port, uiccEnabled = true, profileEnabled = enabled)

    @Test fun waitForGivesUpAtTimeoutWhenStateIsNeverReached() = runTest {
        val s = FakeSim(1, "8939000000000000100", "SIM", homeSlot = 0, uiccEnabled = true).apply { neverRegisters = true; activeSince = 0 }
        val c = controller(FakePrivilegedService(mutableListOf(s)))
        val start = testScheduler.currentTime
        val v = c.waitFor(Target.REGISTERED, s.key, ControlMethod.UICC_APPS, timeoutMs = 30_000)
        assertFalse(v.verified)
        assertTrue(testScheduler.currentTime - start in 30_000..32_000)
    }

    @Test fun esimErrorFromEuiccIsReportedAsFailure() = runTest {
        val e = esim(3, port = 0, enabled = false)
        val fake = FakePrivilegedService(mutableListOf(e)).apply { euiccResultCode = 2 }
        val c = controller(fake)
        val op = c.setEnabled(c.findByKey(e.key)!!, true, ControlMethod.ESIM_SWITCH)
        assertFalse(op.ok)
        assertTrue(op.error!!.contains("eUICC"))
    }

    @Test fun esimWithoutAnswerTimesOut() = runTest {
        val e = esim(3, port = 0, enabled = false)
        val fake = FakePrivilegedService(mutableListOf(e)).apply { euiccResultCode = null }
        val c = controller(fake)
        val op = c.setEnabled(c.findByKey(e.key)!!, true, ControlMethod.ESIM_SWITCH)
        assertFalse(op.ok)
        assertTrue(op.error!!.contains("Nessun esito"))
    }

    @Test fun enablingInactiveEsimPicksAFreePort() = runTest {
        val busy = esim(3, port = 0, enabled = true)
        val target = esim(4, port = 0, enabled = false)
        val fake = FakePrivilegedService(mutableListOf(busy, target))
        val c = controller(fake)
        val op = c.setEnabled(c.findByKey(target.key)!!, true, ControlMethod.ESIM_SWITCH)
        assertTrue(op.error, op.ok)
        assertEquals("switch:2:4:1", fake.calls.single())
    }

    @Test fun simPowerUsesRememberedSlotAfterCardDisappears() = runTest {
        val s = FakeSim(1, "8939000000000000100", "SIM", homeSlot = 0, uiccEnabled = true)
        val fake = FakePrivilegedService(mutableListOf(s))
        val c = controller(fake)
        assertTrue(c.setEnabled(c.findByKey(s.key)!!, false, ControlMethod.SIM_POWER).ok)
        val off = c.findByKey(s.key)!!
        assertEquals("card spenta: slot non più riportato", -1, off.slotIndex)
        assertTrue(c.waitFor(Target.DISABLED, s.key, ControlMethod.SIM_POWER, 10_000).verified)
        assertTrue(c.setEnabled(off, true, ControlMethod.SIM_POWER).ok)
        assertEquals(listOf("power:0:0", "power:0:1"), fake.calls)
        assertTrue(c.waitFor(Target.REGISTERED, s.key, ControlMethod.SIM_POWER, 60_000).verified)
    }

    @Test fun esimMethodRefusedForPhysicalSim() = runTest {
        val s = FakeSim(1, "8939000000000000100", "SIM", homeSlot = 0)
        val fake = FakePrivilegedService(mutableListOf(s))
        val c = controller(fake)
        assertFalse(c.setEnabled(c.findByKey(s.key)!!, true, ControlMethod.ESIM_SWITCH).ok)
        assertTrue(fake.calls.isEmpty())
    }

    /** Stessa SIM elencata due volte (voce obsoleta + voce attuale): va scelta quella attiva. */
    @Test fun duplicateEntriesPreferTheActiveOne() = runTest {
        val stale = FakeSim(9, "8939000000000000100", "SIM vecchia", homeSlot = 0).apply { poweredDown = true }
        val current = FakeSim(1, "8939000000000000100", "SIM", homeSlot = 0, uiccEnabled = true)
        assertEquals(stale.key, current.key)
        val c = controller(FakePrivilegedService(mutableListOf(stale, current)))
        assertEquals(1, c.findByKey(current.key)!!.subId)
    }
}
