package com.rxscale.patient.storefront

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import com.rxscale.patient.core.RxLogEvent
import com.rxscale.patient.core.RxLogLevel
import com.rxscale.patient.core.RxLogger
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The request a storefront keeps for the patient: its tracking token and, while it may still await
 * payment, the payment page that the request's answer named.
 */
internal data class KeptRequest(val trackingToken: String, val checkoutUrl: String?) {
    override fun toString(): String = "KeptRequest(trackingToken=<redacted>, checkoutUrl=${if (checkoutUrl == null) "null" else "<redacted>"})"
}

/** Keeps one request per storefront, by its slug. */
internal interface TrackingTokenStore {
    fun read(slug: String): KeptRequest?

    /** Replaces the storefront's kept request; when it cannot be kept, none is. */
    fun write(slug: String, request: KeptRequest)

    /** Forgets the payment page and keeps the tracking token. */
    fun dropCheckout(slug: String)

    fun remove(slug: String)
}

/** The key that seals the stored values. It outlives the app's process. */
internal interface TokenKey {
    /** The key; created when there is none. */
    fun get(): SecretKey

    /** Deletes the key, so that the next [get] creates a new one. */
    fun reset()
}

/** Seals and opens stored values; the associated data binds each to where it is stored. */
internal interface TokenCipher {
    /** Seals each value (its plaintext and associated data) with one and the same key: all or none. */
    fun seal(values: List<Pair<ByteArray, ByteArray>>): List<ByteArray>

    /**
     * @throws AEADBadTagException when [sealed] was not sealed with this key and [associatedData]: it
     *   can never be opened. Any other exception means the key cannot be used now.
     */
    fun open(sealed: ByteArray, associatedData: ByteArray): ByteArray
}

/**
 * AES-GCM with [key]: a sealed value is the 12-byte nonce the cipher chose, then the ciphertext with
 * its 128-bit tag.
 *
 * Sealing fetches the key once for all the values. When the key is gone for good (the Keystore
 * invalidated it, or cannot recover it after an OS update: [isKeyGone]), the key is deleted and all
 * the values are sealed again with a new one, so that they never end up under two keys. Any other
 * failure is thrown and the key stays: deleting it would make every storefront's kept request
 * unreadable for a Keystore that fails for a moment. Opening never deletes the key either.
 */
internal class AesGcmCipher(private val key: TokenKey) : TokenCipher {
    override fun seal(values: List<Pair<ByteArray, ByteArray>>): List<ByteArray> = try {
        sealAll(key.get(), values)
    }
    // The Keystore fails in more ways than GeneralSecurityException (ProviderException, say).
    catch (error: Exception) {
        if (!isKeyGone(error)) {
            throw error
        }
        key.reset()
        sealAll(key.get(), values)
    }

    override fun open(sealed: ByteArray, associatedData: ByteArray): ByteArray {
        if (sealed.size <= NONCE_BYTES) {
            throw AEADBadTagException("Sealed value too short")
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key.get(), GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_BYTES))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
    }

    private fun sealAll(secretKey: SecretKey, values: List<Pair<ByteArray, ByteArray>>): List<ByteArray> =
        values.map { (plaintext, associatedData) -> sealWith(secretKey, plaintext, associatedData) }

    private fun sealWith(secretKey: SecretKey, plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // The key chooses the nonce: the Android Keystore refuses one from the caller.
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        cipher.updateAAD(associatedData)
        val ciphertext = cipher.doFinal(plaintext)
        val nonce = cipher.iv
        if (nonce.size != NONCE_BYTES) {
            throw GeneralSecurityException("Unexpected nonce length")
        }
        return nonce + ciphertext
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}

/**
 * Whether [error] says the Keystore's key can never be used again: invalidated (the lock screen was
 * removed, new biometrics enrolled) or unrecoverable. Some providers wrap it, so causes count too.
 */
internal fun isKeyGone(error: Throwable): Boolean =
    generateSequence(error) { it.cause.takeIf { cause -> cause !== it } }
        .take(MAX_CAUSES)
        .any { it is KeyPermanentlyInvalidatedException || it is UnrecoverableKeyException }

/** More causes than this are not looked at. */
private const val MAX_CAUSES = 8

/**
 * Kept requests in app-private [preferences]: the tracking token and the payment page each under its
 * own entry, each sealed by [cipher] and bound to its kind and its storefront's slug, so that a value
 * copied to another entry does not open. Writes reach the file before they return.
 *
 * A value that can never be opened (not base64, or sealed by a key that is gone: the app's data
 * restored onto another device, say) reads as none and is dropped; a token takes its page with it.
 * A key that cannot be used now reads as none and drops nothing, so the next read may work; it is
 * logged with the class of its error only. A request that cannot be kept removes the one before, so
 * that the earlier request is never shown as this one. Failures are logged without values or
 * storefront slugs and never thrown: the request goes on without being kept.
 */
internal class SealedTrackingTokenStore(
    private val preferences: SharedPreferences,
    private val cipher: TokenCipher,
    private val logger: RxLogger?,
) : TrackingTokenStore {
    override fun read(slug: String): KeptRequest? = synchronized(this) {
        val token = preferences.getString(trackingTokenEntry(slug), null)
        if (token == null) {
            if (preferences.contains(checkoutUrlEntry(slug))) {
                preferences.edit(commit = true) { remove(checkoutUrlEntry(slug)) }
            }
            return null
        }
        val trackingToken = when (val opened = open(token, tokenData(slug))) {
            is Opened.Value -> opened.text
            Opened.Gone -> {
                removeBoth(slug)
                log(UNREADABLE)
                return null
            }
            is Opened.NotNow -> {
                logUnavailable(opened.error)
                return null
            }
        }
        val checkoutUrl = preferences.getString(checkoutUrlEntry(slug), null)?.let { stored ->
            when (val opened = open(stored, checkoutData(slug))) {
                is Opened.Value -> opened.text
                Opened.Gone -> {
                    preferences.edit(commit = true) { remove(checkoutUrlEntry(slug)) }
                    log(UNREADABLE)
                    null
                }
                is Opened.NotNow -> {
                    logUnavailable(opened.error)
                    null
                }
            }
        }
        KeptRequest(trackingToken, checkoutUrl)
    }

    override fun write(slug: String, request: KeptRequest): Unit = synchronized(this) {
        val sealed = try {
            val values = listOf(request.trackingToken to tokenData(slug)) + listOfNotNull(request.checkoutUrl?.let { it to checkoutData(slug) })
            val all = cipher.seal(values.map { (value, associatedData) -> value.encodeToByteArray() to associatedData }).map(Base64.getEncoder()::encodeToString)
            all[0] to all.getOrNull(1)
        }
        catch (_: Exception) {
            null
        }
        // Committed, not applied: the request must be on disk when its answer is handed on, and
        // commit's answer says whether it is (KTX's edit drops it).
        @SuppressLint("UseKtx")
        val saved = sealed != null && preferences.edit().run {
            putString(trackingTokenEntry(slug), sealed.first)
            if (sealed.second == null) remove(checkoutUrlEntry(slug)) else putString(checkoutUrlEntry(slug), sealed.second)
            commit()
        }
        if (!saved) {
            removeBoth(slug)
            log(NOT_SAVED)
        }
    }

    override fun dropCheckout(slug: String): Unit = synchronized(this) {
        preferences.edit(commit = true) { remove(checkoutUrlEntry(slug)) }
    }

    override fun remove(slug: String): Unit = synchronized(this) {
        removeBoth(slug)
    }

    private fun removeBoth(slug: String) {
        preferences.edit(commit = true) {
            remove(trackingTokenEntry(slug))
            remove(checkoutUrlEntry(slug))
        }
    }

    /** What opening a stored value gave: its text, a value that can never be opened, or a key that cannot be used now. */
    private sealed interface Opened {
        data class Value(val text: String) : Opened

        data object Gone : Opened

        data class NotNow(val error: Exception) : Opened
    }

    private fun open(stored: String, associatedData: ByteArray): Opened {
        val sealed = try {
            Base64.getDecoder().decode(stored)
        }
        catch (_: IllegalArgumentException) {
            // Not base64: not written here.
            return Opened.Gone
        }
        return try {
            Opened.Value(cipher.open(sealed, associatedData).decodeToString())
        }
        catch (_: AEADBadTagException) {
            Opened.Gone
        }
        // The Keystore fails in more ways than GeneralSecurityException (ProviderException, an
        // IOException while it loads): none of them may take the app down, or cost the value.
        catch (error: Exception) {
            Opened.NotNow(error)
        }
    }

    private fun tokenData(slug: String): ByteArray = "rxscale-storefront-tracking-token:$slug".encodeToByteArray()

    private fun checkoutData(slug: String): ByteArray = "rxscale-storefront-checkout-url:$slug".encodeToByteArray()

    private fun log(name: String) {
        logger?.log(RxLogEvent(name, RxLogLevel.WARNING))
    }

    /** A read the key could not do now: the error's class only, never its message, which may name the key. */
    private fun logUnavailable(error: Exception) {
        val errorClass = error.javaClass.simpleName.ifEmpty { error.javaClass.name }
        logger?.log(RxLogEvent(UNAVAILABLE, RxLogLevel.WARNING, mapOf("error" to errorClass)))
    }

    private companion object {
        const val NOT_SAVED = "storefront_tracking_token_not_saved"
        const val UNREADABLE = "storefront_tracking_token_unreadable"
        const val UNAVAILABLE = "storefront_tracking_token_unavailable"
    }
}

/** The app-private preferences file of the kept requests. */
internal const val TRACKING_TOKEN_PREFERENCES: String = "com.rxscale.patient.storefront.tracking_tokens"

/** The entry of [slug]'s tracking token. */
internal fun trackingTokenEntry(slug: String): String = "tracking_token:$slug"

/** The entry of [slug]'s payment page. */
internal fun checkoutUrlEntry(slug: String): String = "checkout_url:$slug"

/**
 * The kept requests of this app: app-private preferences, sealed with [key], by default an
 * AES-256-GCM key that the Android Keystore creates on first use and never lets out of the device.
 */
internal fun keystoreTrackingTokens(context: Context, logger: RxLogger?, key: TokenKey = KeystoreKey): TrackingTokenStore =
    SealedTrackingTokenStore(
        preferences = context.getSharedPreferences(TRACKING_TOKEN_PREFERENCES, Context.MODE_PRIVATE),
        cipher = AesGcmCipher(key),
        logger = logger,
    )

/** The Keystore's key of the kept requests. */
internal object KeystoreKey : TokenKey {
    private const val ALIAS = "com.rxscale.patient.storefront.tracking_tokens"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private val lock = Any()

    override fun get(): SecretKey = synchronized(lock) {
        (keyStore().getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    override fun reset(): Unit = synchronized(lock) {
        keyStore().deleteEntry(ALIAS)
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
}
