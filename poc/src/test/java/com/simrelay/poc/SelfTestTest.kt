package com.simrelay.poc

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.simrelay.poc.core.AppClock
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.diag.SelfTest
import com.simrelay.poc.fake.FakePrivilegedService
import com.simrelay.poc.fake.FakeSim
import com.simrelay.poc.sim.SimController
import com.simrelay.privileged.EngineStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Collaudo automatico: lo stato iniziale delle SIM viene sempre ripristinato. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 36])
class SelfTestTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before fun setUp() = EventLog.clear()
    @After fun tearDown() { AppClock.now = System::currentTimeMillis }

    @Test fun fullRunRestoresInitialState() = runTest {
        AppClock.now = { 1_800_000_000_000L + testScheduler.currentTime }
        val on = FakeSim(1, "8939000000000000100", "SIM 1", homeSlot = 0, uiccEnabled = true).apply { activeSince = 0 }
        val off = FakeSim(2, "8939000000000000200", "SIM 2", homeSlot = 1)
        val fake = FakePrivilegedService(mutableListOf(on, off))
        val sim = SimController(app, serviceProvider = { fake }, io = StandardTestDispatcher(testScheduler))

        val report = SelfTest(app, sim) { EngineStatus.READY }.run(SelfTest.Options(toggles = true, airplane = false)) {}

        assertTrue(report, report.contains("SIM 1 [") && report.contains("SIM 2 ["))
        assertFalse(report, report.contains("ripristino non verificato"))
        assertTrue("SIM inizialmente accesa di nuovo accesa", on.active)
        assertFalse("SIM inizialmente spenta di nuovo spenta", off.active)
    }

    @Test fun cancellationDuringVerificationStillRestores() = runTest {
        AppClock.now = { 1_800_000_000_000L + testScheduler.currentTime }
        val off = FakeSim(2, "8939000000000000200", "SIM 2", homeSlot = 1).apply { neverRegisters = true }
        val fake = FakePrivilegedService(mutableListOf(off))
        val sim = SimController(app, serviceProvider = { fake }, io = StandardTestDispatcher(testScheduler))

        val job = launch { SelfTest(app, sim) { EngineStatus.READY }.run(SelfTest.Options(toggles = true, airplane = false)) {} }
        advanceTimeBy(10_000) // accesa dal collaudo, in attesa di una registrazione che non arriva
        assertTrue("precondizione: SIM accesa dal collaudo", off.active)
        job.cancelAndJoin() // es. uscita dall'app

        assertFalse("la SIM accesa dal collaudo deve essere rispenta anche se interrotto", off.active)
    }
}
