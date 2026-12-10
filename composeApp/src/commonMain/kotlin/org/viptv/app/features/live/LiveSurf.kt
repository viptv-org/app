package org.viptv.app.features.live

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val SurfSettleMillis = 400L
internal const val BannerVisibleMillis = 4_000L
internal const val NumberEntryMillis = 1_500L
internal const val NumberEntryDigits = 4
internal const val RecentChannels = 20

@Immutable
data class LiveSurfChannel(val channel: org.viptv.engine.wire.LiveChannel, val number: Long) {
    val id: String get() = channel.id
    val name: String get() = channel.name()
}

@Immutable
data class LiveNumberEntry(val digits: String, val match: LiveSurfChannel?, val submitted: Boolean = false, val searching: Boolean = false)

@Immutable
data class LiveSurfView(val shown: LiveSurfChannel? = null, val banner: Boolean = false, val last: LiveSurfChannel? = null, val entry: LiveNumberEntry? = null,
    val unplayable: String? = null)

class LiveSurf(private val scope: CoroutineScope, private val openSources: (LiveSurfChannel) -> Unit = {},
    private val more: suspend () -> List<org.viptv.engine.wire.LiveChannel>? = { null }, private val tune: (LiveSurfChannel) -> Unit) {
    var view by mutableStateOf(LiveSurfView())
        private set
    var playing: LiveSurfChannel? by mutableStateOf(null)
        private set
    var recents: List<LiveSurfChannel> = emptyList()
        private set
    private var ring: List<LiveSurfChannel> = emptyList()
    private var complete = true
    private var scoped = 0L
    private val extending = Mutex()
    private var extension: Job? = null
    private var previous: LiveSurfChannel? = null
    private var settle: Job? = null
    private var hide: Job? = null
    private var entryTimer: Job? = null

    fun start(channels: List<LiveSurfChannel>, id: String, complete: Boolean = true) {
        val target = channels.firstOrNull { it.id == id } ?: return
        rescope(channels, complete)
        commit(target, tuneIt = false)
    }

    fun stop() {
        settle?.cancel(); hide?.cancel(); entryTimer?.cancel(); extension?.cancel()
        playing = null
        view = LiveSurfView()
    }

    fun owns(card: org.viptv.engine.wire.Card?): Boolean = playing != null && card != null &&
        (ring.any { it.channel.card == card } || recents.any { it.channel.card == card })

    fun unplayable(id: String) {
        val channel = playing?.takeIf { it.id == id } ?: return
        view = view.copy(unplayable = id)
        show(channel)
    }

    fun reset() { stop(); rescope(emptyList(), true); previous = null; recents = emptyList() }

    fun step(delta: Int) = step(delta, extend = true)

    private fun step(delta: Int, extend: Boolean) {
        val from = view.shown?.takeIf { view.banner } ?: playing ?: return
        val index = ring.indexOfFirst { it.id == from.id }
        if (index < 0) return
        if (extend && !complete && index + delta !in ring.indices) {
            if (extension?.isActive == true) return
            val fence = scoped
            extension = scope.launch {
                if (delta > 0) extend() else while (extend()) Unit
                if (scoped == fence) step(delta, extend = false)
            }
            return
        }
        val target = ring[(index + delta).mod(ring.size)]
        clearEntry()
        show(target)
        settle?.cancel()
        settle = scope.launch { delay(SurfSettleMillis); commit(target, keyed = false) }
    }

    fun choose(id: String, channels: List<LiveSurfChannel>, complete: Boolean = true): Boolean {
        val target = channels.firstOrNull { it.id == id } ?: return false
        rescope(channels, complete)
        clearEntry()
        commit(target)
        return true
    }

    fun last(): Boolean {
        val back = previous ?: return false
        clearEntry()
        commit(back)
        return true
    }

    fun ok(): Boolean {
        if (view.entry?.submitted == false) { submitEntry(); return true }
        val shown = view.shown
        if (view.banner && shown != null && shown.id == view.unplayable) { openSources(shown); return true }
        if (view.banner) return false
        show(playing ?: return false)
        return true
    }

    fun hideBanner() {
        hide?.cancel()
        if (view.banner) view = view.copy(banner = false)
    }

    fun digit(value: Int) {
        val open = view.entry?.takeUnless { it.submitted }
        val digits = (open?.digits.orEmpty() + value).takeLast(NumberEntryDigits)
        view = view.copy(entry = LiveNumberEntry(digits, channelFor(digits)))
        entryTimer?.cancel()
        if (digits.length == NumberEntryDigits) submitEntry()
        else entryTimer = scope.launch { delay(NumberEntryMillis); submitEntry() }
    }

    fun clearEntry(): Boolean {
        entryTimer?.cancel()
        if (view.entry == null) return false
        view = view.copy(entry = null)
        return true
    }

    fun around(id: String): List<String> {
        val index = ring.indexOfFirst { it.id == id }
        if (index < 0) return listOf(id)
        return listOf(id, ring[(index + 1).mod(ring.size)].id, ring[(index - 1).mod(ring.size)].id).distinct()
    }

    fun channelFor(digits: String): LiveSurfChannel? {
        val number = digits.toLongOrNull() ?: return null
        return ring.firstOrNull { it.number == number }
            ?: ring.filter { it.number.toString().startsWith(digits) }.minByOrNull { it.number }
    }

    fun key(key: Key, dpad: Boolean): Boolean = when (key) {
        Key.ChannelUp -> { step(1); true }
        Key.ChannelDown -> { step(-1); true }
        Key.LastChannel -> { last(); true }
        Key.DirectionUp -> if (dpad) { step(1); true } else false
        Key.DirectionDown -> if (dpad) { step(-1); true } else false
        Key.DirectionLeft -> dpad && last()
        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> dpad && ok()
        else -> false
    }

    fun entryKey(key: Key): Boolean {
        liveDigit(key)?.let { digit(it); return true }
        val open = view.entry ?: return false
        return when (key) {
            Key.Escape, Key.Back -> clearEntry()
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (!open.submitted) { submitEntry(); true } else false
            else -> false
        }
    }

    private fun submitEntry() {
        val entry = view.entry?.takeUnless { it.searching } ?: return
        entryTimer?.cancel()
        val number = entry.digits.toLongOrNull()
        if (!complete && ring.none { it.number == number }) {
            val fence = scoped
            view = view.copy(entry = entry.copy(searching = true))
            entryTimer = scope.launch {
                while (ring.none { it.number == number } && extend()) Unit
                if (scoped != fence || view.entry?.digits != entry.digits) return@launch
                settleEntry(entry.copy(match = channelFor(entry.digits)))
            }
            return
        }
        settleEntry(entry)
    }

    private fun settleEntry(entry: LiveNumberEntry) {
        val match = entry.match
        if (match != null) { view = view.copy(entry = null); commit(match); return }
        view = view.copy(entry = entry.copy(submitted = true))
        entryTimer = scope.launch { delay(NumberEntryMillis); clearEntry() }
    }

    private fun rescope(channels: List<LiveSurfChannel>, complete: Boolean) {
        extension?.cancel()
        ring = channels
        this.complete = complete
        scoped++
    }

    private suspend fun extend(): Boolean = extending.withLock {
        val fence = scoped
        while (!complete) {
            val page = try { more() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return@withLock false }
            if (scoped != fence) return@withLock false
            if (page == null) { complete = true; return@withLock false }
            val known = ring.map { it.id }.toSet()
            val added = page.filter { it.id !in known }.distinctBy { it.id }
            if (added.isEmpty()) continue
            ring = ring + added.mapIndexed { index, channel -> LiveSurfChannel(channel, channel.number.takeIf { it > 0 } ?: (ring.size + index + 1L)) }
            return@withLock true
        }
        false
    }

    private fun commit(target: LiveSurfChannel, tuneIt: Boolean = true, keyed: Boolean = true) {
        settle?.cancel()
        val before = playing
        if (before?.id != target.id) {
            if (before != null && before.id != view.unplayable) previous = before
            playing = target
            view = view.copy(unplayable = null)
            recents = (listOf(target) + recents.filter { it.id != target.id }).take(RecentChannels)
            if (tuneIt) tune(target)
        }
        show(target, restartHide = keyed || !view.banner || view.shown?.id != target.id)
    }

    private fun show(target: LiveSurfChannel, restartHide: Boolean = true) {
        val streaming = playing?.takeIf { it.id != view.unplayable }
        val last = if (target.id != playing?.id) streaming ?: previous else previous
        view = view.copy(shown = target, banner = true, last = last?.takeIf { it.id != target.id })
        if (!restartHide) return
        hide?.cancel()
        hide = scope.launch { delay(BannerVisibleMillis); view = view.copy(banner = false) }
    }
}

private val digitKeys = listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)
private val padKeys = listOf(Key.NumPad0, Key.NumPad1, Key.NumPad2, Key.NumPad3, Key.NumPad4, Key.NumPad5, Key.NumPad6, Key.NumPad7, Key.NumPad8, Key.NumPad9)

internal fun liveDigit(key: Key): Int? = digitKeys.indexOf(key).takeIf { it >= 0 } ?: padKeys.indexOf(key).takeIf { it >= 0 }
