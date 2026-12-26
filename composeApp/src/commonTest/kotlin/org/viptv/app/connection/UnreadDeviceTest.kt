package org.viptv.app.connection

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class UnreadDeviceTest {
    @Test fun noTestWaitsForTheDevicesCodecs() = runTest {
        val answer = async { deviceCapability() }
        runCurrent()
        assertTrue(answer.isCompleted, "call leaveDeviceUnread() before this test runtime's first test")
        assertSame(unreadDevice, answer.await(), "a test replaced the shared answer with the real device's codecs")
    }
}
