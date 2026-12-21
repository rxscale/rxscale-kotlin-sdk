package com.rxscale.patient.core

import kotlin.reflect.KClass

/**
 * The one client per type of an [RxScale], created on first use. Callers that ask at the same
 * time wait for the first one's [get] and get its client. The lock is reentrant, so a client may
 * get another client while it is created.
 */
internal class ClientRegistry {
    private val clients = HashMap<KClass<*>, Any>()

    fun <T : Any> get(type: KClass<T>, create: () -> T): T = synchronized(clients) {
        @Suppress("UNCHECKED_CAST")
        clients.getOrPut(type, create) as T
    }
}
