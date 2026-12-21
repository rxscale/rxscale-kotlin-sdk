package com.rxscale.patient.storefront

import com.rxscale.patient.core.RxError
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxRequest
import com.rxscale.patient.core.RxRequestBody
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxStorefrontAddress
import com.rxscale.patient.core.isPathSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.DateTimeException
import kotlin.coroutines.CoroutineContext

/** The storefront client of this [RxScale]: one instance per [RxScale]. */
public val RxScale.storefront: StorefrontClient
    get() = client(StorefrontClient::class) {
        StorefrontClient(
            http = it.http,
            address = it.configuration.storefront,
            tokens = keystoreTrackingTokens(it.applicationContext, it.configuration.logger),
        )
    }

/**
 * Requests for a doctor's review through the storefront of
 * [com.rxscale.patient.core.RxScaleConfiguration.storefront]: what it offers, the patient's email
 * code, the request with its payment, and the request's status. The calls need no token of yours:
 * the storefront's publishable key names the storefront, the code proves the patient's email
 * address, and the tracking token reads the request.
 *
 * Every call throws an [RxError] when it fails. Without a storefront in the configuration, every
 * call fails with [RxError.FeatureUnavailable] (`storefront`) before any request. A slug that
 * cannot be sent as one URL path segment, or a publishable key with a character outside visible
 * ASCII, names no storefront: [RxError.NotFound] without a request, as the API answers an unknown
 * slug or a wrong key.
 *
 * Too many calls from one device in a short time are [RxError.RateLimited]; wait a minute.
 *
 * The SDK keeps the tracking token of the newest request per storefront, with its payment page
 * while it may await payment, in the app's private storage, encrypted with a key in the Android
 * Keystore, so that the patient finds the request again after the app restarts
 * ([savedTrackingToken]). Call [forgetTrackingToken] when the patient signs out. Nothing else the
 * patient enters is kept beyond the call.
 */
public class StorefrontClient internal constructor(
    private val http: RxHttpClient,
    private val address: RxStorefrontAddress?,
    private val tokens: TrackingTokenStore,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    /**
     * What the storefront offers: its name, the review fee, the questionnaire, the texts to confirm
     * and the further details it asks for.
     *
     * A storefront that cannot take payments at the moment fails with [RxError.Validation] whose
     * one message is `This storefront cannot take payments right now`. A questionnaire without a
     * model is [RxError.Server] with the answer's status.
     */
    public suspend fun configurator(): StorefrontConfigurator {
        val storefront = storefront()
        val response = http.send(request(storefront, "GET", "/v1/storefront/{slug}/configurator"))
        return response.decode(ConfiguratorWire.serializer()).toModel() ?: throw RxError.Server(response.status)
    }

    /**
     * Sends the patient a 6-digit code to [email]. The code is valid for 15 minutes; asking for a
     * new one voids the earlier code. The API answers the same whether or not it sent a code, so
     * that nobody learns which addresses it knows or how many codes it sent: if no code arrives,
     * the patient checks the address and asks again a minute later.
     *
     * An address the API cannot read as one is [RxError.Validation]. The call is not repeated after
     * a failure, because each call sends an email.
     */
    public suspend fun requestCode(email: String) {
        val storefront = storefront()
        val body = buildJsonObject {
            put("email", email)
            put("method", "code")
        }
        http.send(request(storefront, "POST", "/v1/storefront/{slug}/verifications", body = body))
    }

    /**
     * Confirms the patient's [email] address with the [code] from the email, exactly as the patient
     * typed it (leading zeros count), and returns the verification token for [submitRequest].
     *
     * A wrong, expired or already used code is [RxError.Validation] with the one message
     * `Invalid or expired code`; after 5 wrong codes even the right one is refused, and the patient
     * asks for a new code.
     */
    public suspend fun confirm(email: String, code: String): String {
        val storefront = storefront()
        val body = buildJsonObject {
            put("email", email)
            put("code", code)
        }
        val response = http.send(request(storefront, "POST", "/v1/storefront/{slug}/verifications/confirm", body = body))
        return required(response.decode(ConfirmedWire.serializer()).verificationToken, response.status)
    }

    /**
     * Submits [request] and returns where the patient pays and the request's tracking token. The
     * tracking token is kept before this returns ([savedTrackingToken]), in place of the one kept
     * before, also when the call is cancelled once the request exists. When it cannot be kept, the
     * one kept before is forgotten all the same, so that it is never taken for this request. The
     * request reaches a doctor once it is paid.
     *
     * The API refuses a request it cannot take with [RxError.Validation]: a field it names, with
     * nested fields joined by dots (`delivery_address.country`), or messages that belong to no
     * field (a patient under 18, the patient's own address as the pharmacy's, a text not confirmed).
     * Medicine quantities over the storefront's limit name the limit and every line:
     * `cart_quantity`, `max_grams` and `lines.<index>.quantity`. A verification token that expired
     * (an hour after the code was asked for), was used for a request before, or belongs to another
     * storefront is [RxError.NotFound]: confirm the address again. The call is not repeated after a failure,
     * because each request opens a payment.
     */
    public suspend fun submitRequest(request: StorefrontRequest): SubmittedRequest {
        val storefront = storefront()
        val response = http.send(request(storefront, "POST", "/v1/storefront/{slug}/requests", body = request.toBody()))
        val created = response.decode(CreatedWire.serializer())
        val submitted = SubmittedRequest(
            checkoutUrl = required(created.checkoutUrl, response.status),
            trackingToken = required(created.trackingToken, response.status),
        )
        // The request exists now: it is kept even when the caller was cancelled meanwhile.
        withContext(io + NonCancellable) { tokens.write(storefront.slug, KeptRequest(submitted.trackingToken, submitted.checkoutUrl)) }
        return submitted
    }

    /**
     * The status of the request [trackingToken] names. A state this SDK version does not know is
     * [StorefrontStatus.UNKNOWN]. An unknown, expired or withdrawn tracking token is
     * [RxError.NotFound], and so is one that cannot be sent as one URL path segment.
     */
    public suspend fun status(trackingToken: String): StorefrontRequestStatus {
        val storefront = storefront()
        trackingTokenOrNotFound(trackingToken)
        val path = "/v1/storefront/{slug}/requests/{tracking_token}"
        val response = http.send(request(storefront, "GET", path, mapOf("tracking_token" to trackingToken)))
        return try {
            response.decode(StatusWire.serializer()).toModel()
        }
        catch (_: DateTimeException) {
            // A submission time no clock can hold: an answer the SDK cannot read.
            throw RxError.Server(response.status)
        }
    }

    /**
     * Sends the prescription of the request [trackingToken] names to the pharmacy at [email]
     * instead, while [StorefrontDestination.canChange] allows it, and returns where it goes now.
     * It takes the tracking token because the API requires it: the token authorises the change, as
     * it authorises [status]. Pass the kept one ([savedTrackingToken]) or the one [submitRequest]
     * returned.
     * When a prescription was sent already, the new pharmacy gets it by email and the earlier
     * pharmacy's download link stops working.
     *
     * The API refuses an address it cannot use, or the patient's own, with [RxError.Validation]
     * naming `destination_pharmacy_email`, and a change after the pharmacy's download link has
     * expired with [RxError.Validation] and a message. The call is not repeated after a failure.
     */
    public suspend fun setDestinationPharmacyEmail(trackingToken: String, email: String): StorefrontDestination {
        val storefront = storefront()
        trackingTokenOrNotFound(trackingToken)
        val path = "/v1/storefront/{slug}/requests/{tracking_token}/destination-pharmacy-email"
        val body = buildJsonObject { put("destination_pharmacy_email", email) }
        return http.send(request(storefront, "PATCH", path, mapOf("tracking_token" to trackingToken), body))
            .decode(DestinationWire.serializer())
            .toModel()
    }

    /**
     * The tracking token of the newest request submitted on this device for this storefront, or
     * `null`. It stays until [forgetTrackingToken], a new request, or until the device's key for it
     * is lost (the app's data cleared, the app restored onto another device, or a key the device can
     * no longer use, which the SDK replaces).
     */
    public suspend fun savedTrackingToken(): String? = keptRequest()?.trackingToken

    /** Forgets the kept tracking token of this storefront, and its payment page, for example when the patient signs out. */
    public suspend fun forgetTrackingToken() {
        val slug = storefrontForStorage()
        withContext(io) { tokens.remove(slug) }
    }

    /** The newest request kept for this storefront: its tracking token and, while kept, its payment page. */
    internal suspend fun keptRequest(): KeptRequest? {
        val slug = storefrontForStorage()
        return withContext(io) { tokens.read(slug) }
    }

    /** Forgets the kept payment page of this storefront and keeps its tracking token. */
    internal suspend fun dropCheckoutUrl() {
        val slug = storefrontForStorage()
        withContext(io) { tokens.dropCheckout(slug) }
    }

    private fun storefrontForStorage(): String = (address ?: throw RxError.FeatureUnavailable(FEATURE)).slug

    /** The configured storefront, if a request can name it. */
    private fun storefront(): RxStorefrontAddress {
        val storefront = address ?: throw RxError.FeatureUnavailable(FEATURE)
        if (!isPathSegment(storefront.slug) || !isVisibleAscii(storefront.publishableKey)) {
            throw RxError.NotFound()
        }
        return storefront
    }

    private fun trackingTokenOrNotFound(trackingToken: String) {
        if (!isPathSegment(trackingToken) || !isVisibleAscii(trackingToken)) {
            throw RxError.NotFound()
        }
    }

    private fun request(
        storefront: RxStorefrontAddress,
        method: String,
        path: String,
        arguments: Map<String, String> = emptyMap(),
        body: JsonObject? = null,
    ): RxRequest = RxRequest(
        method = method,
        path = path,
        pathArguments = arguments + ("slug" to storefront.slug),
        headers = mapOf(KEY_HEADER to storefront.publishableKey),
        body = body?.let { RxRequestBody.json(it.toString()) },
    )

    internal companion object {
        /** The feature [RxError.FeatureUnavailable] names without a storefront in the configuration. */
        const val FEATURE: String = "storefront"
        const val KEY_HEADER: String = "X-Storefront-Key"
    }
}

/** Every character is visible ASCII, `!` to `~`, and there is at least one. */
internal fun isVisibleAscii(value: String): Boolean = value.isNotEmpty() && value.all { it in '!'..'~' }
