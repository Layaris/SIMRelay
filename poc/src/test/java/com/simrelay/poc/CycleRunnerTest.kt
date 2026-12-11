package com.simrelay.poc

import android.app.AlarmManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.simrelay.poc.core.AppClock
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Prefs
import com.simrelay.poc.cycle.AlarmScheduler
import com.simrelay.poc.cycle.CycleConfig
import com.simrelay.poc.cycle.CycleRunner
import com.simrelay.poc.cycle.CycleState
import com.simrelay.poc.fake.FakePrivilegedService
import com.simrelay.poc.fake.FakeSim
import com.simrelay.poc.sim.ControlMethod
import com.simrelay.poc.sim.SimController
import com.simrelay.poc.sim.Target
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Ciclo completo contro un dispositivo simulato, in tempo virtuale (10 minuti di permanenza
 * vengono simulati istantaneamente). Esercita: SimController, StateVerifier, persistenza,
 * watchdog, recupero, conteggio SMS.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34, 36, 37])
class CycleRunnerTest {

    private lateinit var app: Application
    private val base = 1_800_000_000_000L

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        EventLog.clear()
    }

    @After fun tearDown() {
        AppClock.now = System::currentTimeMillis
    }

    private class Env(val fake: FakePrivilegedService, val runner: CycleRunner, val sim: SimController)

    private fun TestScope.env(vararg sims: FakeSim, ready: () -> Boolean = { true }): Env {
        AppClock.now = { base + testScheduler.currentTime }
        val fake = FakePrivilegedService(sims.toMutableList())
        val sim = SimController(app, serviceProvider = { fake }, io = StandardTestDispatcher(testScheduler))
        return Env(fake, CycleRunner(app, sim, engineReady = { ready() }), sim)
    }

    private fun physical(subId: Int, slot: Int, delayMs: Long = 20_000) =
        FakeSim(subId, "89390000000000000${subId}0", "SIM $subId", homeSlot = slot, registrationDelayMs = delayMs)

    private fun esim(subId: Int, slot: Int = 1, delayMs: Long = 40_000) =
        FakeSim(subId, "89971000000000000${subId}0", "eSIM $subId", embedded = true, homeSlot = slot,
            registrationDelayMs = delayMs, uiccEnabled = true, profileEnabled = false)

    private fun safetyAlarmPending(): Boolean {
        val am = shadowOf(app.getSystemService(AlarmManager::class.java))
        return am.scheduledAlarms.any { shadowOf(it.operation).savedIntent.action == AlarmScheduler.ACTION_SAFETY }
    }

    @Test
    fun simOffOnTwoLayersIsFullyReEnabled() = runTest {
        // SIM fisica spenta su due livelli: UICC disabilitate (primo tentativo o SIM Manager) e
        // alimentazione spenta dal metodo alternativo, memorizzato come metodo di spegnimento.
        val s1 = physical(1, slot = 0).apply { uiccEnabled = false; poweredDown = true }
        val e = env(s1)
        Prefs(app).rememberSlot(s1.key, 0)
        Prefs(app).rememberOffMethod(s1.key, ControlMethod.SIM_POWER.name)

        val st = e.runner.run(CycleConfig(listOf(s1.key), ControlMethod.AUTO, holdMinutes = 1), "test")

        val r = st.results.single()
        assertTrue("riattivata su tutti i livelli: $r", r.activated && r.registered && r.disabledVerified)
        assertEquals(listOf("power:0:1", "uicc:1:true"), e.fake.calls.take(2))
    }

    @Test
    fun esimWithProfileAndUiccOffIsFullyReEnabled() = runTest {
        val s3 = esim(3).apply { uiccEnabled = false } // profilo disabilitato E applicazioni UICC spente
        val e = env(s3)
        Prefs(app).rememberOffMethod(s3.key, ControlMethod.UICC_APPS.name)

        val st = e.runner.run(CycleConfig(listOf(s3.key), ControlMethod.AUTO, holdMinutes = 1), "test")

        val r = st.results.single()
        assertTrue("profilo e UICC riattivati: $r", r.activated && r.registered && r.disabledVerified)
        assertTrue(e.fake.calls.toString(), e.fake.calls.take(2) == listOf("switch:2:3:0", "uicc:3:true"))
    }

    @Test
    fun sequentialCycleActivatesRegistersAndDisablesEachSim() = runTest {
        val s1 = physical(1, slot = 0, delayMs = 20_000)
        val s3 = esim(3).apply { profileEnabled = true; uiccEnabled = false } // eSIM con profilo attivo, UICC spente
        val e = env(s1, s3)
        val cfg = CycleConfig(listOf(s1.key, s3.key), ControlMethod.UICC_APPS, holdMinutes = 10)

        val st = e.runner.run(cfg, "test")

        assertTrue(st.finished)
        assertTrue(st.outcome, st.outcome!!.contains("tutte le SIM gestite risultano disattivate"))
        assertEquals(2, st.results.size)
        st.results.forEach { r ->
            assertTrue("${r.label}: $r", r.activated && r.registered && r.disabledVerified)
            assertEquals(1, r.attempts)
            assertNull(r.error)
        }
        assertTrue(st.results[0].registrationSeconds!! in 20..26)
        assertTrue(st.results[1].registrationSeconds!! in 40..46)
        assertEquals(listOf("uicc:1:true", "uicc:1:false", "uicc:3:true", "uicc:3:false"), e.fake.calls)
        assertEquals("mai due SIM accese insieme in modalità sequenziale", 1, e.fake.maxSimultaneousActive)
        assertFalse(s1.active || s3.active)
        assertTrue("durata ≥ 2 × 10 min", testScheduler.currentTime >= 20 * 60_000)
        val persisted = CycleState.fromJson(Prefs(app).cycleStateJson)!!
        assertTrue(persisted.finished)
        assertTrue(persisted.leftOnKeys.isEmpty())
        assertFalse("watchdog annullato dopo spegnimento verificato", safetyAlarmPending())
    }

    @Test
    fun simThatNeverRegistersIsRetriedThenSkipped() = runTest {
        val bad = physical(1, 0).apply { neverRegisters = true }
        val good = physical(2, 1)
        val e = env(bad, good)
        val st = e.runner.run(CycleConfig(listOf(bad.key, good.key), holdMinutes = 1, registrationTimeoutSec = 60, retries = 1), "test")

        val r1 = st.results[0]
        assertEquals(2, r1.attempts)
        assertTrue(r1.activated)
        assertFalse(r1.registered)
        assertTrue(r1.disabledVerified)
        assertTrue(r1.error!!.contains("registrazione"))
        assertTrue(st.results[1].registered && st.results[1].disabledVerified)
        assertEquals(listOf("uicc:1:true", "uicc:1:false", "uicc:1:true", "uicc:1:false", "uicc:2:true", "uicc:2:false"),
            e.fake.calls)
    }

    @Test
    fun commandOkButSimStaysOnIsAnAnomalyAndWatchdogStaysArmed() = runTest {
        val stuck = physical(1, 0).apply { ignoreDisable = true }
        val e = env(stuck)
        val st = e.runner.run(CycleConfig(listOf(stuck.key), holdMinutes = 1), "test")

        assertFalse(st.results[0].disabledVerified)
        assertTrue(st.outcome!!.contains("anomalie"))
        assertEquals("la SIM accesa resta tracciata per il recupero", listOf(stuck.key), st.leftOnKeys)
        assertTrue(st.needsRecovery)
        assertTrue("watchdog ancora pianificato", safetyAlarmPending())

        // Il watchdog riprova: questa volta il dispositivo obbedisce.
        stuck.ignoreDisable = false
        assertEquals("SIM spente in sicurezza", e.runner.recover("watchdog"))
        assertFalse(stuck.active)
        assertFalse(CycleState.fromJson(Prefs(app).cycleStateJson)!!.needsRecovery)
    }

    @Test
    fun watchdogNeverGivesUpWhileASimIsLeftOn() = runTest {
        val stuck = physical(1, 0).apply { ignoreDisable = true }
        val e = env(stuck)
        e.runner.run(CycleConfig(listOf(stuck.key), holdMinutes = 1), "test")
        repeat(CycleRunner.MAX_FAST_ATTEMPTS + 2) { e.runner.recover("watchdog") }
        val st = CycleState.fromJson(Prefs(app).cycleStateJson)!!
        assertEquals(CycleRunner.MAX_FAST_ATTEMPTS + 2, st.safetyAttempts)
        assertTrue(stuck.active)
        assertTrue("dopo i tentativi rapidi il watchdog continua (ogni ora)", safetyAlarmPending())
    }

    @Test
    fun twoSimsLeftOnAreBothTrackedUntilEachIsVerifiedOff() = runTest {
        // Bug trovato in revisione: lo spegnimento verificato della SIM B cancellava traccia e
        // watchdog della SIM A rimasta accesa.
        val a = physical(1, 0).apply { ignoreDisable = true }
        val b = physical(2, 1)
        val e = env(a, b)
        val st = e.runner.run(CycleConfig(listOf(a.key, b.key), holdMinutes = 1), "test")
        assertFalse(st.results[0].disabledVerified)
        assertTrue(st.results[1].disabledVerified)
        assertEquals(listOf(a.key), st.leftOnKeys)
        assertTrue("watchdog ancora armato per la SIM A", safetyAlarmPending())

        a.ignoreDisable = false
        assertEquals("SIM spente in sicurezza", e.runner.recover("watchdog"))
        assertFalse(a.active || b.active)
        assertFalse(safetyAlarmPending())
    }

    @Test
    fun newCycleDoesNotOverwritePendingRecovery() = runTest {
        // Bug trovato in revisione: un nuovo ciclo cancellava lo stato con la SIM da spegnere.
        val s1 = physical(1, 0).apply { uiccEnabled = true; activeSince = 0 }
        val e = env(s1, ready = { false })
        val pending = CycleState(1, "test", base, CycleConfig(listOf(s1.key)), leftOnKeys = listOf(s1.key),
            finishedAt = base, outcome = "anomalie")
        Prefs(app).cycleStateJson = pending.toJson()

        val st = e.runner.run(CycleConfig(listOf(s1.key)), "pianificato")
        assertEquals(pending.id, st.id)
        assertEquals(listOf(s1.key), CycleState.fromJson(Prefs(app).cycleStateJson)!!.leftOnKeys)
        assertTrue(e.fake.calls.isEmpty())
        assertTrue("nuovo tentativo di recupero pianificato", safetyAlarmPending())
    }

    @Test
    fun unreadableStateIsNeverTreatedAsDisabled() = runTest {
        // Bug trovato in revisione: una lettura fallita produceva un'osservazione vuota che
        // superava i controlli di "spenta" e cancellava il watchdog.
        val s1 = physical(1, 0).apply { uiccEnabled = true; activeSince = 0 }
        val e = env(s1)
        e.fake.failReads = true
        val v = e.sim.waitFor(Target.DISABLED, s1.key, ControlMethod.AUTO, 20_000)
        assertFalse(v.summary(), v.verified)
        assertTrue(v.summary().contains("lettura"))
    }

    @Test
    fun autoFallsBackToAlternativeMethodAndRemembersIt() = runTest {
        // Modem che dichiara il supporto ma ignora il flag UICC: in AUTO il secondo tentativo
        // usa l'alimentazione SIM; il metodo viene ricordato per i cicli successivi.
        val s1 = physical(1, 0).apply { uiccEnabled = true; activeSince = 0; uiccIgnored = true }
        val e = env(s1)
        val first = e.runner.run(CycleConfig(listOf(s1.key), holdMinutes = 1), "test")
        assertTrue(first.results[0].toString(), first.results[0].disabledVerified)
        assertEquals(listOf("uicc:1:true", "uicc:1:false", "power:0:0"), e.fake.calls)

        e.fake.calls.clear()
        val second = e.runner.run(CycleConfig(listOf(s1.key), holdMinutes = 1), "test")
        assertTrue(second.results[0].toString(), second.results[0].registered && second.results[0].disabledVerified)
        // Stesso metodo dello spegnimento + ripristino del flag UICC lasciato disabilitato dal 1° tentativo
        assertEquals("riaccesa con lo stesso metodo con cui era stata spenta",
            listOf("power:0:1", "uicc:1:true", "power:0:0"), e.fake.calls)
    }

    @Test
    fun engineUnavailableTouchesNothing() = runTest {
        val s1 = physical(1, 0)
        val e = env(s1, ready = { false })
        val st = e.runner.run(CycleConfig(listOf(s1.key)), "test")
        assertTrue(st.outcome!!.contains("Motore privilegiato non disponibile"))
        assertTrue(e.fake.calls.isEmpty())
        assertTrue(testScheduler.currentTime >= 60_000)
    }

    @Test
    fun exceptionDuringEnableDoesNotStopTheCycle() = runTest {
        val broken = physical(1, 0).apply { throwOnEnable = true }
        val good = physical(2, 1)
        val e = env(broken, good)
        val st = e.runner.run(CycleConfig(listOf(broken.key, good.key), holdMinutes = 1), "test")

        assertNotNull(st.results[0].error)
        assertTrue("spegnimento tentato comunque", "uicc:1:false" in e.fake.calls)
        assertTrue(st.results[1].registered && st.results[1].disabledVerified)
    }

    @Test
    fun missingSimIsReportedAndDoesNotCauseFalseAnomaly() = runTest {
        val s1 = physical(1, 0)
        val e = env(s1)
        val st = e.runner.run(CycleConfig(listOf("0000000000000000", s1.key), holdMinutes = 1), "test")
        assertTrue(st.results[0].error!!.contains("non trovata"))
        assertTrue(st.results[1].registered)
        assertTrue(st.outcome, st.outcome!!.contains("tutte le SIM gestite risultano disattivate"))
    }

    @Test
    fun recoverAfterCrashDisablesSimLeftOn() = runTest {
        val s1 = physical(1, 0).apply { uiccEnabled = true; activeSince = 0 }
        val e = env(s1)
        val crashed = CycleState(id = 1, trigger = "test", startedAt = base, config = CycleConfig(listOf(s1.key)),
            phase = "permanenza", leftOnKeys = listOf(s1.key), enabledAt = base)
        Prefs(app).cycleStateJson = crashed.toJson()

        assertEquals("SIM spente in sicurezza", e.runner.recover("riavvio"))
        assertFalse(s1.active)
        val st = CycleState.fromJson(Prefs(app).cycleStateJson)!!
        assertTrue(st.finished)
        assertTrue(st.outcome!!.contains("interrotto"))
        assertFalse(st.needsRecovery)
    }

    @Test
    fun recoverWithoutEngineIsPostponedNotClosed() = runTest {
        val s1 = physical(1, 0).apply { uiccEnabled = true }
        val e = env(s1, ready = { false })
        Prefs(app).cycleStateJson = CycleState(1, "test", base, CycleConfig(listOf(s1.key)),
            leftOnKeys = listOf(s1.key)).toJson()

        assertTrue(e.runner.recover("riavvio").contains("nuovo tentativo"))
        assertTrue("watchdog riarmato", safetyAlarmPending())
        assertTrue(CycleState.fromJson(Prefs(app).cycleStateJson)!!.needsRecovery)
        assertTrue(s1.active)
    }

    @Test
    fun smsReceivedDuringHoldAreCountedWithoutDuplicates() = runTest {
        val s1 = physical(1, 0, delayMs = 10_000)
        val e = env(s1)
        launch {
            delay(10_000 + 2 * 60_000) // durante la permanenza
            EventLog.log("sms", "test", JSONObject().put("subId", 1).put("duplicate", false))
            EventLog.log("sms", "test dup", JSONObject().put("subId", 1).put("duplicate", true))
            EventLog.log("sms", "altra SIM", JSONObject().put("subId", 9).put("duplicate", false))
        }
        val st = e.runner.run(CycleConfig(listOf(s1.key), holdMinutes = 5), "test")
        assertEquals(1, st.results[0].smsReceived)
    }

    @Test
    fun esimCycleUsesProfileSwitchAndNeverDeletesProfiles() = runTest {
        val e3 = esim(3)
        val e = env(e3)
        val st = e.runner.run(CycleConfig(listOf(e3.key), ControlMethod.ESIM_SWITCH, holdMinutes = 1), "test")
        assertTrue(st.results[0].toString(), st.results[0].registered && st.results[0].disabledVerified)
        assertEquals(listOf("switch:2:3:0", "switch:2:-1:0"), e.fake.calls)
        assertFalse(e3.profileEnabled)
    }

    @Test
    fun cancellationMidCycleDisablesCurrentSimAndStops() = runTest {
        val s1 = physical(1, 0)
        val s2 = physical(2, 1)
        val e = env(s1, s2)
        val job = launch { e.runner.run(CycleConfig(listOf(s1.key, s2.key), holdMinutes = 10), "test") }
        advanceTimeBy(5 * 60_000) // durante la permanenza della prima SIM
        assertTrue(s1.active)
        job.cancelAndJoin()

        assertFalse("SIM corrente spenta anche se il servizio viene fermato", s1.active)
        assertTrue("seconda SIM mai toccata", e.fake.calls.none { it.startsWith("uicc:2") })
        val st = CycleState.fromJson(Prefs(app).cycleStateJson)!!
        assertFalse(st.finished)
        assertTrue(st.leftOnKeys.isEmpty())
        assertEquals("chiuso senza azioni", e.runner.recover("riavvio servizio"))
        assertFalse(CycleState.fromJson(Prefs(app).cycleStateJson)!!.needsRecovery)
    }

    @Test
    fun autoFallsBackToSimPowerWhenModemCannotDisablePhysicalSim() = runTest {
        // Modem senza supporto UICC dinamico (come l'emulatore). La SIM viene vista accesa (slot
        // memorizzato), spenta via alimentazione, poi gestita dal ciclo in modalità automatica.
        val s1 = physical(1, 0).apply { uiccEnabled = true; activeSince = 0 }
        val e = env(s1)
        e.fake.canDisablePhysical = false
        val sub = e.sim.findByKey(s1.key)!! // memorizza slot e capacità
        assertTrue(e.sim.setEnabled(sub, false, ControlMethod.AUTO).ok)
        assertEquals("card spenta: slot non più riportato", -1, e.sim.findByKey(s1.key)!!.slotIndex)
        val st = e.runner.run(CycleConfig(listOf(s1.key), holdMinutes = 1), "test") // metodo AUTO (default)
        assertEquals(listOf("power:0:0", "power:0:1", "power:0:0"), e.fake.calls)
        assertTrue(st.results[0].toString(), st.results[0].registered && st.results[0].disabledVerified)
    }

    @Test
    fun uiccToggleIgnoredByModemIsCaughtByVerification() = runTest {
        // Riproduce quanto osservato sull'emulatore Android 16: comando "ok", flag aggiornato,
        // ma la SIM resta attiva e registrata.
        val s1 = physical(1, 0).apply { uiccEnabled = true; activeSince = 0 }
        val e = env(s1)
        e.fake.canDisablePhysical = false
        val sub = e.sim.findByKey(s1.key)!!
        assertTrue(e.sim.setEnabled(sub, false, ControlMethod.UICC_APPS).ok)
        val v = e.sim.waitFor(Target.DISABLED, s1.key, ControlMethod.UICC_APPS, 30_000)
        assertFalse(v.summary(), v.verified)
        assertTrue(s1.active)
    }

    @Test
    fun autoUsesProfileSwitchForEsim() = runTest {
        val e3 = esim(3)
        val e = env(e3)
        val st = e.runner.run(CycleConfig(listOf(e3.key), holdMinutes = 1), "test")
        assertEquals(listOf("switch:2:3:0", "switch:2:-1:0"), e.fake.calls)
        assertTrue(st.results[0].registered && st.results[0].disabledVerified)
    }

    @Test
    fun legacyAndroidWithoutSlotStateStillVerifiesDisable() = runTest {
        val s1 = physical(1, 0)
        val e = env(s1)
        e.fake.legacyServiceState = true // Android 11-14: nessuno stato di rete per slot senza SIM attiva
        val st = e.runner.run(CycleConfig(listOf(s1.key), holdMinutes = 1), "test")
        assertTrue(st.results[0].registered)
        assertTrue(st.results[0].disabledVerified)
    }
}
