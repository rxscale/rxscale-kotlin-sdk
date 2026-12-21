package com.rxscale.patient.video

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.startup.InitializationProvider
import org.jitsi.meet.sdk.log.JitsiMeetBaseLogHandler
import org.jitsi.meet.sdk.log.JitsiMeetDefaultLogHandler
import org.jitsi.meet.sdk.log.JitsiMeetLogger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowLog
import timber.log.Timber
import kotlin.concurrent.thread

/**
 * Jitsi logs through Timber. Its logger plants `JitsiMeetDefaultLogHandler`, which writes its
 * lines, which can include details of the call, to the device log with `android.util.Log`, in
 * release builds too.
 */
@RunWith(RobolectricTestRunner::class)
class JitsiLogTest {
    private val line = jitsiJoinLogLine(joinPayload().token)

    @Before
    fun jitsiAsInAFreshProcess() {
        Timber.uprootAll()
        JitsiMeetLogger.addHandler(JitsiMeetDefaultLogHandler())
        ShadowLog.clear()
    }

    @After
    fun uprootEverything() {
        Timber.uprootAll()
    }

    private fun defaultHandlers() = Timber.forest().count { it is JitsiMeetDefaultLogHandler }

    @Test
    fun withoutTheFilterJitsiWritesItsLinesToTheDeviceLog() {
        JitsiMeetLogger.i(line)

        assertTrue("the scenario is real: ${deviceLog()}", joinTokenClaims(NOW.plusSeconds(3600)) in deviceLog())
    }

    @Test
    fun noJitsiLineReachesTheDeviceLogOnceTheFilterIsInstalled() {
        installJitsiLogFilter()

        assertEquals("Jitsi's default handler is uprooted", 0, defaultHandlers())
        JitsiMeetLogger.v(line)
        JitsiMeetLogger.d(line)
        JitsiMeetLogger.i(line)
        JitsiMeetLogger.w(line)
        JitsiMeetLogger.e(line)
        JitsiMeetLogger.e(IllegalStateException(line), line)
        assertEquals(emptyList<String>(), patientDataIn(deviceLog()))
    }

    @Test
    fun installingAgainFromManyThreadsLeavesOneSilentHandler() {
        val threads = List(8) { thread { repeat(50) { installJitsiLogFilter() } } }
        threads.forEach { it.join() }
        installJitsiLogFilter()

        val jitsiHandlers = Timber.forest().filterIsInstance<JitsiMeetBaseLogHandler>()
        assertEquals(1, jitsiHandlers.size)
        assertFalse(jitsiHandlers.single() is JitsiMeetDefaultLogHandler)
    }

    /**
     * What the README tells apps: Timber's trees are shared, so the trees the app plants still
     * receive Jitsi's lines. A `DebugTree` tags them with the logger's class name.
     */
    @Test
    fun theAppsOwnTimberTreesStillReceiveJitsisLines() {
        val received = mutableListOf<Pair<String?, String>>()
        Timber.plant(object : Timber.DebugTree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                received += tag to message
            }
        })
        installJitsiLogFilter()

        JitsiMeetLogger.i(line)
        assertEquals(listOf("JitsiMeetLogger" to line), received)
    }

    /**
     * A process that is recreated with Jitsi's call activity on top joins the call again before
     * any screen of the app runs, so the filter is also installed at app start.
     */
    @Test
    fun appStartInstallsTheFilter() {
        val app = RuntimeEnvironment.getApplication()
        val provider = app.packageManager.getProviderInfo(
            ComponentName(app, InitializationProvider::class.java),
            PackageManager.GET_META_DATA,
        )
        assertEquals("androidx.startup", provider.metaData?.getString(JitsiLogInitializer::class.java.name))

        JitsiLogInitializer().create(app)
        assertEquals(0, defaultHandlers())
    }
}
