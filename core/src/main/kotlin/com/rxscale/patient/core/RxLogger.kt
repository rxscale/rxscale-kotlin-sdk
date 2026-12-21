package com.rxscale.patient.core

/** Receives the SDK's events, for example to forward them to your logging. */
public fun interface RxLogger {
    public fun log(event: RxLogEvent)
}

/**
 * One SDK event: a [name] such as `http_retry`, and [attributes] such as the HTTP method and
 * status. Events never carry request or response bodies, tokens, names or answers.
 */
public data class RxLogEvent(
    public val name: String,
    public val level: RxLogLevel,
    public val attributes: Map<String, String> = emptyMap(),
)

public enum class RxLogLevel { DEBUG, INFO, WARNING, ERROR }
