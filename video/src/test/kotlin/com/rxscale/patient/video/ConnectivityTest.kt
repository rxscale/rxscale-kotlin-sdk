package com.rxscale.patient.video

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
class ConnectivityTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    private fun activeNetworkHas(vararg capabilities: Int) {
        val network = checkNotNull(connectivity.activeNetwork) { "Robolectric starts with an active network" }
        val networkCapabilities = ShadowNetworkCapabilities.newInstance()
        for (capability in capabilities) {
            shadowOf(networkCapabilities).addCapability(capability)
        }
        shadowOf(connectivity).setNetworkCapabilities(network, networkCapabilities)
    }

    @Test
    fun networkThatReachesTheInternetIsOnline() {
        activeNetworkHas(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        assertTrue(isOnline(context))
    }

    @Test
    fun networkWithoutInternetIsOffline() {
        activeNetworkHas()
        assertFalse(isOnline(context))
    }

    @Test
    fun noNetworkIsOffline() {
        shadowOf(connectivity).setDefaultNetworkActive(false)
        shadowOf(connectivity).setActiveNetworkInfo(null)
        assertFalse(isOnline(context))
    }
}
