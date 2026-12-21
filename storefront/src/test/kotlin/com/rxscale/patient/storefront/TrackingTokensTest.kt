package com.rxscale.patient.storefront

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyPermanentlyInvalidatedException
import com.rxscale.patient.core.RxHttpClient
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogLevel
import com.rxscale.patient.core.RxStorefrontAddress
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.CoroutineContext

private fun aesKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

/** A key the cipher refuses: not an AES key. */
private val UNUSABLE_KEY: SecretKey = SecretKeySpec(ByteArray(8), "DES")

/**
 * Stands for the Android Keystore's key, which outlives the app's process: [get] returns the
 * current key, [reset] deletes it, and the next [get] creates a new one. While [gone] holds errors,
 * [get] throws the first, as the Keystore does for a key that is gone for good; [reset] removes it
 * and creates a new key.
 * The gets numbered in [failing] (from 1) fail once, as the Keystore does now and then.
 */
private class TestKey(var current: SecretKey = aesKey(), gone: List<Exception> = emptyList()) : TokenKey {
    val gone = ArrayDeque(gone)
    var resets = 0
    var gets = 0
    val failing = mutableSetOf<Int>()

    override fun get(): SecretKey {
        gets++
        if (failing.remove(gets)) {
            throw ProviderException("the Keystore failed for a moment")
        }
        gone.firstOrNull()?.let { throw it }
        return current
    }

    override fun reset() {
        resets++
        gone.removeFirstOrNull()
        current = aesKey()
    }
}

/** The Keystore's key was invalidated: the lock screen was removed, say. */
private fun invalidated() = KeyPermanentlyInvalidatedException()

private val KEPT = KeptRequest("tracking-token-0001", "https://payments.example.com/checkout/0001")

/** A read the key could not do now, logged by the error's class only. */
private fun unavailable(errorClass: String) =
    RxLogEvent("storefront_tracking_token_unavailable", RxLogLevel.WARNING, mapOf("error" to errorClass))

/**
 * The tracking token's and the payment page's storage. On a device the key lives in the Android
 * Keystore, which the JVM does not have: these tests seal with the same AES-GCM code and a key made
 * here, which stands for the Keystore's key that outlives the app's process. Creating the Keystore
 * key itself is a device check.
 */
@RunWith(RobolectricTestRunner::class)
class TrackingTokensTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val key = TestKey()
    private val logger = RecordingLogger()

    private fun preferences(): SharedPreferences = context.getSharedPreferences(TRACKING_TOKEN_PREFERENCES, Context.MODE_PRIVATE)

    private fun store(key: TokenKey = this.key): SealedTrackingTokenStore = SealedTrackingTokenStore(preferences(), AesGcmCipher(key), logger)

    @Test
    fun aRequestOneStoreWroteIsReadByTheNextOneAfterARelaunch() {
        store().write("example-shop", KEPT)
        // A new process: new objects over the same file and the same Keystore key.
        assertEquals(KEPT, store().read("example-shop"))
    }

    @Test
    fun theStoreTheAppGetsSharesOneFileAcrossInstances() {
        keystoreTrackingTokens(context, logger, key).write("example-shop", KEPT)
        assertEquals(KEPT, keystoreTrackingTokens(context, logger, key).read("example-shop"))
        assertTrue(preferences().contains(trackingTokenEntry("example-shop")))
    }

    @Test
    fun eachStorefrontKeepsItsOwnRequest() {
        val store = store()
        store.write("example-shop", KEPT)
        store.write("other-shop", KeptRequest("tracking-token-0002", null))
        assertEquals(KEPT, store.read("example-shop"))
        assertEquals(KeptRequest("tracking-token-0002", null), store.read("other-shop"))
        store.write("example-shop", KeptRequest("tracking-token-0003", "https://payments.example.com/checkout/0003"))
        assertEquals("the newest one replaces the one before", "tracking-token-0003", store.read("example-shop")?.trackingToken)
        assertNull(store.read("third-shop"))
    }

    @Test
    fun aRequestWithoutAPaymentPageReplacesTheOneBeforeWithItsPage() {
        val store = store()
        store.write("example-shop", KEPT)
        store.write("example-shop", KeptRequest("tracking-token-0002", null))
        assertEquals(KeptRequest("tracking-token-0002", null), store.read("example-shop"))
    }

    @Test
    fun thePaymentPageIsDroppedAloneAndTheTokenStays() {
        val store = store()
        store.write("example-shop", KEPT)
        store.dropCheckout("example-shop")
        assertEquals(KeptRequest("tracking-token-0001", null), store().read("example-shop"))
        assertFalse(preferences().contains(checkoutUrlEntry("example-shop")))
    }

    @Test
    fun theFileHoldsNoTokenOrPageInTheClear() {
        store().write("example-shop", KEPT)
        val stored = preferences().all
        assertEquals(2, stored.size)
        stored.forEach { (name, value) ->
            for (secret in listOf("tracking-token", "payments.example.com", "checkout/0001")) {
                assertFalse("the entry's name holds no secret: $name", secret in name)
                assertFalse("the value holds no secret: $value", secret in value.toString())
            }
        }
    }

    @Test
    fun aValueMovedToAnotherEntryCannotBeRead() {
        val store = store()
        store.write("example-shop", KEPT)
        val token = preferences().getString(trackingTokenEntry("example-shop"), null)
        val page = preferences().getString(checkoutUrlEntry("example-shop"), null)
        preferences().edit().putString(trackingTokenEntry("other-shop"), token).commit()
        assertNull("another storefront's entry", store.read("other-shop"))
        // The page sealed as the token's: the token entry does not open.
        preferences().edit().putString(trackingTokenEntry("third-shop"), page).commit()
        assertNull("the page's value in a token's entry", store.read("third-shop"))
        // Another storefront's page next to this storefront's token does not open either.
        store.write("fourth-shop", KeptRequest("tracking-token-0004", null))
        preferences().edit().putString(checkoutUrlEntry("fourth-shop"), page).commit()
        assertEquals(KeptRequest("tracking-token-0004", null), store.read("fourth-shop"))
        assertEquals(KEPT, store.read("example-shop"))
    }

    @Test
    fun aValueTheKeyCannotOpenReadsAsNoneIsDroppedAndIsLoggedWithoutDetails() {
        store().write("example-shop", KEPT)
        // Another key: the app's data was restored onto another device, say.
        assertNull(store(TestKey()).read("example-shop"))
        assertFalse("the token is dropped", preferences().contains(trackingTokenEntry("example-shop")))
        assertFalse("its page goes with it", preferences().contains(checkoutUrlEntry("example-shop")))
        assertEquals(listOf(RxLogEvent("storefront_tracking_token_unreadable", RxLogLevel.WARNING)), logger.snapshot())
    }

    @Test
    fun aStoredValueThatIsNotBase64ReadsAsNoneAndIsDropped() {
        preferences().edit().putString(trackingTokenEntry("example-shop"), "not base64 at all !").commit()
        assertNull(store().read("example-shop"))
        assertFalse(preferences().contains(trackingTokenEntry("example-shop")))
    }

    @Test
    fun aPageThatCannotBeReadIsDroppedAndTheTokenStays() {
        store().write("example-shop", KEPT)
        preferences().edit().putString(checkoutUrlEntry("example-shop"), "not base64 at all !").commit()
        assertEquals(KeptRequest("tracking-token-0001", null), store().read("example-shop"))
        assertFalse(preferences().contains(checkoutUrlEntry("example-shop")))
    }

    @Test
    fun aKeyThatIsGoneForGoodIsReplacedOnceAndTheRequestIsKept() {
        for (gone in listOf(invalidated(), UnrecoverableKeyException("the key cannot be recovered"))) {
            val key = TestKey(gone = listOf(gone))
            val store = store(key)
            store.write("example-shop", KEPT)
            assertEquals("$gone", 1, key.resets)
            assertEquals("$gone: the token and the page, both under the new key", KEPT, store.read("example-shop"))
            assertEquals("$gone", emptyList<RxLogEvent>(), logger.snapshot())
        }
    }

    @Test
    fun aKeystoreThatFailsForAMomentWhileSealingKeepsTheKeyAndEveryOtherRequest() {
        for (failure in listOf<(TestKey) -> Unit>({ it.failing += it.gets + 1 }, { it.current = UNUSABLE_KEY })) {
            preferences().edit().clear().commit()
            val key = TestKey()
            store(key).write("other-shop", KeptRequest("tracking-token-0002", null))
            val usable = key.current
            failure(key)
            store(key).write("example-shop", KEPT)
            assertEquals("the key stays", 0, key.resets)
            assertEquals(RxLogEvent("storefront_tracking_token_not_saved", RxLogLevel.WARNING), logger.snapshot().last())
            key.current = usable
            assertNull("this request is not kept", store(key).read("example-shop"))
            assertEquals("the other storefront's request still opens", KeptRequest("tracking-token-0002", null), store(key).read("other-shop"))
        }
    }

    @Test
    fun aKeyThatFailsOnceWhileTheRequestIsSealedKeepsTheTokenAndThePageUnderOneKey() {
        val key = TestKey()
        // The second use of the key fails: in between the token and the page, if each took its own.
        key.failing += 2
        store(key).write("example-shop", KEPT)
        key.failing.clear()
        assertEquals(KEPT, store(key).read("example-shop"))
        assertEquals(emptyList<RxLogEvent>(), logger.snapshot())
    }

    @Test
    fun aKeystoreFailureWhileOpeningKeepsEveryStorefrontsRequestForTheNextRead() {
        val key = TestKey()
        store(key).write("example-shop", KEPT)
        store(key).write("other-shop", KeptRequest("tracking-token-0002", null))
        key.failing += key.gets + 1
        assertNull("nothing kept for now", store(key).read("example-shop"))
        assertEquals("logged by its class", listOf(unavailable("ProviderException")), logger.snapshot())
        assertEquals("the key stays", 0, key.resets)
        assertTrue(preferences().contains(trackingTokenEntry("example-shop")))
        assertEquals(KEPT, store(key).read("example-shop"))
        assertEquals(KeptRequest("tracking-token-0002", null), store(key).read("other-shop"))
        // The same while opening the page: the token comes back without it, and the page stays.
        key.failing += key.gets + 2
        assertEquals(KeptRequest("tracking-token-0001", null), store(key).read("example-shop"))
        assertEquals(KEPT, store(key).read("example-shop"))
        assertEquals(
            "nothing was dropped; each read the key could not do is logged",
            listOf(unavailable("ProviderException"), unavailable("ProviderException")),
            logger.snapshot(),
        )
    }

    @Test
    fun aReadTheKeyCannotDoNowIsLoggedByTheErrorsClassWithoutAValueTheSlugOrTheMessage() {
        val key = TestKey()
        store(key).write("example-shop", KEPT)
        key.failing += key.gets + 1
        assertNull(store(key).read("example-shop"))

        val event = logger.snapshot().single()
        assertEquals(unavailable("ProviderException"), event)
        assertEquals(setOf("error"), event.attributes.keys)
        val text = event.name + " " + event.attributes.values.joinToString(" ")
        for (secret in listOf("example-shop", "tracking-token-0001", KEPT.checkoutUrl!!, "the Keystore failed for a moment")) {
            assertFalse("the event holds no \"$secret\"", secret in text)
        }
    }

    @Test
    fun aKeyThatCannotOpenKeepsTheValuesUntilTheNextWriteReplacesTheKey() {
        val key = TestKey()
        store(key).write("example-shop", KEPT)
        store(key).write("other-shop", KeptRequest("tracking-token-0002", null))
        // The Keystore's key became unusable (an OS update, a lock screen removed).
        key.gone += invalidated()
        assertNull(store(key).read("example-shop"))
        assertEquals("reading leaves the key alone", 0, key.resets)
        assertTrue(preferences().contains(trackingTokenEntry("example-shop")))
        assertEquals(listOf(unavailable("KeyPermanentlyInvalidatedException")), logger.snapshot())
        // The next request replaces the key; what the old key sealed is dropped as it is read.
        store(key).write("example-shop", KeptRequest("tracking-token-0003", null))
        assertEquals(1, key.resets)
        assertEquals(KeptRequest("tracking-token-0003", null), store(key).read("example-shop"))
        assertNull(store(key).read("other-shop"))
        assertFalse(preferences().contains(trackingTokenEntry("other-shop")))
        assertEquals(
            listOf(unavailable("KeyPermanentlyInvalidatedException"), RxLogEvent("storefront_tracking_token_unreadable", RxLogLevel.WARNING)),
            logger.snapshot(),
        )
    }

    @Test
    fun aRequestThatCannotBeKeptLeavesNoEarlierOneBehind() {
        val key = TestKey()
        store(key).write("example-shop", KEPT)
        // Now no key works, not even a new one.
        val broken = TestKey(gone = listOf(invalidated(), invalidated(), invalidated()))
        store(broken).write("example-shop", KeptRequest("tracking-token-0002", null))
        assertNull("the earlier request is not shown as this one", store(key).read("example-shop"))
        assertFalse(preferences().contains(trackingTokenEntry("example-shop")))
        assertEquals(RxLogEvent("storefront_tracking_token_not_saved", RxLogLevel.WARNING), logger.snapshot().last())
        logger.snapshot().forEach { assertTrue("no details: $it", it.attributes.isEmpty()) }
    }

    @Test
    fun removeForgetsTheRequestOfThatStorefrontOnly() {
        val store = store()
        store.write("example-shop", KEPT)
        store.write("other-shop", KeptRequest("tracking-token-0002", null))
        store.remove("example-shop")
        assertNull(store().read("example-shop"))
        assertFalse(preferences().contains(checkoutUrlEntry("example-shop")))
        assertEquals("tracking-token-0002", store().read("other-shop")?.trackingToken)
    }

    @Test
    fun theCipherOpensWhatItSealedOnlyWithTheSameAssociatedData() {
        val cipher = AesGcmCipher(key)
        val value = "tracking-token-0001".encodeToByteArray()
        val (sealed, other) = cipher.seal(listOf(value to "a".encodeToByteArray(), value to "b".encodeToByteArray()))
        assertArrayEquals(value, cipher.open(sealed, "a".encodeToByteArray()))
        assertArrayEquals(value, cipher.open(other, "b".encodeToByteArray()))
        assertThrows(AEADBadTagException::class.java) { cipher.open(sealed, "b".encodeToByteArray()) }
        val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertThrows(AEADBadTagException::class.java) { cipher.open(tampered, "a".encodeToByteArray()) }
        assertThrows("too short to hold a nonce", AEADBadTagException::class.java) { cipher.open(ByteArray(12), "a".encodeToByteArray()) }
        assertEquals("a value that does not open leaves the key alone", 0, key.resets)
        val again = cipher.seal(listOf(value to "a".encodeToByteArray())).single()
        assertFalse("each seal has its own nonce", sealed.contentEquals(again))
    }

    private fun created(server: MockWebServer) = server.enqueue(
        MockResponse.Builder()
            .code(201)
            .setHeader("Content-Type", "application/json")
            .body("""{"status":"awaiting_payment","checkout_url":"https://payments.example.com/checkout/0001","tracking_token":"tracking-token-0001"}""")
            .build(),
    )

    private fun client(server: MockWebServer, io: CoroutineContext = Dispatchers.Unconfined) = StorefrontClient(
        RxHttpClient(server.url("/").toString(), null),
        RxStorefrontAddress("example-shop", "storefront-key-0001"),
        store(),
        io = io,
    )

    private val request = StorefrontRequest(
        verificationToken = "verification-token-0001",
        questionnaireAnswers = buildJsonObject { put("height_cm", 172) },
        pharmacyEmail = "pharmacy@example.org",
        deliveryAddress = StorefrontAddress("Example", "Patient", "street-placeholder", "1", "00000", "city-placeholder", "DE"),
    )

    @Test
    fun theSubmittedRequestsTokenAndPageAreThereAfterARelaunch() = runBlocking {
        MockWebServer().use { server ->
            created(server)
            server.start()
            client(server).submitRequest(request)
            assertEquals("tracking-token-0001", client(server).savedTrackingToken())
            assertEquals(KEPT, client(server).keptRequest())
            client(server).dropCheckoutUrl()
            assertEquals(KeptRequest("tracking-token-0001", null), client(server).keptRequest())
            client(server).forgetTrackingToken()
            assertNull(client(server).savedTrackingToken())
            assertNull(client(server).keptRequest())
        }
    }

    @Test
    fun aCallerCancelledOnceTheRequestExistsStillKeepsIt() = runBlocking {
        MockWebServer().use { server ->
            created(server)
            server.start()
            lateinit var caller: Job
            // The caller is cancelled just as the request is about to be kept.
            val cancelling = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    caller.cancel()
                    block.run()
                }
            }
            caller = launch { client(server, cancelling).submitRequest(request) }
            caller.join()
            assertTrue(caller.isCancelled)
            assertEquals(KEPT, store().read("example-shop"))
        }
    }
}
