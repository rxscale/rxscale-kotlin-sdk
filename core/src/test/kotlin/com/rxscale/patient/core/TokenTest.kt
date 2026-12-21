package com.rxscale.patient.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds

class TokenTest {
    @Test
    fun refreshesTokenBeforeExpiry() {
        val fixtures = loadFixtures("core").filterValues { it.kind == "token" }
        assertTrue("the token fixtures are present", fixtures.size >= 5)
        fixtures.forEach { (name, fixture) -> runFixture(name, fixture) }

        assertEquals(2, fixtures.getValue("token-replaced-before-expiry").expected.providerCalls)
        assertEquals(1, fixtures.getValue("token-reused-while-valid").expected.providerCalls)
    }

    @Test
    fun readsExpWithoutTheSigningKey() {
        assertEquals(1_800_000_600L, jwtExpiry(jwt(1_800_000_600)))
        // base64url with '-' and '_' and without padding
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":1800000000,"n":"??>>"}""".encodeToByteArray())
        assertTrue(payload.contains('-') || payload.contains('_'))
        assertEquals(1_800_000_000L, jwtExpiry("e30.$payload.x"))
        assertEquals(1_800_000_000L, jwtExpiry("e30.${Base64.getUrlEncoder().encodeToString("""{"exp":1800000000.9}""".encodeToByteArray())}.x"))
        assertNull(jwtExpiry("opaque-token"))
        assertNull(jwtExpiry("e30.e30.x"))
        assertNull(jwtExpiry("e30.!!!.x"))
        assertNull(jwtExpiry(jwt(null)))
    }

    @Test
    fun otherModulesReadTheSameExpiryAsAnInstant() {
        assertEquals(Instant.ofEpochSecond(1_800_000_600), jwtExpiresAt(jwt(1_800_000_600)))
        assertNull(jwtExpiresAt("opaque-token"))
        assertNull(jwtExpiresAt(jwt(null)))
    }

    @Test
    fun aPayloadInPlainBase64IsUnreadable() {
        // The same claims as above in plain base64, whose alphabet has '+' and '/' instead of '-' and '_'.
        val plain = Base64.getEncoder().withoutPadding().encodeToString("""{"exp":1800000000,"n":"??>>"}""".encodeToByteArray())
        assertTrue(plain.contains('+') || plain.contains('/'))
        assertNull("a JWT is base64url only", jwtExpiry("e30.$plain.x"))
        assertNull(jwtClaims("e30.$plain.x"))
    }

    @Test
    fun comparesExpiryInWholeSeconds() = runTest {
        fun cacheOf(vararg exps: String): Pair<RxTokenCache, () -> Int> {
            var calls = 0
            val tokens = exps.map { "e30.${Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":$it}""".encodeToByteArray())}.x" }
            return RxTokenCache(provider = { tokens[calls++] }, nowEpochSeconds = { NOW_EPOCH_SECONDS }) to { calls }
        }
        // exp is read down to whole seconds: 30.9 s left counts as 30 s, which is still used.
        val (kept, keptCalls) = cacheOf("${NOW_EPOCH_SECONDS + 30}.9", "${NOW_EPOCH_SECONDS + 600}")
        assertEquals(kept.token(), kept.token())
        assertEquals(1, keptCalls())
        // 30.0 s minus a fraction is 29 s, which is replaced.
        val (replaced, replacedCalls) = cacheOf("${NOW_EPOCH_SECONDS + 29}.99", "${NOW_EPOCH_SECONDS + 600}")
        replaced.token()
        replaced.token()
        assertEquals(2, replacedCalls())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun concurrentWaitersShareOneProviderCallForEveryKindOfToken() = runTest {
        val kinds = mapOf(
            "opaque" to "opaque-token",
            "unreadable exp" to jwt(null),
            "less than 30 s left" to jwt(NOW_EPOCH_SECONDS + 10),
            "valid" to jwt(NOW_EPOCH_SECONDS + 600),
        )
        for ((kind, token) in kinds) {
            val answer = CompletableDeferred<String>()
            var calls = 0
            val cache = RxTokenCache(provider = { calls++; answer.await() }, nowEpochSeconds = { NOW_EPOCH_SECONDS })
            val waiters = List(5) { async { cache.token() } }
            runCurrent()
            answer.complete(token)
            assertEquals("$kind: every waiter gets the token", List(5) { token }, waiters.awaitAll())
            assertEquals("$kind: one provider call", 1, calls)
        }
    }

    /** A provider that counts its calls and records whether one was cancelled. */
    private class CountingProvider(private val answer: suspend (call: Int) -> String) {
        var calls = 0
        var cancelled = 0

        suspend fun invoke(): String {
            val call = ++calls
            return try {
                answer(call)
            }
            catch (cancellation: CancellationException) {
                cancelled++
                throw cancellation
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aWaiterCancelledWhileAnotherStillWaitsLeavesTheCallRunning() = runTest {
        for (cancelFirst in listOf(true, false)) {
            val answer = CompletableDeferred<String>()
            val provider = CountingProvider { answer.await() }
            val cache = RxTokenCache(provider = provider::invoke, nowEpochSeconds = { NOW_EPOCH_SECONDS })
            val waiters = List(2) { async { cache.token() } }
            runCurrent()
            val (cancelled, other) = if (cancelFirst) waiters[0] to waiters[1] else waiters[1] to waiters[0]
            cancelled.cancel()
            runCurrent()
            answer.complete("opaque-token")

            assertEquals("the other waiter gets the token", "opaque-token", other.await())
            assertTrue(cancelled.isCancelled)
            assertEquals("cancelling the ${if (cancelFirst) "first" else "second"} of two waiters leaves the call running", 0, provider.cancelled)
            assertEquals(1, provider.calls)
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aProviderThatNeverAnswersDoesNotHoldTheNextCallerOnceItsWaiterIsCancelled() = runTest {
        val provider = CountingProvider { call -> if (call == 1) awaitCancellation() else "opaque-token" }
        val cache = RxTokenCache(provider = provider::invoke, nowEpochSeconds = { NOW_EPOCH_SECONDS })
        val lone = async { cache.token() }
        runCurrent()
        lone.cancel()
        runCurrent()

        val next = withTimeoutOrNull(600.seconds) { cache.token() }

        assertEquals("the next caller asks the provider again and gets its answer", "opaque-token", next)
        assertEquals(2, provider.calls)
        assertEquals("the call nobody waited for any more was cancelled", 1, provider.cancelled)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cancellingEveryWaiterCancelsTheProviderCall() = runTest {
        val provider = CountingProvider { awaitCancellation() }
        val cache = RxTokenCache(provider = provider::invoke, nowEpochSeconds = { NOW_EPOCH_SECONDS })
        val waiters = List(3) { async { cache.token() } }
        runCurrent()
        waiters.forEach { it.cancel() }
        runCurrent()

        assertTrue(waiters.all { it.isCancelled })
        assertEquals("the provider coroutine is cancelled with its last waiter", 1, provider.cancelled)
        assertEquals(1, provider.calls)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun theLateAnswerOfACallNobodyWaitsForIsNotKept() = runTest {
        val late = CompletableDeferred<String>()
        // A provider that does not react to cancellation still answers in the end.
        val provider = CountingProvider { call -> if (call == 1) withContext(NonCancellable) { late.await() } else "opaque-token" }
        val cache = RxTokenCache(provider = provider::invoke, nowEpochSeconds = { NOW_EPOCH_SECONDS })
        val lone = async { cache.token() }
        runCurrent()
        lone.cancel()
        runCurrent()
        late.complete(jwt(NOW_EPOCH_SECONDS + 600))
        runCurrent()

        assertEquals("the next caller does not get the abandoned call's token", "opaque-token", cache.token())
        assertEquals(2, provider.calls)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aRetiredCallThatAnswersLateLeavesItsReplacementInFlight() = runTest {
        val late = CompletableDeferred<String>()
        val replacement = CompletableDeferred<String>()
        val provider = CountingProvider { call ->
            when (call) {
                // Ignores cancellation, so it still answers after it was retired.
                1 -> withContext(NonCancellable) { late.await() }
                2 -> replacement.await()
                else -> "a-third-call"
            }
        }
        val cache = RxTokenCache(provider = provider::invoke, nowEpochSeconds = { NOW_EPOCH_SECONDS })
        val lone = async { cache.token() }
        runCurrent()
        lone.cancel()
        runCurrent()
        val first = async { cache.token() }
        runCurrent()
        late.complete("late-token")
        runCurrent()
        val second = async { cache.token() }
        runCurrent()
        val token = jwt(NOW_EPOCH_SECONDS + 600)
        replacement.complete(token)

        assertEquals("both callers get the replacement's token", listOf(token, token), listOf(first.await(), second.await()))
        assertEquals("the second caller joined the replacement instead of starting a third call", 2, provider.calls)
        assertEquals("the replacement's token is cached", token, cache.token())
    }

    /**
     * One thread that runs a coroutine resumed on it at once instead of dispatching it, as
     * `Dispatchers.Main.immediate` does on the main thread.
     */
    private class ImmediateDispatcher : CoroutineDispatcher() {
        @Volatile
        private var owner: Thread? = null
        val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable -> Thread(runnable).also { owner = it } }

        override fun isDispatchNeeded(context: CoroutineContext): Boolean = Thread.currentThread() !== owner

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            executor.execute(block)
        }
    }

    @Test
    fun aProviderThatBlocksBeforeItSuspendsDoesNotHoldOtherCallersAtTheLock() {
        val blocking = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val cache = RxTokenCache(
            provider = {
                calls.incrementAndGet()
                blocking.countDown()
                // Blocks its thread before its first suspension point.
                release.await(10, TimeUnit.SECONDS)
                yield()
                "opaque-token"
            },
            nowEpochSeconds = { NOW_EPOCH_SECONDS },
        )
        val immediate = ImmediateDispatcher()
        val probe = Executors.newSingleThreadExecutor()
        // On the immediate dispatcher, starting the call runs the provider in this caller's
        // thread until it first suspends.
        val first = CoroutineScope(immediate).async { cache.token() }
        val second = CompletableFuture<String>()
        try {
            assertTrue("the provider runs", blocking.await(5, TimeUnit.SECONDS))
            thread { second.complete(runBlocking { cache.token() }) }
            // The probe takes the cache's lock too, so it waits as long as the second caller would.
            val joined = probe.submit<Boolean> {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (cache.waitingCallers() < 2 && System.nanoTime() < deadline) {
                    Thread.sleep(5)
                }
                cache.waitingCallers() == 2
            }
            val result = runCatching { joined.get(3, TimeUnit.SECONDS) }.getOrNull()
            assertEquals("while the provider blocks, the second caller gets past the lock and joins its call", true, result)
        }
        finally {
            release.countDown()
            probe.shutdownNow()
        }
        val tokens = runBlocking { withTimeout(5_000) { listOf(first.await(), second.await()) } }
        immediate.executor.shutdown()
        assertEquals(listOf("opaque-token", "opaque-token"), tokens)
        assertEquals("one provider call for both", 1, calls.get())
    }

    @Test
    fun aCallWhoseDispatcherRefusesToStartItDoesNotStayInFlight() {
        val calls = AtomicInteger()
        val cache = RxTokenCache(provider = { calls.incrementAndGet(); "opaque-token" }, nowEpochSeconds = { NOW_EPOCH_SECONDS })
        val executor = Executors.newSingleThreadExecutor()
        val closing = executor.asCoroutineDispatcher()
        // The first caller runs on an executor that shuts down before it asks. The executor
        // refuses to start the provider call, which ends before its body runs, and the caller
        // fails: with the call's CancellationException, or with its own when it can no longer be
        // resumed on the executor. (Through the HTTP client, the first case is
        // RxError.TokenProvider, because the caller itself is still active.)
        val first = runBlocking {
            runCatching {
                withTimeout(5_000) {
                    CoroutineScope(closing).async {
                        executor.shutdown()
                        cache.token()
                    }.await()
                }
            }
        }
        val failure = first.exceptionOrNull()
        assertTrue("the first caller is cancelled: $failure", failure is CancellationException && failure !is TimeoutCancellationException)
        assertEquals("the provider never ran", 0, calls.get())

        val next = runBlocking { withTimeout(5_000) { runCatching { cache.token() } } }

        assertEquals("the next caller asks the provider again", "opaque-token", next.getOrNull())
        assertEquals(1, calls.get())
        assertEquals("nothing is left in flight", 0, cache.waitingCallers())
    }

    /** Runs what is dispatched to it only when the test calls [runAll]. */
    private class ManualDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(queue) { queue.addLast(block) }
        }

        fun runAll() {
            while (true) {
                val block = synchronized(queue) { queue.removeFirstOrNull() } ?: break
                block.run()
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aWaiterThatLeavesAFinishedCallLateLeavesTheNextCallInFlight() = runTest {
        val firstAnswer = CompletableDeferred<String>()
        val secondAnswer = CompletableDeferred<String>()
        val provider = CountingProvider { call ->
            when (call) {
                1 -> firstAnswer.await()
                2 -> secondAnswer.await()
                else -> "a-third-call"
            }
        }
        val cache = RxTokenCache(provider = provider::invoke, nowEpochSeconds = { NOW_EPOCH_SECONDS })
        val manual = ManualDispatcher()
        val x = async { cache.token() }
        runCurrent()
        val a = CoroutineScope(manual).async { cache.token() }
        manual.runAll()
        assertEquals("A and X wait for call 1", 2, cache.waitingCallers())
        // Call 1 ends normally with a token used once, so nothing is cached.
        firstAnswer.complete("opaque-token-1")
        runCurrent()
        assertEquals("opaque-token-1", x.await())
        // A has not left call 1 yet: its resume waits on the manual dispatcher. B starts call 2.
        val b = async { cache.token() }
        runCurrent()
        // Now A leaves call 1, which ended before call 2 started.
        manual.runAll()
        assertEquals("opaque-token-1", a.await())
        val c = async { cache.token() }
        runCurrent()
        val token = jwt(NOW_EPOCH_SECONDS + 600)
        secondAnswer.complete(token)

        assertEquals("B and C get call 2's token", listOf(token, token), listOf(b.await(), c.await()))
        assertEquals("C joined call 2 instead of starting a third call", 2, provider.calls)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aFailedCallIsSharedAndTheNextCallAsksAgain() = runTest {
        val answer = CompletableDeferred<String>()
        var calls = 0
        val cache = RxTokenCache(provider = { if (calls++ == 0) answer.await() else "opaque-token" }, nowEpochSeconds = { NOW_EPOCH_SECONDS })
        val waiters = List(3) { async { runCatching { cache.token() } } }
        runCurrent()
        answer.completeExceptionally(IllegalStateException("no signed-in patient"))
        val results = waiters.awaitAll()
        assertTrue("every waiter gets the failure: $results", results.all { it.exceptionOrNull() is IllegalStateException })
        assertEquals("opaque-token", cache.token())
        assertEquals(2, calls)
    }

    @Test
    fun concurrent401sRefreshTheTokenOnce() = runTest {
        MockWebServer().use { server ->
            val first = jwt(NOW_EPOCH_SECONDS + 600, id = 0)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder().code(if (request.headers["X-RxScale-Booking-Token"] == first) 401 else 200).body("{}").build()
            }
            server.start()
            var calls = 0
            val cache = RxTokenCache(provider = { jwt(NOW_EPOCH_SECONDS + 600, id = calls++) }, nowEpochSeconds = { NOW_EPOCH_SECONDS })
            val auth = RxAuth.Token(headerName = "X-RxScale-Booking-Token", scheme = null, tokens = cache)
            val client = testClient(server)

            val statuses = List(3) { async { client.send(RxRequest("GET", "/v1/conformance", auth = auth)).status } }.awaitAll()

            assertEquals(listOf(200, 200, 200), statuses)
            assertEquals("one call for the first token, one for the refresh", 2, calls)
            val sent = List(server.requestCount) { server.takeRequest().headers["X-RxScale-Booking-Token"] }
            assertEquals("each request is sent once with each token", mapOf(first to 3, jwt(NOW_EPOCH_SECONDS + 600, id = 1) to 3), sent.groupingBy { it }.eachCount())
        }
    }

    @Test
    fun concurrent404sRefreshTheBookingTokenOnce() = runTest {
        MockWebServer().use { server ->
            val first = jwt(NOW_EPOCH_SECONDS + 600, id = 0)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder()
                        .code(if (request.headers["X-RxScale-Booking-Token"] == first) 404 else 200)
                        .body(if (request.headers["X-RxScale-Booking-Token"] == first) """{"error":"Resource not found"}""" else "{}")
                        .build()
            }
            server.start()
            var calls = 0
            val cache = RxTokenCache(provider = { jwt(NOW_EPOCH_SECONDS + 600, id = calls++) }, nowEpochSeconds = { NOW_EPOCH_SECONDS })
            val auth = RxAuth.Token(headerName = "X-RxScale-Booking-Token", scheme = null, tokens = cache)
            val client = testClient(server)
            val request = RxRequest(
                method = "POST",
                path = "/v1/scheduling/holds/{uid}/confirm",
                pathArguments = mapOf("uid" to "appointment-0001"),
                headers = mapOf("Idempotency-Key" to "key-0001"),
                auth = auth,
            )

            val statuses = List(3) { async { client.send(request).status } }.awaitAll()

            assertEquals(listOf(200, 200, 200), statuses)
            assertEquals("one call for the first token, one for the refresh", 2, calls)
            val recorded = List(server.requestCount) { server.takeRequest() }
            val sent = recorded.map { it.headers["X-RxScale-Booking-Token"] }
            assertEquals(
                "each request is sent once with each token",
                mapOf(first to 3, jwt(NOW_EPOCH_SECONDS + 600, id = 1) to 3),
                sent.groupingBy { it }.eachCount(),
            )
            assertEquals(List(recorded.size) { "key-0001" }, recorded.map { it.headers["Idempotency-Key"] })
        }
    }

    @Test
    fun a404OnAnotherTokenIsNotFoundWithoutARetry() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(404).body("""{"error":"Resource not found"}""").build())
            server.start()
            var calls = 0
            val cache = RxTokenCache(provider = { calls += 1; "opaque-token" }, nowEpochSeconds = { NOW_EPOCH_SECONDS })
            val auth = RxAuth.Token(headerName = "Authorization", scheme = "Bearer", tokens = cache)
            val client = testClient(server)

            val error = runCatching {
                client.send(RxRequest(method = "POST", path = "/v1/conformance", auth = auth))
            }.exceptionOrNull()

            assertTrue("expected NotFound, got $error", error is RxError.NotFound)
            assertEquals("a 404 on a token other than the booking token is not retried", 1, server.requestCount)
            assertEquals(1, calls)
            assertEquals("Bearer opaque-token", server.takeRequest().headers["Authorization"])
        }
    }

    @Test
    fun invalidatingAnOlderTokenKeepsTheCurrentOne() = runTest {
        var calls = 0
        val cache = RxTokenCache(provider = { jwt(NOW_EPOCH_SECONDS + 600 + calls++) }, nowEpochSeconds = { NOW_EPOCH_SECONDS })
        val first = cache.token()
        cache.invalidate("some-older-token")
        assertEquals(first, cache.token())
        cache.invalidate(first)
        assertEquals(jwt(NOW_EPOCH_SECONDS + 601), cache.token())
        assertEquals(2, calls)
    }
}
