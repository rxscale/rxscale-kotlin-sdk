package com.rxscale.patient.core

/**
 * Marks declarations that the RxScale SDK modules use among themselves.
 *
 * They are not part of the supported API: they can change or disappear in any release, also in
 * a patch release. Do not use them in an app.
 */
@RequiresOptIn(
    message = "Internal API of the RxScale SDK. It can change in any release; do not use it in an app.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.TYPEALIAS,
)
public annotation class RxScaleInternalApi
