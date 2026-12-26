package org.viptv.app.connection

internal val unreadDevice = DeviceCapability()

internal fun leaveDeviceUnread() {
    probed = unreadDevice
}
