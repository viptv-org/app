package org.viptv.app.player

internal enum class FakeEngine { None, Hls, Native }

internal class FakeSafari {
    var clock = 0L
    var tvPicked = false
    var nativePlays = true
    var tvTakesNative = true
    val elements = mutableListOf<FakeVideoElement>()
    private val tasks = ArrayDeque<() -> Unit>()

    fun post(task: () -> Unit) { tasks += task }
    fun postFirst(task: () -> Unit) { tasks.addFirst(task) }
    fun settle() { while (tasks.isNotEmpty()) tasks.removeFirst()() }
}

// WebKit reports the TV as gone after every load made while it was on, and as there again once the new player has it.
internal class FakeVideoElement(private val safari: FakeSafari) : AirPlayElement {
    init { safari.elements += this }

    var engine = FakeEngine.None
        private set
    var uri: String? = null
        private set
    var wireless = false
        private set
    var opened = false
        private set
    var seeking = false
        private set
    var paused = true
    var position = 0L
    var released = false
        private set
    var loads = 0
        private set
    var onRoute: ((Boolean) -> Unit)? = null
    var onMetadata: (() -> Unit)? = null
    var onProgress: (() -> Unit)? = null
    var onError: (() -> Unit)? = null
    var onPause: (() -> Unit)? = null
    var seekableMillis = 0L..7_200_000L

    fun load(engine: FakeEngine, uri: String) {
        if (wireless) route(false)
        this.engine = engine
        this.uri = uri
        opened = false
        seeking = false
        paused = true
        position = 0
        val load = ++loads
        safari.post { if (load == loads) onProgress?.invoke() }
        safari.post {
            if (load != loads) return@post
            if (engine == FakeEngine.Native && !safari.nativePlays) { onError?.invoke(); return@post }
            opened = true
            onMetadata?.invoke()
            onProgress?.invoke()
            if (safari.tvPicked && (engine == FakeEngine.Hls || safari.tvTakesNative)) route(true)
        }
    }

    fun seek(millis: Long) {
        position = millis
        seeking = true
        safari.post { seeking = false; onProgress?.invoke() }
    }

    fun play(millis: Long) {
        position += millis
        onProgress?.invoke()
    }

    fun pause() {
        paused = true
        onPause?.invoke()
    }

    fun reset() {
        opened = false
        seeking = false
        paused = true
        position = 0
        safari.post {
            opened = true
            onMetadata?.invoke()
            onProgress?.invoke()
            onPause?.invoke()
        }
    }

    fun fail() { opened = false; position = 0; onError?.invoke() }

    fun route(value: Boolean) = safari.post { reroute(value) }
    fun routeBeforeOpening(value: Boolean) = safari.postFirst { reroute(value) }

    private fun reroute(value: Boolean) {
        if (value == wireless) return
        wireless = value
        onRoute?.invoke(value)
    }

    override fun release() {
        released = true
        onRoute = null
        load(FakeEngine.None, "")
    }
}

internal class FakePage(val safari: FakeSafari, val airPlay: PlayerAirPlay, private val viaHls: Boolean = true) {
    val reported = mutableListOf<Long>()
    var failures = 0
    var presented = 0
    var paused = false
        private set
    var element: FakeVideoElement? = null
        private set
    private var input: PlaybackInput? = null

    fun show(next: PlaybackInput, paused: Boolean = this.paused) {
        val element = airPlay.keptElement() as? FakeVideoElement ?: FakeVideoElement(safari)
        leave()
        this.element = element
        this.paused = paused
        input = next
        val onTv = airPlay.mount(element, Port(next, element), paused)
        element.onRoute = airPlay::wirelessChanged
        element.onMetadata = { if (!next.live) element.seek(airPlay.landingMillis ?: next.positionMillis) }
        element.onProgress = { if (airPlay.reports()) reported += element.position + next.timelineOffsetMillis }
        element.onError = { if (!airPlay.failed()) failures++ }
        element.onPause = { if (airPlay.reportsPause()) follow(true) }
        element.load(if (viaHls && !onTv) FakeEngine.Hls else FakeEngine.Native, next.uri)
        follow(paused)
    }

    fun leave() {
        val element = element ?: return
        this.element = null
        input = null
        element.onMetadata = null
        element.onProgress = null
        element.onError = null
        element.onPause = null
        if (airPlay.unmount(element)) element.paused = true else element.release()
    }

    fun follow(paused: Boolean) {
        this.paused = paused
        val reopening = airPlay.follow(paused)
        if (paused) element?.paused = true else if (!reopening) element?.paused = false
    }

    fun seek(titleMillis: Long) {
        val input = input!!
        if (airPlay.seeks(titleMillis - input.timelineOffsetMillis)) element!!.seek(titleMillis - input.timelineOffsetMillis)
        else if (input.remoteSeek != null) input.remoteSeek.invoke(titleMillis)
        else element!!.seek(titleMillis)
    }

    fun pickTv() { safari.tvPicked = true; element!!.route(true) }
    fun leaveTv() { safari.tvPicked = false; element!!.route(false) }

    fun pass(millis: Long) {
        repeat((millis / AIRPLAY_TICK_MILLIS).toInt()) {
            safari.clock += AIRPLAY_TICK_MILLIS
            airPlay.tick(AIRPLAY_TICK_MILLIS)
            safari.settle()
        }
    }

    private inner class Port(private val input: PlaybackInput, private val element: FakeVideoElement) : AirPlayVideo {
        override val playsHls = viaHls
        override val live = input.live
        override val reopens = input.remoteSeek != null
        override val wireless get() = element.wireless
        override val settled get() = element.opened && !element.seeking
        override val placeMillis get() = if (element.opened) element.position else input.positionMillis
        override val lengthMillis: Long? = input.durationMillis
        override fun canSeek(placeMillis: Long) = placeMillis in element.seekableMillis
        override fun choose() { pickTv() }
        override fun loadNative() { element.load(FakeEngine.Native, input.uri); if (!paused) element.paused = false }
        override fun loadHls(placeMillis: Long) { element.load(FakeEngine.Hls, input.uri); if (!paused) element.paused = false }
        override fun resume() { if (!paused) element.paused = false }
        override fun reopen(placeMillis: Long) { input.remoteSeek!!(placeMillis + input.timelineOffsetMillis) }
        override fun landed() { presented++ }
        override fun fail() { failures++ }
    }
}
