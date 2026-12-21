package com.rxscale.patient.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ClientRegistryTest {
    private class Client

    private class OtherClient(val client: Client)

    @Test
    fun concurrentCallersGetTheSameClient() {
        val registry = ClientRegistry()
        val created = AtomicInteger()
        val callers = 8
        val ready = CountDownLatch(callers)
        val go = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(callers)
        try {
            val results = List(callers) {
                pool.submit<Client> {
                    ready.countDown()
                    go.await()
                    registry.get(Client::class) {
                        created.incrementAndGet()
                        // Long enough for every other caller to arrive while this one creates.
                        Thread.sleep(50)
                        Client()
                    }
                }
            }
            ready.await()
            go.countDown()
            val clients = results.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals("the client is created once", 1, created.get())
            clients.forEach { assertSame(clients.first(), it) }
        }
        finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun aClientMayUseAnotherClientWhenItIsCreated() {
        val registry = ClientRegistry()
        val other = registry.get(OtherClient::class) { OtherClient(registry.get(Client::class) { Client() }) }
        assertSame(other.client, registry.get(Client::class) { error("created twice") })
        assertSame(other, registry.get(OtherClient::class) { error("created twice") })
    }
}
