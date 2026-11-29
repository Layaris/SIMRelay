package com.simrelay.poc.core

/**
 * Orologio dell'app. In produzione è l'orologio di sistema; nei test viene sostituito da un
 * tempo virtuale così cicli di decine di minuti vengono verificati in millisecondi.
 */
object AppClock {
    @Volatile
    var now: () -> Long = System::currentTimeMillis
}
