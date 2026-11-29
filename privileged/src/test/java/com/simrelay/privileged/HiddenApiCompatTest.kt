package com.simrelay.privileged

import android.os.Build
import com.simrelay.privileged.internal.Hidden
import com.simrelay.privileged.internal.SystemCalls
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifica, sulle classi REALI del framework AOSP di ogni livello API (jar android-all di
 * Robolectric), che ogni chiamata binder del servizio privilegiato trovi un overload compatibile
 * e che i getter necessari esistano.
 *
 * Limite: verifica AOSP generico. Le build OEM (One UI) possono differire e vanno verificate sul
 * dispositivo con la diagnostica "signatures".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 31, 32, 33, 34, 35, 36, 37])
class HiddenApiCompatTest {

    private val sdk get() = Build.VERSION.SDK_INT

    @Test
    fun everyBinderCallResolvesOnThisApiLevel() {
        val failures = mutableListOf<String>()
        val report = StringBuilder("API $sdk:\n")
        for (spec in SystemCalls.all()) {
            val applicable = sdk in spec.minSdk..spec.maxSdk
            val cls = Class.forName(spec.iface)
            val resolved = Hidden.resolve(cls, spec.method, spec.candidates)
            val line = "  ${cls.simpleName}.${spec.method}: " +
                (resolved?.let { Hidden.signature(it.first) } ?: "NON TROVATO") +
                if (!applicable) " (non richiesto su API $sdk)" else ""
            report.appendLine(line)
            if (applicable && resolved == null && !spec.optional) {
                failures += "${cls.simpleName}.${spec.method} — firme presenti: " +
                    cls.methods.filter { it.name == spec.method }.joinToString { Hidden.signature(it) }.ifEmpty { "nessuna" }
            }
        }
        println(report)
        assertTrue("API $sdk, chiamate non risolte:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun requiredGettersExistOnThisApiLevel() {
        val missing = SystemCalls.GETTERS
            .filter { it.required && sdk >= it.minSdk }
            .filter { g -> runCatching { Class.forName(g.className).getMethod(g.method) }.isFailure }
            .map { "${it.className.substringAfterLast('.')}.${it.method}" }
        assertTrue("API $sdk, getter mancanti: $missing", missing.isEmpty())
    }

    @Test
    fun serviceStateIsReachableOnEveryApiLevel() {
        // Almeno una delle due strade deve esistere su ogni livello API supportato.
        val tel = Class.forName(SystemCalls.ITELEPHONY)
        val bySlot = Hidden.resolve(tel, "getServiceStateForSlot", SystemCalls.serviceStateForSlot(0).candidates)
        val bySub = Hidden.resolve(tel, "getServiceStateForSubscriber", SystemCalls.serviceStateForSubscriber(1).candidates)
        assertTrue("API $sdk: nessuna via per leggere lo stato di rete", bySlot != null || bySub != null)
        if (sdk >= 35) assertTrue("API $sdk: getServiceStateForSlot assente", bySlot != null)
    }

    @Test
    fun simStateIsReachableOnEveryApiLevel() {
        val tel = Class.forName(SystemCalls.ITELEPHONY)
        val sub = Class.forName(SystemCalls.ISUB)
        val modern = Hidden.resolve(tel, "getSimStateForSlotIndex", SystemCalls.simStateForSlot(0).candidates)
        val legacy = Hidden.resolve(sub, "getSimStateForSlotIndex", SystemCalls.simStateForSlotLegacy(0).candidates)
        assertTrue("API $sdk: nessuna via per leggere lo stato SIM", modern != null || legacy != null)
    }
}
