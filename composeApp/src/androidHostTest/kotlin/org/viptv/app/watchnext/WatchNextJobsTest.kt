package org.viptv.app.watchnext

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.Intent
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.viptv.app.awaitState
import org.viptv.app.state.HomeScreenOwner
import org.viptv.app.state.ON_THIS_DEVICE
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val HOUR = 60L * 60 * 1000

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class WatchNextJobsTest {
    private lateinit var tv: WatchNextFixture
    private val application = RuntimeEnvironment.getApplication()
    private val scheduler = application.getSystemService(JobScheduler::class.java)
    private val mine = HomeScreenOwner("https://watch.example", "account", "1")
    private val film = watchNextTitles(listOf(entry(movie("Film"), 20)))

    @Before fun start() {
        shadowOf(application).grantPermissions(Manifest.permission.RECEIVE_BOOT_COMPLETED)
        tv = WatchNextFixture()
    }
    @After fun stop() {
        tv.controller.inFront.value = false
        AndroidWatchNext.shelf = null
        AndroidWatchNext.check = null
        tv.close()
    }

    private fun job(id: Int): JobInfo? = scheduler.getPendingJob(id)
    private fun answered(answer: RowAnswer) = tv.shelf.settle(tv.shelf.memory(), answer)

    @Test fun aServersRowIsCheckedEverySixHoursOnlineAndAfterARestart() {
        tv.shelf.show(mine, film)
        val refresh = assertNotNull(job(WatchNextJobs.REFRESH))
        assertEquals(6 * HOUR, refresh.intervalMillis)
        assertEquals(JobInfo.NETWORK_TYPE_ANY, refresh.networkType)
        assertTrue(refresh.isPersisted)
        tv.shelf.show(mine, film)
        assertEquals(refresh, job(WatchNextJobs.REFRESH), "another update doesn't start the six hours again")
        tv.shelf.clear()
        assertTrue(scheduler.allPendingJobs.isEmpty())
    }

    @Test fun aTvWithoutTheRestartPermissionIsCheckedUntilItRestarts() {
        shadowOf(application).denyPermissions(Manifest.permission.RECEIVE_BOOT_COMPLETED)
        tv.shelf.show(mine, film)
        answered(RowAnswer.Unchanged)
        assertEquals(mapOf(WatchNextJobs.REFRESH to false, WatchNextJobs.EXPIRE to false), scheduler.allPendingJobs.associate { it.id to it.isPersisted })
    }

    @Test fun anAppUpdateSchedulesTheChecksAgain() = runBlocking {
        AndroidWatchNext.shelf = tv.shelf
        tv.shelf.show(mine, film)
        answered(RowAnswer.Unchanged)
        scheduler.cancelAll()
        tv.time += 5 * HOUR
        WatchNextUpdatedReceiver().onReceive(application, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        awaitState(what = "both checks") { scheduler.allPendingJobs.size == 2 }
        assertEquals(6 * HOUR, assertNotNull(job(WatchNextJobs.REFRESH)).intervalMillis)
        assertEquals(19 * HOUR, assertNotNull(job(WatchNextJobs.EXPIRE)).minLatencyMillis)
        assertEquals(listOf("Film"), tv.provider.titles())
    }

    @Test fun aRowOfThisDeviceIsNotChecked() {
        tv.shelf.show(mine.copy(server = ON_THIS_DEVICE), film)
        assertTrue(scheduler.allPendingJobs.isEmpty())
    }

    @Test fun anAnsweredRowEndsADayLaterEvenOffline() {
        tv.shelf.show(mine, film)
        assertNull(job(WatchNextJobs.EXPIRE), "this server has never answered a check")
        answered(RowAnswer.Unchanged)
        tv.time += 5 * HOUR
        answered(RowAnswer.Missing)
        val expire = assertNotNull(job(WatchNextJobs.EXPIRE))
        assertEquals(19 * HOUR, expire.minLatencyMillis)
        assertEquals(JobInfo.NETWORK_TYPE_NONE, expire.networkType)
        assertTrue(expire.isPersisted)
        tv.time += 19 * HOUR
        answered(RowAnswer.Missing)
        assertNull(job(WatchNextJobs.EXPIRE), "the row is gone")
        assertNotNull(job(WatchNextJobs.REFRESH), "and comes back with the next answer")
        answered(RowAnswer.Titles(film, emptyMap()))
        assertNotNull(job(WatchNextJobs.EXPIRE))
        answered(RowAnswer.Unsupported)
        assertNull(job(WatchNextJobs.EXPIRE), "a server without the request")
    }

    private class Run(id: Int) {
        private val params = Shadow.newInstanceOf(JobParameters::class.java).also { ReflectionHelpers.setField(it, "jobId", id) }
        private val service = Robolectric.buildService(WatchNextJobService::class.java).create().get()
        val started = service.onStartJob(params)
        val finished get() = shadowOf(service).isJobFinished
        val again get() = shadowOf(service).isRescheduleNeeded
    }

    @Test fun aJobThatStartsTheAppReadsTheSavedSignIn() = runBlocking {
        AndroidWatchNext.attach(application, "org.viptv.experiment.MainActivity")
        assertNotNull(AndroidWatchNext.shelf).show(mine, film)
        val run = Run(WatchNextJobs.REFRESH)
        assertTrue(run.started)
        awaitState(what = "the end of the job") { run.finished }
        assertEquals(emptyList(), tv.provider.all(), "nobody is signed in here")
        assertTrue(scheduler.allPendingJobs.isEmpty())
    }

    @Test fun behindTheOpenAppOnlyTheLastCheckIsTriedAgain() = runBlocking {
        AndroidWatchNext.attach(application, "org.viptv.experiment.MainActivity")
        assertNotNull(AndroidWatchNext.follow(tv.controller, tv.scope)).cancelAndJoin()
        assertNotNull(AndroidWatchNext.shelf).show(mine, film)
        for ((id, again) in listOf(WatchNextJobs.REFRESH to false, WatchNextJobs.EXPIRE to true)) {
            val run = Run(id)
            awaitState(what = "the end of the job") { run.finished }
            assertEquals(again, run.again)
            assertEquals(listOf("Film"), tv.provider.titles())
        }
    }

    @Test fun aPhoneRunsNoCheck() {
        assertFalse(Run(WatchNextJobs.REFRESH).started)
    }
}
