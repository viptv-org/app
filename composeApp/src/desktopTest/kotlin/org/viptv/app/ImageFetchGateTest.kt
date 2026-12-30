package org.viptv.app

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.ImageRequest
import coil3.request.Options
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.viptv.app.images.GatedFetcherFactory
import org.viptv.app.images.ImageFetchGate
import org.viptv.app.images.ImagePriority
import org.viptv.app.images.imagePriority
import org.viptv.app.images.priority
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.viptv.app.RecordedList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ImageFetchGateTest {
    @Test fun heroStartsAheadOfVisibleAheadOfPrefetch() = runTest {
        val gate = ImageFetchGate(slots = 1, heroReserve = 0)
        val blocker = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        launch { gate.withSlot(ImagePriority.Hero) { blocker.await() } }
        runCurrent()
        launch { gate.withSlot(ImagePriority.Prefetch) { started += "prefetch" } }
        launch { gate.withSlot(ImagePriority.Visible) { started += "visible" } }
        launch { gate.withSlot(ImagePriority.Hero) { started += "hero" } }
        runCurrent()
        blocker.complete(Unit)
        runCurrent()
        assertEquals(listOf("hero", "visible", "prefetch"), started)
    }

    @Test fun inFlightFetchesStayBoundedAndHeroKeepsAReservedSlot() = runTest {
        val gate = ImageFetchGate(slots = 6, heroReserve = 1)
        val release = CompletableDeferred<Unit>()
        val inFlight = AtomicInteger()
        var peak = 0
        val cards = List(30) { launch { gate.withSlot(ImagePriority.Visible) {
            peak = maxOf(peak, inFlight.incrementAndGet()); release.await(); inFlight.decrementAndGet()
        } } }
        runCurrent()
        assertEquals(5, inFlight.get())
        var heroStarted = false
        launch { gate.withSlot(ImagePriority.Hero) { heroStarted = true } }
        runCurrent()
        assertTrue(heroStarted)
        release.complete(Unit)
        cards.forEach { it.join() }
        assertEquals(5, peak)
    }

    @Test fun cardsWaitForTheHeroUntilTheHeadStartRunsOut() = runTest {
        val gate = ImageFetchGate(slots = 6, heroReserve = 1)
        launch { gate.withSlot(ImagePriority.Hero) { awaitCancellation() } }
        runCurrent()
        var cardStartedAt = -1L
        launch { gate.withSlot(ImagePriority.Visible) { cardStartedAt = currentTime } }
        advanceTimeBy(399); runCurrent()
        assertEquals(-1L, cardStartedAt)
        advanceTimeBy(1); runCurrent()
        assertEquals(400L, cardStartedAt)
        coroutineContext.cancelChildren()
    }

    @Test fun cardsStartAtOnceWhenTheHeroHasLanded() = runTest {
        val gate = ImageFetchGate()
        gate.withSlot(ImagePriority.Hero) {}
        var started = false
        launch { gate.withSlot(ImagePriority.Visible) { started = true } }
        runCurrent()
        assertTrue(started)
    }

    @Test fun scrollingAwayTheLastVisibleRequestUnblocksAWaitingPrefetch() = runTest {
        val gate = ImageFetchGate(slots = 3, heroReserve = 1)
        val hero = launch { gate.withSlot(ImagePriority.Hero) { awaitCancellation() } }
        var prefetched = false
        launch { gate.withSlot(ImagePriority.Prefetch) { prefetched = true } }
        advanceTimeBy(200)
        val visible = launch { gate.withSlot(ImagePriority.Visible) { awaitCancellation() } }
        advanceTimeBy(200)
        runCurrent()
        assertEquals(false, prefetched)
        visible.cancel()
        runCurrent()
        assertTrue(prefetched)
        hero.cancel()
    }

    @Test fun eachVisibleCardKeepsItsOwnHeadStartAndPrecedesPrefetch() = runTest {
        val gate = ImageFetchGate(slots = 3, heroReserve = 1)
        val started = mutableListOf<String>()
        val hero = launch { gate.withSlot(ImagePriority.Hero) { awaitCancellation() } }
        launch { gate.withSlot(ImagePriority.Prefetch) { started += "prefetch" } }
        launch { gate.withSlot(ImagePriority.Visible) { started += "first" } }
        advanceTimeBy(100)
        launch { gate.withSlot(ImagePriority.Visible) { started += "second" } }
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("first"), started)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("first", "second", "prefetch"), started)
        hero.cancel()
    }

    @Test fun scrolledAwayCardsLeaveTheQueueAndFreeTheirSlots() = runTest {
        val gate = ImageFetchGate(slots = 2, heroReserve = 0)
        val departed = List(2) { launch { gate.withSlot(ImagePriority.Visible) { awaitCancellation() } } }
        runCurrent()
        var queuedDepartedRan = false
        val queuedDeparted = launch { gate.withSlot(ImagePriority.Visible) { queuedDepartedRan = true } }
        val settled = mutableListOf<Int>()
        val arrivals = List(2) { i -> launch { gate.withSlot(ImagePriority.Visible) { settled += i } } }
        runCurrent()
        queuedDeparted.cancel()
        departed.forEach { it.cancel() }
        runCurrent()
        arrivals.forEach { it.join() }
        assertEquals(false, queuedDepartedRan)
        assertEquals(listOf(0, 1), settled)
    }

    @Test fun coilRoutesNetworkFetchesThroughTheGateWithEachRequestsPriority() = runBlocking {
        val gate = ImageFetchGate(slots = 3, heroReserve = 1)
        val inFlight = AtomicInteger()
        val peak = AtomicInteger()
        val seen = RecordedList<ImagePriority>()
        val network = object : Fetcher.Factory<Uri> {
            override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher {
                seen += options.imagePriority
                return object : Fetcher {
                    override suspend fun fetch(): FetchResult {
                        peak.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
                        kotlinx.coroutines.delay(50)
                        inFlight.decrementAndGet()
                        val bitmap = org.jetbrains.skia.Bitmap().apply { allocN32Pixels(1, 1) }
                        return ImageFetchResult(bitmap.asImage(), isSampled = false, dataSource = DataSource.NETWORK)
                    }
                }
            }
        }
        val context = PlatformContext.INSTANCE
        val loader = ImageLoader.Builder(context).components { add(GatedFetcherFactory(gate) { network }, Uri::class) }
            .memoryCache(null).diskCache(null).build()
        val requests = List(8) { i ->
            ImageRequest.Builder(context).data("https://example.invalid/card-$i.webp")
                .priority(if (i == 0) ImagePriority.Hero else ImagePriority.Visible).build()
        }
        withTimeout(10_000) { requests.map { async { loader.execute(it) } }.awaitAll() }
        assertEquals(8, seen.size)
        assertEquals(1, seen.count { it == ImagePriority.Hero })
        assertTrue(peak.get() in 1..3, "peak ${peak.get()}")
        loader.shutdown()
    }

    @Test fun everyLazyPageStateSkipsNestedPrefetchOnWeb() {
        val offenders = File("src/commonMain").walkTopDown().filter { it.extension == "kt" && it.name != "PageLazyState.kt" }
            .flatMap { file -> file.readLines().mapIndexedNotNull { i, line ->
                "${file.path}:${i + 1}".takeIf {
                    !line.trimStart().startsWith("import") && !line.contains("cacheWindow") &&
                        Regex("""rememberLazy(List|Grid)State\(""").containsMatchIn(line)
                }
            } }.toList()
        assertEquals(emptyList(), offenders, "use rememberPageListState / rememberPageGridState")
    }
}
