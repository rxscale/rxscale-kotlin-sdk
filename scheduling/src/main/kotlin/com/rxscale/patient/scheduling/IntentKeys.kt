package com.rxscale.patient.scheduling

import java.util.UUID

/**
 * One `Idempotency-Key` per intent (for example: hold this slot with this reason). The key is
 * reused for every attempt of the intent until it succeeds or the server answers `409`; after
 * that the same intent gets a new key. A replay after a lost answer therefore returns what the
 * first attempt created instead of creating it twice.
 */
internal class IntentKeys(private val newKey: () -> String = { UUID.randomUUID().toString() }) {
    private val keys = LinkedHashMap<Any, String>()

    @Synchronized
    fun key(intent: Any): String {
        val key = keys.getOrPut(intent, newKey)
        while (keys.size > MAX_INTENTS) {
            keys.remove(keys.keys.first())
        }
        return key
    }

    /** Drops [key] of [intent], unless a concurrent attempt already replaced it. */
    @Synchronized
    fun finish(intent: Any, key: String) {
        if (keys[intent] == key) {
            keys.remove(intent)
        }
    }

    private companion object {
        /** Intents remembered at most; the oldest is forgotten first. */
        const val MAX_INTENTS = 16
    }
}
