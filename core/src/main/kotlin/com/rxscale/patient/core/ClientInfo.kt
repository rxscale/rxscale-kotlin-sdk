package com.rxscale.patient.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.util.Locale

/** What the SDK tells the server about the app and the device. */
internal interface ClientInfo {
    val appId: String
    val appVersion: String
    val osVersion: String
    val languageTag: String
}

internal class AndroidClientInfo(context: Context) : ClientInfo {
    override val appId: String = context.packageName
    override val appVersion: String = context.versionName() ?: "unknown"
    override val osVersion: String get() = Build.VERSION.RELEASE ?: "unknown"
    override val languageTag: String get() = Locale.getDefault().toLanguageTag()
}

/** The app details of an [RxHttpClient] built without an [RxScale]: there is no app to name. */
internal object UnknownClientInfo : ClientInfo {
    override val appId: String = "unknown"
    override val appVersion: String = "unknown"
    override val osVersion: String = "unknown"
    override val languageTag: String get() = Locale.getDefault().toLanguageTag()
}

private fun Context.versionName(): String? = try {
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
    }
    else {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0)
    }
    info.versionName
}
catch (_: PackageManager.NameNotFoundException) {
    null
}

/** `X-RxScale-SDK`, e.g. `android/0.1.0`. */
internal fun sdkHeader(sdkVersion: String): String = "android/${sdkVersion.headerSafe()}"

/** `RxScaleSDK/0.1.0 (android 14; com.example.app/2.3.0)`. */
internal fun userAgent(sdkVersion: String, info: ClientInfo): String =
    "RxScaleSDK/$sdkVersion (android ${info.osVersion}; ${info.appId}/${info.appVersion})".headerSafe()

/** HTTP header values must be printable ASCII; anything else becomes `?`. */
internal fun String.headerSafe(): String = map { if (it in ' '..'~') it else '?' }.joinToString("")
