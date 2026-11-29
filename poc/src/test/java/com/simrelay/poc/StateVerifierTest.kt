package com.simrelay.poc

import com.simrelay.poc.sim.ControlMethod
import com.simrelay.poc.sim.Observation
import com.simrelay.poc.sim.StateVerifier
import com.simrelay.poc.sim.Target
import com.simrelay.privileged.NetworkReg
import com.simrelay.privileged.ServiceStateSnapshot
import com.simrelay.privileged.SubscriptionSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StateVerifierTest {

    private fun sub(active: Boolean, uicc: Boolean?) = SubscriptionSnapshot(
        subId = 1, key = "k", hasIccid = true, slotIndex = 0, displayName = "Test", carrierName = null,
        countryIso = null, mcc = null, mnc = null, isEmbedded = false, cardId = 1, portIndex = 0,
        uiccAppsEnabled = uicc, isOpportunistic = false, numberMasked = null, inAvailable = true, inActive = active,
    )

    private fun ss(registered: Boolean, searching: Boolean = false) = ServiceStateSnapshot(
        slotIndex = 0, simState = 5, voiceState = if (registered) 0 else 1, dataState = if (registered) 0 else 1,
        roaming = false, emergencyOnly = false, operator = null,
        nri = listOf(NetworkReg(1, 1, null, registered, searching, null)), subIdForSlot = 1, signalLevel = 3,
    )

    @Test fun commandOkButStateUnchangedIsNotVerified() {
        // Il comando ha restituito ok ma la SIM è ancora attiva e registrata
        val v = StateVerifier.evaluate(Target.DISABLED, Observation(sub(true, true), ss(true)), ControlMethod.UICC_APPS)
        assertFalse(v.verified)
    }

    @Test fun disabledVerifiedWhenAllRequiredChecksPass() {
        val v = StateVerifier.evaluate(Target.DISABLED, Observation(sub(false, false), ss(false)), ControlMethod.UICC_APPS)
        assertTrue(v.summary(), v.verified)
    }

    @Test fun searchingIsOnlyAWarning() {
        val v = StateVerifier.evaluate(Target.DISABLED, Observation(sub(false, false), ss(false, searching = true)), ControlMethod.UICC_APPS)
        assertTrue(v.verified)
        assertTrue(v.summary().contains("⚠"))
    }

    @Test fun notRegisteredIsDeducedWhenNoActiveSubscriptionAndNoSlotState() {
        // Android 11-14: nessuno stato di rete per uno slot senza subscription attiva
        val v = StateVerifier.evaluate(Target.DISABLED, Observation(sub(false, false), null), ControlMethod.UICC_APPS)
        assertTrue(v.summary(), v.verified)
        assertTrue(v.checks.any { it.detail.startsWith("dedotto") })
    }

    @Test fun unknownNetworkStateForActiveSimIsNotVerified() {
        val v = StateVerifier.evaluate(Target.REGISTERED, Observation(sub(true, true), null), ControlMethod.UICC_APPS)
        assertFalse(v.verified)
    }

    @Test fun readErrorIsNeverVerified() {
        val v = StateVerifier.evaluate(Target.DISABLED, Observation(null, null, readError = "DeadObjectException"), ControlMethod.SIM_POWER)
        assertFalse(v.verified)
    }

    @Test fun uiccFlagUnknownIsNotVerified() {
        val v = StateVerifier.evaluate(Target.DISABLED, Observation(sub(false, null), ss(false)), ControlMethod.UICC_APPS)
        assertFalse(v.verified)
    }

    @Test fun activeButNotRegisteredFailsRegisteredTarget() {
        val obs = Observation(sub(true, true), ss(false))
        assertTrue(StateVerifier.evaluate(Target.ACTIVE, obs, ControlMethod.UICC_APPS).verified)
        assertFalse(StateVerifier.evaluate(Target.REGISTERED, obs, ControlMethod.UICC_APPS).verified)
    }

    @Test fun esimMethodDoesNotRequireUiccFlag() {
        val v = StateVerifier.evaluate(Target.DISABLED, Observation(sub(false, true), ss(false)), ControlMethod.ESIM_SWITCH)
        assertTrue(v.verified)
    }
}
