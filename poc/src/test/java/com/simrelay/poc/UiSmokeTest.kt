package com.simrelay.poc

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.simrelay.poc.ui.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Avvio dell'interfaccia e navigazione tra le schede senza Shizuku installato (stato iniziale
 * di un dispositivo appena configurato). Verifica che nulla vada in crash su ogni versione.
 *
 * Nota: richiede espresso-core 3.7.0 esplicito; la 3.5.0 portata da compose-ui-test fallisce
 * sotto Robolectric 4.18 (NoSuchMethodException InputManager.getInstance).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 31, 34, 36, 37])
class UiSmokeTest {

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun allTabsRenderWithoutShizuku() {
        compose.onNodeWithText("Motore privilegiato: Shizuku").assertIsDisplayed()
        compose.onNodeWithText("Shizuku non installato").assertIsDisplayed()
        compose.onNodeWithText("Installa Shizuku").assertIsDisplayed()

        compose.onNodeWithText("SIM").performClick()
        compose.onNodeWithText("Shizuku non pronto: stato SIM non leggibile.").assertIsDisplayed()

        compose.onNodeWithText("Test").performClick()
        compose.onNodeWithText("Configurazione ciclo").assertIsDisplayed()
        compose.onNodeWithText("Nessuna: selezionale nella scheda SIM.").assertIsDisplayed()

        compose.onNodeWithText("Diagnostica").performClick()
        compose.onNodeWithText("Collaudo automatico (senza computer)").assertIsDisplayed()
        compose.onNodeWithText("Avvia collaudo").assertIsDisplayed()
    }
}
