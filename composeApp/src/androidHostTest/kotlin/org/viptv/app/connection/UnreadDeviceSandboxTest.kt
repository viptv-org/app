package org.viptv.app.connection

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnreadDeviceSandboxTest {
    @Test fun noRobolectricTestWaitsForTheDevicesCodecs() = UnreadDeviceTest().noTestWaitsForTheDevicesCodecs()
}
