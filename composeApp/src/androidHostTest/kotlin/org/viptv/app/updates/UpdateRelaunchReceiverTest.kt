package org.viptv.app.updates

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Looper
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UpdateRelaunchReceiverTest {
    private val application = RuntimeEnvironment.getApplication()
    private val notifications get() = shadowOf(application.getSystemService(NotificationManager::class.java)).allNotifications

    @Before fun notOpenedYet() { UpdateRelaunchReceiver.appOpened = false }

    private fun idle(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    @Test fun theReplacedAppIsReopenedWithTheNewVersion() {
        UpdateRelaunchReceiver().onReceive(application, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertNull(shadowOf(application).nextStartedActivity, "The installer's status callback gets the first try")
        idle(UpdateRelaunchReceiver.REOPEN_AFTER_MILLIS)
        val launched = assertNotNull(shadowOf(application).nextStartedActivity, "VIPTV is not reopened after the update")
        assertEquals(UpdateRelaunchReceiver.MAIN_ACTIVITY, launched.component?.className)
        assertEquals(Intent.ACTION_MAIN, launched.action)
        assertTrue(launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0, "Started from a broadcast receiver")
        assertTrue(launched.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0, "No stale page is restored")
        assertNotNull(launched.getStringExtra(UpdateRelaunchReceiver.EXTRA_UPDATED_TO), "MainActivity confirms this version")
    }

    @Test fun whereAndroidRefusesToReopenItANotificationOpensIt() {
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        UpdateRelaunchReceiver().onReceive(application, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        idle(UpdateRelaunchReceiver.REOPEN_AFTER_MILLIS + UpdateRelaunchReceiver.NOTIFY_AFTER_MILLIS)
        val notification = notifications.single()
        assertEquals("VIPTV updated", notification.extras.getString("android.title"))
        assertTrue(notification.extras.getString("android.text").orEmpty().startsWith("Tap to open VIPTV"))
        val open = shadowOf(notification.contentIntent).savedIntent
        assertEquals(UpdateRelaunchReceiver.MAIN_ACTIVITY, open.component?.className)
        assertNotNull(open.getStringExtra(UpdateRelaunchReceiver.EXTRA_UPDATED_TO))
        UpdateRelaunchReceiver.opened(application)
        assertTrue(notifications.isEmpty(), "Opening the app clears it")
    }

    @Test fun theInstallerStatusOpensTheNewBuildAndPassesTheStatusOn() {
        val status = Intent(application, UpdateStatusActivity::class.java).putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
        val activity = Robolectric.buildActivity(UpdateStatusActivity::class.java, status).create().get()
        assertTrue(activity.isFinishing)
        assertEquals(installStatusAction(application), shadowOf(application).broadcastIntents.last().action)
        val launched = assertNotNull(shadowOf(application).nextStartedActivity)
        assertEquals(UpdateRelaunchReceiver.MAIN_ACTIVITY, launched.component?.className)
    }

    @Test fun otherBroadcastsDoNothing() {
        for (action in listOf(Intent.ACTION_PACKAGE_REPLACED, Intent.ACTION_BOOT_COMPLETED, null)) {
            UpdateRelaunchReceiver().onReceive(application, Intent(action).setPackage(application.packageName))
            idle(10_000)
            assertNull(shadowOf(application).nextStartedActivity, "$action must not reopen the app")
        }
    }
}
