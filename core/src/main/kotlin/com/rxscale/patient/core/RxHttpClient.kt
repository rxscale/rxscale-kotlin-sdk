package com.rxscale.patient.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * The HTTP stack every SDK module shares: base URL, SDK headers, tokens, retries and error
 * mapping. Each call returns a `2xx` response or throws an [RxError].
 *
 * - Only idempotent requests are retried (GET, HEAD, PUT, DELETE, and POST with an
 *   `Idempotency-Key` header): after an I/O failure, `502`, `503` or `504`, at most twice,
 *   waiting 0.5 s and then 1 s. Timeouts and `429` are not retried.
 * - A `401` on a request with a token invalidates the token and retries once with a fresh one.
 * - A `404` on a request that carries the booking token does the same, once, without waiting,
 *   including a POST that has no `Idempotency-Key`. The same request is sent again, so a key it
 *   already carries is reused. A second `404` is the result. A `404` on any other request is not
 *   retried.
 * - Redirects are not followed; a `3xx` is [RxError.Server] with that status.
 * - A token provider that throws, or returns a token an HTTP header cannot carry, is
 *   [RxError.TokenProvider]; the request is not sent with that token.
 *
 * @suppress
 */
@RxScaleInternalApi
public class RxHttpClient internal constructor(
    private val baseUrl: HttpUrl,
    private val okHttp: OkHttpClient,
    private val sdkVersion: String,
    private val clientInfo: ClientInfo,
    private val logger: RxLogger?,
    private val sleep: suspend (Duration) -> Unit = { delay(it) },
) {
    /**
     * A client of [baseUrl] that belongs to no app: its `User-Agent` names the app and the OS
     * version as `unknown`. The SDK modules test against it on the JVM, where there is no Android
     * context to build an [RxScale] from.
     *
     * @suppress
     */
    @RxScaleInternalApi
    public constructor(baseUrl: String, logger: RxLogger?) : this(
        baseUrl = baseUrl.toHttpUrl(),
        okHttp = defaultOkHttp(),
        sdkVersion = RxScale.sdkVersion,
        clientInfo = UnknownClientInfo,
        logger = logger,
    )

    private val userAgent = userAgent(sdkVersion, clientInfo)
    private val sdkHeader = sdkHeader(sdkVersion)

    /** Clients for requests with their own [RxRequest.timeout]; they share [okHttp]'s connections and threads. */
    private val clientsByTimeout = ConcurrentHashMap<Duration, OkHttpClient>()

    public suspend fun send(request: RxRequest): RxResponse {
        val method = request.method.uppercase()
        val idempotent = isIdempotent(method, request.headers)
        val auth = request.auth as? RxAuth.Token
        val url = baseUrl.newBuilder()
            .apply {
                for (segment in request.path.trimStart('/').split('/')) {
                    addPathSegment(placeholderOf(segment)?.let(request.pathArguments::getValue) ?: segment)
                }
            }
            .apply { request.query.forEach { (name, value) -> addQueryParameter(name, value) } }
            .build()
        var retries = 0
        var refreshedToken = false
        while (true) {
            val token = auth?.let { tokenFor(it, method) }
            val outcome = try {
                okHttpFor(request).newCall(build(request, url, method, auth, token)).await()
            }
            catch (error: IOException) {
                error
            }
            if (outcome is IOException) {
                if (outcome is SocketTimeoutException) {
                    log("http_error", RxLogLevel.WARNING, method, "timeout", "timeout")
                    throw RxError.Timeout(outcome)
                }
                if (idempotent && retries < MAX_RETRIES) {
                    retries += 1
                    log("http_retry", RxLogLevel.INFO, method, "io_error", attempt = retries)
                    sleep(backoff(retries))
                    continue
                }
                log("http_error", RxLogLevel.WARNING, method, "io_error", "network")
                // The path template only: a value in the path (a uid, a room name) or in the
                // query string stays out of the error.
                throw RxError.Network(outcome, "$method ${request.path}")
            }
            val response = outcome as RxResponse
            val rejectedBookingToken = response.status == 404 && auth?.headerName == RxScale.BOOKING_TOKEN_HEADER
            when {
                response.status in 200..299 -> return response
                (response.status == 401 || rejectedBookingToken) && auth != null && token != null && !refreshedToken -> {
                    refreshedToken = true
                    auth.tokens.invalidate(token)
                    log("http_retry", RxLogLevel.INFO, method, response.status.toString(), attempt = 1)
                }
                response.status in RETRYABLE_STATUSES && idempotent && retries < MAX_RETRIES -> {
                    retries += 1
                    log("http_retry", RxLogLevel.INFO, method, response.status.toString(), attempt = retries)
                    sleep(backoff(retries))
                }
                else -> {
                    val error = mapHttpError(response.status, response.header("Retry-After"), response.body)
                    log("http_error", RxLogLevel.WARNING, method, response.status.toString(), error.caseName())
                    throw error
                }
            }
        }
    }

    /**
     * The current token of [auth]. A failure of the provider is [RxError.TokenProvider], also a
     * cancellation that is not the caller's own (a timeout inside the provider), and is logged as
     * `http_error` like every other failed request. A token an HTTP header cannot carry is
     * dropped from the cache and refused without its text: OkHttp's message would quote it.
     */
    private suspend fun tokenFor(auth: RxAuth.Token, method: String): String {
        val token = try {
            auth.tokens.token()
        }
        catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw tokenProviderFailure(method, cancelled)
        }
        catch (error: Exception) {
            throw tokenProviderFailure(method, error)
        }
        if (!token.all { it == '\t' || it in ' '..'~' }) {
            auth.tokens.invalidate(token)
            throw tokenProviderFailure(method, IllegalArgumentException("The token contains a character that an HTTP header cannot carry"))
        }
        return token
    }

    /** The provider's failure as [RxError.TokenProvider], logged without its message: it is the app's text. */
    private fun tokenProviderFailure(method: String, cause: Throwable): RxError.TokenProvider {
        log("http_error", RxLogLevel.WARNING, method, "token_provider", "tokenProvider")
        return RxError.TokenProvider(cause)
    }

    private fun okHttpFor(request: RxRequest): OkHttpClient {
        val timeout = request.timeout ?: return okHttp
        return clientsByTimeout.getOrPut(timeout) {
            val millis = timeout.inWholeMilliseconds
            okHttp.newBuilder()
                .connectTimeout(millis, TimeUnit.MILLISECONDS)
                .readTimeout(millis, TimeUnit.MILLISECONDS)
                .writeTimeout(millis, TimeUnit.MILLISECONDS)
                .build()
        }
    }

    private fun build(request: RxRequest, url: HttpUrl, method: String, auth: RxAuth.Token?, token: String?): Request {
        val body = request.body?.let { it.bytes.toRequestBody(it.contentType.toMediaType()) }
            ?: if (method in BODY_METHODS) ByteArray(0).toRequestBody() else null
        val builder = Request.Builder().url(url).method(method, body)
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        builder
            .header("Accept", "application/json")
            .header("Accept-Language", clientInfo.languageTag.headerSafe())
            .header("User-Agent", userAgent)
            .header("X-RxScale-SDK", sdkHeader)
        if (auth != null && token != null) {
            builder.header(auth.headerName, auth.scheme?.let { "$it $token" } ?: token)
        }
        return builder.build()
    }

    private fun log(name: String, level: RxLogLevel, method: String, status: String, error: String? = null, attempt: Int? = null) {
        val logger = logger ?: return
        val attributes = buildMap {
            put("method", method)
            put("status", status)
            error?.let { put("error", it) }
            attempt?.let { put("attempt", it.toString()) }
        }
        logger.log(RxLogEvent(name, level, attributes))
    }

    internal companion object {
        const val MAX_RETRIES: Int = 2
        val FIRST_BACKOFF: Duration = 500.milliseconds
        private val RETRYABLE_STATUSES = setOf(502, 503, 504)
        private val IDEMPOTENT_METHODS = setOf("GET", "HEAD", "PUT", "DELETE")
        private val BODY_METHODS = setOf("POST", "PUT", "PATCH")

        /** The wait before retry number [retry] (1-based): 0.5 s, then 1 s. */
        fun backoff(retry: Int): Duration = FIRST_BACKOFF * (1 shl (retry - 1))

        fun isIdempotent(method: String, headers: Map<String, String>): Boolean =
            method in IDEMPOTENT_METHODS ||
                method == "POST" && headers.any { (name, value) -> name.equals("Idempotency-Key", ignoreCase = true) && value.isNotBlank() }

        fun defaultOkHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            // The SDK decides which requests are retried; OkHttp must not repeat a POST on its own.
            .retryOnConnectionFailure(false)
            // The API never redirects. Following one would send the token headers to the target,
            // possibly another host or plain http; a 3xx is reported as RxError.Server instead.
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}

private suspend fun Call.await(): RxResponse = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { RxResponse(it.code, it.headers.toMultimap(), it.body.bytes()) }
                }
                catch (e: IOException) {
                    continuation.resumeWithException(e)
                    return
                }
                continuation.resume(result)
            }
        },
    )
}

private fun RxError.caseName(): String = when (this) {
    is RxError.Network -> "network"
    is RxError.Timeout -> "timeout"
    is RxError.RateLimited -> "rateLimited"
    is RxError.NotFound -> "notFound"
    is RxError.Validation -> "validation"
    is RxError.Conflict -> "conflict"
    is RxError.PaymentRequired -> "paymentRequired"
    is RxError.Server -> "server"
    is RxError.Unauthorized -> "unauthorized"
    is RxError.FeatureUnavailable -> "featureUnavailable"
    is RxError.TokenProvider -> "tokenProvider"
}
