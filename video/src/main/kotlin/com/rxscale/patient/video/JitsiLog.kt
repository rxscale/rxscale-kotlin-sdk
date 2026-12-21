package com.rxscale.patient.video

import android.content.Context
import androidx.startup.Initializer
import org.jitsi.meet.sdk.log.JitsiMeetBaseLogHandler
import org.jitsi.meet.sdk.log.JitsiMeetDefaultLogHandler
import org.jitsi.meet.sdk.log.JitsiMeetLogger
import timber.log.Timber

private val installLock = Any()

/**
 * Keeps the Jitsi Meet SDK's log lines out of the device log.
 *
 * Jitsi logs through Timber. Its logger plants a handler that writes its lines, which can include
 * details of the call, to the device log in release builds too; this replaces that handler with
 * one that writes nothing. It can be called any number of times, from any thread.
 */
internal fun installJitsiLogFilter() {
    synchronized(installLock) {
        // Loading JitsiMeetLogger plants its default handler, so it is uprooted after this call.
        JitsiMeetLogger.addHandler(SilentJitsiLog)
        for (tree in Timber.forest()) {
            if (tree is JitsiMeetDefaultLogHandler) {
                Timber.uproot(tree)
            }
        }
    }
}

/** Jitsi's log handler type, writing nothing. */
private object SilentJitsiLog : JitsiMeetBaseLogHandler() {
    override fun isLoggable(tag: String?, priority: Int): Boolean = false

    override fun doLog(priority: Int, tag: String, msg: String) = Unit

    override fun getDefaultTag(): String = "JitsiMeetSDK"
}

/**
 * Installs the log filter when the app starts. A process that the system recreates with the call
 * on top joins it again before any screen of the app runs.
 */
internal class JitsiLogInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        installJitsiLogFilter()
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
