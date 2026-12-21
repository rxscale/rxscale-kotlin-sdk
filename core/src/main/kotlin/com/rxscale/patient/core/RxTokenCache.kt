package com.rxscale.patient.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.util.Base64
import kotlin.coroutines.CoroutineContext
import kotlin.math.floor

/**
 * Keeps the last token of a provider in memory and asks the provider again when the token's
 * `exp` is less than 30 seconds away, in whole seconds. A token without a readable `exp` is used
 * once.
 *
 * Callers that need a token while the provider is being asked wait for that one call, whatever
 * kind of token it returns, and all get its token or its failure. A caller that is cancelled
 * stops waiting at once; the call goes on while another caller still waits for it. When the last
 * waiting caller is cancelled, the call is cancelled too and its answer is not kept, so the next
 * caller asks the provider again. The cache sets no timeout of its own on the provider.
 *
 * @suppress
 */
@RxScaleInternalApi
public class RxTokenCache internal constructor(
    private val provider: suspend () -> String,
    private val nowEpochSeconds: () -> Long,
) {
    public constructor(provider: suspend () -> String) : this(provider, { System.currentTimeMillis() / 1000 })

    private class Cached(val token: String, val expiresAt: Long)

    /** One provider call and how many callers wait for it; [waiters] is guarded by [lock]. */
    private class SharedCall {
        lateinit var answer: Deferred<String>
        var waiters = 0
    }

    private val lock = Any()
    private var cached: Cached? = null
    private var inFlight: SharedCall? = null

    /**
     * The provider calls run here, not in a caller's job: a cancelled caller must not cancel a
     * call that others still wait for. The last waiter to leave cancels it.
     */
    private val calls = CoroutineScope(SupervisorJob())

    public suspend fun token(): String {
        // The call runs on the dispatcher of the caller that starts it, as the provider would without the cache.
        val callerContext = currentCoroutineContext().minusKey(Job)
        var startsTheCall = false
        val call = synchronized(lock) {
            cached?.takeIf { it.expiresAt - nowEpochSeconds() >= MIN_REMAINING_SECONDS }?.let { return it.token }
            val running = inFlight ?: newCall(callerContext).also {
                inFlight = it
                startsTheCall = true
            }
            running.waiters++
            running
        }
        try {
            // Started outside the lock: on an immediate dispatcher (Dispatchers.Main.immediate on
            // the main thread) the provider runs right here until it first suspends, and must not
            // hold up the other callers while it does.
            if (startsTheCall) {
                call.answer.start()
            }
            return call.answer.await()
        }
        finally {
            leave(call)
        }
    }

    /** How many callers wait for the provider call in flight; for tests. */
    internal fun waitingCallers(): Int = synchronized(lock) { inFlight?.waiters ?: 0 }

    /** Forgets [token] if it is the cached one, so that the next [token] call asks the provider. */
    public suspend fun invalidate(token: String): Unit = synchronized(lock) {
        if (cached?.token == token) {
            cached = null
        }
    }

    /**
     * A caller stops waiting for [call]: it has the answer, or it was cancelled. When the last
     * waiter leaves a call that has not ended, the call is retired and cancelled, so that the next
     * caller starts a new one and the retired call's answer, if it still comes, is dropped.
     *
     * A call that ended while still in flight never ran its body: its dispatcher refused to start
     * it (an executor shut down, a main looper that quit). Its `finally` will not take it out, so
     * the first caller that leaves it does.
     */
    private fun leave(call: SharedCall) {
        synchronized(lock) {
            call.waiters--
            if (inFlight !== call) {
                return
            }
            if (call.answer.isCompleted) {
                inFlight = null
                return
            }
            if (call.waiters > 0) {
                return
            }
            inFlight = null
        }
        call.answer.cancel()
    }

    /**
     * The provider call that every caller waits for until it ends, not started yet: [token]
     * starts it after it left [lock]. Holds [lock].
     */
    private fun newCall(callerContext: CoroutineContext): SharedCall {
        val call = SharedCall()
        call.answer = calls.async(callerContext, start = CoroutineStart.LAZY) {
            var fresh: String? = null
            try {
                fresh = provider()
                fresh
            }
            finally {
                // In the same step as the call ends: a caller that comes after it sees the new
                // cache, never this finished call. A retired call no longer owns the cache.
                synchronized(lock) {
                    if (inFlight === call) {
                        inFlight = null
                        cached = fresh?.let { token -> jwtExpiry(token)?.let { Cached(token, it) } }
                    }
                }
            }
        }
        return call
    }

    internal companion object {
        const val MIN_REMAINING_SECONDS: Long = 30
    }
}

/** The `exp` claim of a JWT, read through [jwtClaims]; `null` if it cannot be read. */
internal fun jwtExpiry(token: String): Long? =
    (jwtClaims(token)?.get("exp") as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.let { floor(it).toLong() }

/**
 * When the JWT [token] expires: its `exp` claim, read through [jwtClaims]; `null` if it cannot be read.
 *
 * @suppress
 */
@RxScaleInternalApi
public fun jwtExpiresAt(token: String): Instant? = jwtExpiry(token)?.let(Instant::ofEpochSecond)

/**
 * The claims of a JWT; `null` if they cannot be read. The SDK holds no signing key, so it only reads
 * the claims it needs (`exp`, `sub`) to plan its requests; the server that issued the token
 * verifies it whenever the token is used.
 */
internal fun jwtClaims(token: String): JsonObject? {
    val parts = token.split('.')
    if (parts.size != 3) {
        return null
    }
    return try {
        RxJson.parseToJsonElement(Base64.getUrlDecoder().decode(parts[1]).decodeToString()) as? JsonObject
    }
    catch (_: IllegalArgumentException) {
        null
    }
}
