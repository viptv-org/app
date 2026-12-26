package org.viptv.app.downloads

import android.app.ActivityManager
import android.app.Activity
import android.app.Application
import android.app.ApplicationExitInfo
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Looper
import android.os.PersistableBundle
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager
import org.robolectric.shadows.ShadowJobService
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowProcess
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 33, 34, 36], application = DownloadTestApplication::class, shadows = [ShadowDownloadJobService::class])
class DownloadHostingTest {
    private val application = RuntimeEnvironment.getApplication() as DownloadTestApplication
    private val scheduler = application.getSystemService(JobScheduler::class.java)
    private val connectivity = application.getSystemService(ConnectivityManager::class.java)
    private val manager = application.getSystemService(NotificationManager::class.java)
    private val userVisibleJobs = Build.VERSION.SDK_INT >= 34
    private val mainScopes = mutableListOf<CoroutineScope>()
    private val queues = mutableListOf<DownloadQueueFixture>()
    private lateinit var queue: DownloadQueueFixture

    @Before fun connected() {
        shadowOf(application).grantPermissions(android.Manifest.permission.ACCESS_NETWORK_STATE, android.Manifest.permission.POST_NOTIFICATIONS)
        ShadowDownloadJobService.notification = null
        ShadowProcess.setPid(4242)
        network(DownloadNetwork.Unmetered)
        process()
    }

    @After fun close() { mainScopes.forEach { it.cancel() }; queues.forEach { it.close() } }

    private fun process(files: MemoryFiles = MemoryFiles(), appRunning: Boolean = true, kind: DownloadNetwork = DownloadNetwork.Unmetered) {
        queue = DownloadQueueFixture(files = files, kind = kind).also(queues::add)
        if (!appRunning) queue.engine.resolver = null
        AndroidDownloads.attach(application, queue.engine, CoroutineScope(SupervisorJob() + Dispatchers.Main).also(mainScopes::add))
        idle()
    }

    private fun processDies(reason: Int, description: String? = null, updated: Boolean = false, appRunning: Boolean = true,
        kind: DownloadNetwork = DownloadNetwork.Unmetered) {
        val files = queue.files
        close()
        if (Build.VERSION.SDK_INT >= 30) shadowOf(application.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName(application.packageName).setPid(Process.myPid())
                .setReason(reason).setDescription(description).build())
        if (updated) shadowOf(application.packageManager).getInternalMutablePackageInfo(application.packageName).lastUpdateTime += 1_000
        process(files, appRunning, kind)
    }

    private fun network(kind: DownloadNetwork, validated: Boolean = true) {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (kind != DownloadNetwork.None) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (kind != DownloadNetwork.None && validated) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (kind == DownloadNetwork.Unmetered) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, capabilities)
        if (::queue.isInitialized) { queue.validated.value = validated && kind != DownloadNetwork.None; queue.network.value = kind }
    }

    private fun idle(millis: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (true) {
            idle()
            if (condition()) return
            if (System.nanoTime() > end) fail("$what did not happen")
            Thread.sleep(5)
        }
    }

    private fun holds(what: String, condition: () -> Boolean) = repeat(20) { idle(); assertTrue(condition(), what); Thread.sleep(5) }

    private fun openApp() { Robolectric.buildActivity(Activity::class.java).setup(); idle() }

    private fun job(id: Int): JobInfo? = scheduler.getPendingJob(id)
    private fun isUserInitiated(id: Int) = userVisibleJobs && job(id)?.isUserInitiated == true
    private fun capable(id: Int, capability: Int) = job(id)?.requiredNetwork?.hasCapability(capability) == true

    private fun startedService(): Intent? = shadowOf(application).nextStartedService
        ?.also { assertEquals(ComponentName(application, DownloadService::class.java), it.component) }

    private fun parameters(id: Int): JobParameters = Shadow.newInstanceOf(JobParameters::class.java).also {
        ReflectionHelpers.setField(it, "jobId", id)
        ReflectionHelpers.setField(it, "extras", job(id)?.extras ?: PersistableBundle())
    }

    private fun jobService(): DownloadJobService = Robolectric.buildService(DownloadJobService::class.java).create().get()

    private inner class HostedJob(val id: Int, parameters: JobParameters = parameters(id), val service: DownloadJobService = jobService()) {
        private val params = parameters
        val accepted = service.onStartJob(params)
        val finished get() = shadowOf(service).isJobFinished
        fun stop(reason: Int): Boolean {
            if (Build.VERSION.SDK_INT >= 31) ReflectionHelpers.setField(params, "mStopReason", reason)
            return service.onStopJob(params).also { if (!it) scheduler.cancel(id); idle() }
        }
    }

    private fun startService(): ServiceController<DownloadService> =
        Robolectric.buildService(DownloadService::class.java).create().startCommand(0, 1)

    private inner class Host {
        val service = if (userVisibleJobs) null else { assertNotNull(startedService(), "no foreground service started"); startService() }
        val job = if (userVisibleJobs) { assertNotNull(job(DownloadJobs.TRANSFER), "no transfer job"); HostedJob(DownloadJobs.TRANSFER) } else null
        val ended get() = service?.let { shadowOf(it.get()).isStoppedBySelf } ?: job!!.finished
    }

    private fun shown(): Notification? =
        if (userVisibleJobs) ShadowDownloadJobService.notification else shadowOf(manager).getNotification(DownloadNotifications.ID)

    private fun download(episode: Int = 1, smart: Boolean = false): String = queue.add(episode, smart).also { idle() }
    private fun awaitTransfer(id: String) = await("the transfer") { queue.bytes(id) == DownloadQueueFixture.STALLED_AFTER }
    private fun noJobs() = scheduler.allPendingJobs.isEmpty()

    @Config(sdk = [26, 33]) @Test fun belowApi34AForegroundServiceHostsTheQueue() {
        val id = download()
        assertNotNull(startedService(), "no foreground service started")
        assertTrue(noJobs())
        val service = startService()
        assertEquals(DownloadNotifications.ID, shadowOf(service.get()).lastForegroundNotificationId)
        awaitTransfer(id)
    }

    @Config(sdk = [34, 36]) @Test fun fromApi34AUserInitiatedJobHostsTheQueue() {
        val id = download()
        assertNull(startedService())
        assertTrue(isUserInitiated(DownloadJobs.TRANSFER))
        assertTrue(capable(DownloadJobs.TRANSFER, NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertTrue(capable(DownloadJobs.TRANSFER, NetworkCapabilities.NET_CAPABILITY_NOT_METERED), "Wi-Fi only")
        assertFalse(capable(DownloadJobs.TRANSFER, NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        assertNull(job(DownloadJobs.BACKGROUND))
        assertTrue(HostedJob(DownloadJobs.TRANSFER).accepted)
        awaitTransfer(id)
    }

    @Config(sdk = [33]) @Test fun aDownloadDueInTheBackgroundRunsInAScheduledJobBelowApi34() {
        application.refuseServices = true
        val id = download()
        assertNotNull(job(DownloadJobs.BACKGROUND), "nothing continues the queue")
        val job = HostedJob(DownloadJobs.BACKGROUND)
        awaitTransfer(id)
        application.refuseServices = false
        openApp()
        val service = Host().service!!
        assertTrue(job.finished, "the job must end when the service takes over")
        holds("one transfer goes on") { queue.state(id) == DownloadState.Downloading && queue.ranges.size == 1 }
        assertNotNull(shown())
        assertFalse(shadowOf(service.get()).isStoppedBySelf)
    }

    @Config(sdk = [33]) @Test fun aRestartedServiceThatMayNotBeForegroundLeavesTheQueueToAScheduledJob() {
        val id = download()
        val service = Robolectric.buildService(DownloadService::class.java).create()
        shadowOf(service.get()).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("background"))
        application.refuseServices = true
        service.startCommand(0, 1)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertNotNull(job(DownloadJobs.BACKGROUND))
        assertEquals(DownloadState.Queued, queue.state(id))
        HostedJob(DownloadJobs.BACKGROUND)
        awaitTransfer(id)
    }

    @Config(sdk = [34, 36]) @Test fun aDownloadDueInTheBackgroundRunsInAScheduledJobFromApi34() {
        shadowOf(scheduler).failOnJob(DownloadJobs.TRANSFER)
        val id = download()
        assertNull(startedService())
        assertNull(job(DownloadJobs.TRANSFER))
        assertFalse(assertNotNull(job(DownloadJobs.BACKGROUND)).isUserInitiated)
        HostedJob(DownloadJobs.BACKGROUND)
        awaitTransfer(id)
    }

    @Config(sdk = [34, 36]) @Test fun automaticDownloadsAreNoUserInitiatedJobUntilTheUserAddsOne() {
        val automatic = download(1, smart = true)
        assertNull(job(DownloadJobs.TRANSFER))
        assertFalse(assertNotNull(job(DownloadJobs.BACKGROUND)).isUserInitiated)
        val background = HostedJob(DownloadJobs.BACKGROUND)
        awaitTransfer(automatic)
        download(2)
        assertTrue(isUserInitiated(DownloadJobs.TRANSFER))
        val transfer = HostedJob(DownloadJobs.TRANSFER)
        assertTrue(background.finished, "the first job must end when the next one takes over")
        assertFalse(transfer.finished)
        holds("one transfer goes on") { queue.state(automatic) == DownloadState.Downloading && queue.ranges.size == 1 }
        assertFalse(background.stop(JobParameters.STOP_REASON_CANCELLED_BY_APP), "a host that was replaced must not stop the queue")
        holds("one transfer goes on") { queue.state(automatic) == DownloadState.Downloading && queue.ranges.size == 1 }
    }

    @Config(sdk = [34, 36]) @Test fun aJobStoppedByTheSystemContinuesFromItsBytes() {
        val id = download()
        val job = HostedJob(DownloadJobs.TRANSFER)
        awaitTransfer(id)
        assertTrue(job.stop(JobParameters.STOP_REASON_TIMEOUT), "the job must be run again")
        assertEquals(DownloadState.Queued, queue.state(id))
        assertEquals(DownloadQueueFixture.STALLED_AFTER, queue.bytes(id))
        assertNotNull(job(DownloadJobs.TRANSFER))
        assertNull(job(DownloadJobs.BACKGROUND))
        queue.stall = false
        val next = HostedJob(DownloadJobs.TRANSFER)
        await("completion") { queue.state(id) == DownloadState.Completed }
        assertEquals(listOf("start", "bytes=${DownloadQueueFixture.STALLED_AFTER - 64 * 1024}-"), queue.ranges.snapshot())
        await("the end of the job") { idle(6_000); next.finished }
    }

    @Config(sdk = [33, 34, 36]) @Test fun aJobScheduledAgainWhileItStartsKeepsItsNewRun() {
        application.refuseServices = true
        val id = download()
        val job = if (userVisibleJobs) DownloadJobs.TRANSFER else DownloadJobs.BACKGROUND
        val earlier = parameters(job)
        queue.engine.updateSettings(queue.engine.settings.value.copy(wifiOnly = false))
        await("a job for any network") { !capable(job, NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
        val first = HostedJob(job, earlier)
        val second = HostedJob(job, service = first.service)
        assertFalse(first.service.onStopJob(earlier))
        awaitTransfer(id)
        holds("the new run goes on") { queue.state(id) == DownloadState.Downloading && !second.service.onStopJob(earlier) }
    }

    @Config(sdk = [33]) @Test fun theJobThatStartsTheProcessIsNotScheduledAgain() {
        network(DownloadNetwork.None)
        download()
        await("a waiting job") { !noJobs() }
        queue.engine.flush()
        val scheduled = job(DownloadJobs.BACKGROUND)
        application.refuseServices = true
        shadowOf(connectivity).setDefaultNetworkActive(false)
        processDies(ApplicationExitInfo.REASON_LOW_MEMORY, appRunning = false, kind = DownloadNetwork.None)
        queue.engine.resolver = DownloadQueueFixture.resolver
        queue.validated.value = true
        queue.network.value = DownloadNetwork.Unmetered
        await("the network") { queue.engine.demand.value.phase == DownloadPhase.Ready }
        holds("the job is kept") { job(DownloadJobs.BACKGROUND) === scheduled }
    }

    @Config(sdk = [33]) @Test fun aForegroundServiceTimeoutContinuesFromItsBytesInAScheduledJob() {
        val id = download()
        val service = Host().service!!
        awaitTransfer(id)
        application.refuseServices = true
        service.get().onTimeout(1, 1)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertTrue(shadowOf(service.get()).isForegroundStopped)
        assertEquals(DownloadState.Queued, queue.state(id))
        assertEquals(DownloadQueueFixture.STALLED_AFTER, queue.bytes(id))
        idle()
        service.destroy()
        assertNotNull(job(DownloadJobs.BACKGROUND))
        queue.stall = false
        HostedJob(DownloadJobs.BACKGROUND)
        await("completion") { queue.state(id) == DownloadState.Completed }
        assertEquals("bytes=${DownloadQueueFixture.STALLED_AFTER - 64 * 1024}-", queue.ranges.last())
    }

    @Test fun aLostNetworkWaitsAndTheQueueContinuesWhenItIsBack() {
        val id = download()
        val host = Host()
        awaitTransfer(id)
        network(DownloadNetwork.None)
        if (userVisibleJobs) assertTrue(host.job!!.stop(JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY)) else await("the end of the service") { idle(6_000); host.ended }
        await("waiting") { queue.state(id) == DownloadState.WaitingForNetwork }
        val waiting = if (userVisibleJobs) DownloadJobs.TRANSFER else DownloadJobs.BACKGROUND
        assertEquals(listOf(waiting), scheduler.allPendingJobs.map { it.id })
        assertEquals(0, job(waiting)!!.minLatencyMillis)
        if (Build.VERSION.SDK_INT >= 28) assertTrue(capable(waiting, NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        else assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job(waiting)!!.networkType)
        queue.stall = false
        application.refuseServices = true
        network(DownloadNetwork.Unmetered)
        HostedJob(waiting)
        await("completion") { queue.state(id) == DownloadState.Completed }
    }

    @Test fun aNetworkWithoutInternetIsCheckedAgainLaterNotInALoop() {
        network(DownloadNetwork.Unmetered, validated = false)
        download()
        val job = assertNotNull(job(DownloadJobs.BACKGROUND))
        assertNull(job(DownloadJobs.TRANSFER))
        if (Build.VERSION.SDK_INT >= 28) assertTrue(capable(DownloadJobs.BACKGROUND, NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        assertEquals(0, job.minLatencyMillis)
        network(DownloadNetwork.Unmetered)
        queue.validated.value = false
        queue.engine.updateSettings(queue.engine.settings.value.copy(wifiOnly = false))
        await("a delayed check") { (job(DownloadJobs.BACKGROUND)?.minLatencyMillis ?: 0) > 0 }
    }

    @Test fun aPausedQueueEndsItsHostAndHoldsNoJob() {
        val id = download()
        val host = Host()
        awaitTransfer(id)
        queue.engine.pause(id)
        await("the end of the host") { idle(6_000); host.ended }
        if (userVisibleJobs) scheduler.cancel(DownloadJobs.TRANSFER)
        openApp()
        holds("a paused queue holds no job") { noJobs() && startedService() == null && queue.state(id) == DownloadState.Paused }
        queue.engine.resume(id)
        idle()
        Host()
        await("the transfer") { queue.ranges.size == 2 }
    }

    @Test fun aPausedDownloadWaitingForWifiHoldsNoJob() {
        network(DownloadNetwork.Metered)
        val id = download()
        await("a waiting job") { !noJobs() }
        assertNull(startedService())
        queue.engine.pause(id)
        await("no job") { noJobs() }
    }

    @Test fun turningWifiOnlyOffStartsTheQueueOnAMeteredNetwork() {
        network(DownloadNetwork.Metered)
        val id = download()
        await("waiting") { queue.state(id) == DownloadState.WaitingForNetwork }
        queue.engine.updateSettings(queue.engine.settings.value.copy(wifiOnly = false))
        if (userVisibleJobs) await("a job for any network") { job(DownloadJobs.TRANSFER)?.let { !capable(it.id, NetworkCapabilities.NET_CAPABILITY_NOT_METERED) } == true }
        else await("the service") { shadowOf(application).peekNextStartedService() != null }
        Host()
        awaitTransfer(id)
    }

    @Config(sdk = [34, 36]) @Test fun aRunningJobLosesItsWifiLimitWithTheSetting() {
        download()
        HostedJob(DownloadJobs.TRANSFER)
        queue.engine.updateSettings(queue.engine.settings.value.copy(wifiOnly = false))
        await("a job for any network") { !capable(DownloadJobs.TRANSFER, NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
    }

    @Config(sdk = [33, 34, 36]) @Test fun aStopInTheTaskManagerHoldsTheQueueUntilTheAppIsOpened() {
        val id = download()
        Host()
        awaitTransfer(id)
        queue.engine.flush()
        scheduler.cancelAll()
        repeat(2) {
            processDies(ApplicationExitInfo.REASON_USER_REQUESTED, "stop app by user request")
            holds("nothing restarts") { noJobs() && startedService() == null && queue.state(id) == DownloadState.Queued }
        }
        assertFalse(HostedJob(DownloadJobs.BACKGROUND).accepted)
        openApp()
        Host()
        await("the rest") { queue.ranges.snapshot() == listOf("bytes=${DownloadQueueFixture.STALLED_AFTER - 64 * 1024}-") }
    }

    @Config(sdk = [34, 36]) @Test fun aJobStoppedByTheUserIsNotRunAgain() {
        val id = download()
        val job = HostedJob(DownloadJobs.TRANSFER)
        awaitTransfer(id)
        assertFalse(job.stop(JobParameters.STOP_REASON_USER))
        holds("nothing restarts") { noJobs() && queue.state(id) == DownloadState.Queued }
        openApp()
        assertTrue(isUserInitiated(DownloadJobs.TRANSFER))
    }

    @Config(sdk = [26, 33]) @Test fun aServiceStoppedByTheUserIsNotStartedAgain() {
        val id = download()
        val service = Host().service!!
        awaitTransfer(id)
        service.destroy()
        holds("nothing restarts") { noJobs() && startedService() == null && queue.state(id) == DownloadState.Queued }
        openApp()
        assertNotNull(startedService())
    }

    @Test fun aProcessThatDiesContinuesWithoutTheApp() {
        val id = download()
        Host()
        awaitTransfer(id)
        queue.engine.flush()
        scheduler.cancelAll()
        application.refuseServices = Build.VERSION.SDK_INT >= 31
        for ((reason, description) in listOf(ApplicationExitInfo.REASON_LOW_MEMORY to null, ApplicationExitInfo.REASON_USER_REQUESTED to "remove task")) {
            processDies(reason, description, appRunning = false)
            await("a host") { if (Build.VERSION.SDK_INT >= 31) !noJobs() else startedService() != null }
            scheduler.cancelAll()
        }
        assertEquals(DownloadState.Queued, queue.state(id))
    }

    @Config(sdk = [34, 36]) @Test fun aJobThatStartsTheProcessBeforeItHasANetworkIsKept() {
        val id = download()
        val scheduled = job(DownloadJobs.TRANSFER)
        openApp()
        assertSame(scheduled, job(DownloadJobs.TRANSFER), "opening the app must not schedule the same job again")
        Host()
        awaitTransfer(id)
        queue.engine.flush()
        shadowOf(connectivity).setDefaultNetworkActive(false)
        shadowOf(scheduler).failOnJob(DownloadJobs.TRANSFER)
        for (kind in listOf(DownloadNetwork.None, DownloadNetwork.Unmetered)) {
            processDies(ApplicationExitInfo.REASON_CRASH, appRunning = false, kind = kind)
            holds("the job is kept") { scheduler.allPendingJobs.map { it.id } == listOf(DownloadJobs.TRANSFER) }
        }
        assertTrue(HostedJob(DownloadJobs.TRANSFER).accepted)
        await("the rest") { queue.ranges.snapshot() == listOf("bytes=${DownloadQueueFixture.STALLED_AFTER - 64 * 1024}-") }
    }

    @Test fun anUpdateDuringADownloadContinuesItWithTheNewHost() {
        val id = download()
        Host()
        awaitTransfer(id)
        queue.engine.flush()
        scheduler.cancelAll()
        processDies(ApplicationExitInfo.REASON_USER_REQUESTED, "stop app due to installPackage", updated = true, appRunning = false)
        val old = startService()
        if (userVisibleJobs) {
            assertTrue(shadowOf(old.get()).isStoppedBySelf, "the service of the earlier version must not host the queue")
            holds("the old service transfers nothing") { queue.ranges.isEmpty() }
            assertTrue(HostedJob(DownloadJobs.TRANSFER).accepted)
        }
        await("the rest") { queue.ranges.snapshot() == listOf("bytes=${DownloadQueueFixture.STALLED_AFTER - 64 * 1024}-") }
        assertNull(job(DownloadJobs.BACKGROUND))
    }

    @Test fun aDownloadThatNeedsTheAppHoldsNoHost() {
        queue.engine.resolver = null
        download()
        holds("no host") { noJobs() && startedService() == null }
        assertFalse(HostedJob(DownloadJobs.BACKGROUND).accepted)
        assertNull(shown())
    }

    @Test fun theNotificationShowsTitleCountAndProgress() {
        val id = download(1); download(2)
        Host()
        awaitTransfer(id)
        queue.engine.host(false)
        queue.engine.host(true)
        await("progress") { shown()?.extras?.getInt(Notification.EXTRA_PROGRESS) == 333 }
        val notification = shown()!!
        assertEquals("Show · Episode 1", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("2 downloads left", notification.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(1000, notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals("downloads", notification.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel("downloads").importance)
    }
}

class DownloadTestApplication : Application() {
    var refuseServices = false

    override fun startForegroundService(service: Intent): ComponentName? {
        if (refuseServices && Build.VERSION.SDK_INT >= 31) throw ForegroundServiceStartNotAllowedException("background")
        return super.startForegroundService(service)
    }
}

@Implements(JobService::class)
class ShadowDownloadJobService : ShadowJobService() {
    @Implementation(minSdk = 34)
    public override fun setNotification(params: JobParameters, id: Int, notification: Notification, endPolicy: Int) {
        assertEquals(DownloadNotifications.ID, id)
        assertEquals(JobService.JOB_END_NOTIFICATION_POLICY_REMOVE, endPolicy)
        ShadowDownloadJobService.notification = notification
    }

    companion object { var notification: Notification? = null }
}
