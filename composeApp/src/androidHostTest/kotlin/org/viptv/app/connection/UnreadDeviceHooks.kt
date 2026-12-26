package org.viptv.app.connection

import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.TestPlan
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin

class UnreadDeviceListener : TestExecutionListener {
    override fun testPlanExecutionStarted(testPlan: TestPlan) = leaveDeviceUnread()
}

// Every Robolectric sandbox loads its own copy of the app's top-level state.
class UnreadDevicePlugin : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() = leaveDeviceUnread()
}
