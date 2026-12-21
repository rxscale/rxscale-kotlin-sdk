package com.rxscale.patient.core

import okhttp3.HttpUrl.Companion.toHttpUrl

/** The RxScale API the SDK talks to. */
public sealed class RxEnvironment {
    /** Base URL of the API, without a trailing slash. */
    public abstract val baseUrl: String

    /** The RxScale production API. */
    public data object Production : RxEnvironment() {
        override val baseUrl: String = "https://api.rxscale.com"
    }

    private class Custom(override val baseUrl: String) : RxEnvironment() {
        override fun equals(other: Any?): Boolean = other is Custom && other.baseUrl == baseUrl

        override fun hashCode(): Int = baseUrl.hashCode()

        override fun toString(): String = "RxEnvironment.custom($baseUrl)"
    }

    /** @suppress */
    public companion object {
        /**
         * An environment at [url], an `http` or `https` URL.
         *
         * @suppress
         */
        @RxScaleInternalApi
        public fun custom(url: String): RxEnvironment {
            val parsed = url.toHttpUrl()
            return Custom(parsed.toString().trimEnd('/'))
        }
    }
}
