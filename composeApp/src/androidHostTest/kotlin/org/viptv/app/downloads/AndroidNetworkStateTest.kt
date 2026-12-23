package org.viptv.app.downloads

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class AndroidNetworkStateTest {
    private val application = RuntimeEnvironment.getApplication()
    private val connectivity = application.getSystemService(ConnectivityManager::class.java)

    @Test fun aProcessStartedForAJobGetsTheNetworkFromTheCallbacks() {
        shadowOf(application).grantPermissions(android.Manifest.permission.ACCESS_NETWORK_STATE)
        val network = connectivity.activeNetwork!!
        shadowOf(connectivity).setDefaultNetworkActive(false)
        assertNull(connectivity.activeNetwork)
        val state = AndroidNetworkState(application)
        assertEquals(DownloadNetwork.None, state.kind.value)
        val wifi = ShadowNetworkCapabilities.newInstance()
        listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_VALIDATED, NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            .forEach { shadowOf(wifi).addCapability(it) }
        shadowOf(connectivity).networkCallbacks.toList().forEach { it.onCapabilitiesChanged(network, wifi) }
        assertEquals(DownloadNetwork.Unmetered, state.kind.value)
        assertTrue(state.validated.value)
        shadowOf(connectivity).networkCallbacks.toList().forEach { it.onLost(network) }
        assertEquals(DownloadNetwork.None, state.kind.value)
    }
}
