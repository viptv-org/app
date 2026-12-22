package org.viptv.app.player

import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.CallbackThreadInitializer
import com.sun.jna.Function
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

@Structure.FieldOrder("width", "height")
open class MediaPlayerSize : Structure() {
    @JvmField var width: Double = 0.0
    @JvmField var height: Double = 0.0
    class ByValue : MediaPlayerSize(), Structure.ByValue
}

internal object MacObjectiveC {
    private const val FoundationPath = "/System/Library/Frameworks/Foundation.framework/Foundation"
    private const val AppKitPath = "/System/Library/Frameworks/AppKit.framework/AppKit"
    private const val MediaPlayerPath = "/System/Library/Frameworks/MediaPlayer.framework/MediaPlayer"

    private interface Runtime : Library {
        fun objc_getClass(name: String): Pointer?
        fun sel_registerName(name: String): Pointer
        fun objc_autoreleasePoolPush(): Pointer
        fun objc_autoreleasePoolPop(pool: Pointer)
        fun objc_initWeak(location: Pointer, value: Pointer): Pointer?
        fun objc_loadWeak(location: Pointer): Pointer?
        fun objc_destroyWeak(location: Pointer)
        fun class_getMethodImplementation(type: Pointer, selector: Pointer): Pointer
        fun class_addMethod(type: Pointer, selector: Pointer, implementation: Pointer, encoding: String): Byte
    }

    fun interface MainWork : Callback {
        fun invoke(context: Pointer?)
    }

    private interface SystemDispatch : Library {
        fun dispatch_async_f(queue: Pointer, context: Pointer?, work: MainWork)
        fun pthread_main_np(): Int
    }

    private val runtime: Runtime by lazy { Native.load("objc", Runtime::class.java) }
    private val send: Function by lazy { NativeLibrary.getInstance("objc").getFunction("objc_msgSend") }
    private val mediaPlayer: NativeLibrary by lazy { NativeLibrary.getInstance(MediaPlayerPath) }
    private val system: SystemDispatch by lazy { Native.load("System", SystemDispatch::class.java) }
    private val mainQueue: Pointer by lazy { NativeLibrary.getInstance("System").getGlobalVariableAddress("_dispatch_main_q") }
    private val loadedFrameworks: Unit by lazy {
        NativeLibrary.getInstance(FoundationPath)
        NativeLibrary.getInstance(AppKitPath)
        mediaPlayer
        Unit
    }
    private val mainQueueLock = Any()
    private val mainQueueWork = ArrayDeque<() -> Unit>()
    private val pendingSyncWork = ConcurrentHashMap.newKeySet<MainWork>()
    private val retainedBlocks = CopyOnWriteArrayList<Any>()
    private val drainMainQueue = MainWork {
        val work = synchronized(mainQueueLock) { mainQueueWork.pollFirst() }
        if (work != null) runCatching { work() }
    }.also { Native.setCallbackThreadInitializer(it, CallbackThreadInitializer(true, false, "viptv-media-main")) }

    fun loadFrameworks() { loadedFrameworks }

    fun isMainThread(): Boolean = system.pthread_main_np() != 0

    fun onMain(block: () -> Unit) {
        if (isMainThread()) {
            block()
            return
        }
        synchronized(mainQueueLock) { mainQueueWork.addLast(block) }
        system.dispatch_async_f(mainQueue, null, drainMainQueue)
    }

    fun onMainSync(block: () -> Unit) {
        if (isMainThread()) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        var failure: Throwable? = null
        val work = MainWork {
            try {
                block()
            } catch (caught: Throwable) {
                failure = caught
            } finally {
                latch.countDown()
            }
        }
        Native.setCallbackThreadInitializer(work, CallbackThreadInitializer(true, false, "viptv-media-main"))
        pendingSyncWork.add(work)
        try {
            system.dispatch_async_f(mainQueue, null, work)
            check(latch.await(15, TimeUnit.SECONDS)) { "The main queue did not run the work" }
        } finally {
            pendingSyncWork.remove(work)
        }
        failure?.let { throw it }
    }

    fun classNamed(name: String): Pointer =
        checkNotNull(runtime.objc_getClass(name)) { "Objective-C class $name is unavailable" }

    fun selector(name: String): Pointer = runtime.sel_registerName(name)

    fun <T> autorelease(block: () -> T): T {
        val pool = runtime.objc_autoreleasePoolPush()
        try {
            return block()
        } finally {
            runtime.objc_autoreleasePoolPop(pool)
        }
    }

    fun survives(value: Pointer, action: () -> Unit): Boolean = Memory(Native.POINTER_SIZE.toLong()).use { weak ->
        runtime.objc_initWeak(weak, value)
        try {
            action()
            runtime.objc_loadWeak(weak) == value
        } finally {
            runtime.objc_destroyWeak(weak)
        }
    }

    fun message(receiver: Pointer?, name: String, vararg args: Any?): Pointer? =
        receiver?.let { send.invoke(Pointer::class.java, arrayOf(it, selector(name), *args)) as Pointer? }

    fun messageVoid(receiver: Pointer?, name: String, vararg args: Any?) {
        receiver ?: return
        send.invoke(Void::class.java, arrayOf(receiver, selector(name), *args))
    }

    fun messageDouble(receiver: Pointer?, name: String): Double? =
        receiver?.let { send.invoke(Double::class.java, arrayOf(it, selector(name))) as? Double }

    fun messageLong(receiver: Pointer?, name: String): Long? =
        receiver?.let { send.invoke(Long::class.java, arrayOf(it, selector(name))) as? Long }

    fun messageBool(receiver: Pointer?, name: String, vararg args: Any?): Boolean {
        receiver ?: return false
        return (send.invoke(Byte::class.java, arrayOf(receiver, selector(name), *args)) as? Byte)?.toInt() != 0
    }

    fun messageWithSize(receiver: Pointer?, name: String, width: Double, height: Double): Pointer? {
        receiver ?: return null
        val size = MediaPlayerSize.ByValue().apply {
            this.width = width
            this.height = height
        }
        return send.invoke(Pointer::class.java, arrayOf(receiver, selector(name), size)) as? Pointer
    }

    fun string(value: String): Pointer? {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val buffer = Memory(bytes.size + 1L)
        try {
            buffer.write(0, bytes, 0, bytes.size)
            buffer.setByte(bytes.size.toLong(), 0)
            return message(classNamed("NSString"), "stringWithUTF8String:", buffer)
        } finally {
            buffer.close()
        }
    }

    fun number(value: Double): Pointer? = message(classNamed("NSNumber"), "numberWithDouble:", value)

    fun number(value: Long): Pointer? = message(classNamed("NSNumber"), "numberWithLongLong:", value)

    fun data(bytes: ByteArray): Pointer? {
        val memory = Memory(bytes.size.toLong().coerceAtLeast(1L))
        try {
            if (bytes.isNotEmpty()) memory.write(0, bytes, 0, bytes.size)
            return message(classNamed("NSData"), "dataWithBytes:length:", memory, bytes.size.toLong())
        } finally {
            memory.close()
        }
    }

    fun constant(name: String): Pointer? =
        runCatching { mediaPlayer.getGlobalVariableAddress(name).getPointer(0) }.getOrNull()

    fun release(value: Pointer?) { messageVoid(value, "release") }

    fun implementation(type: Pointer, name: String): Function =
        Function.getFunction(runtime.class_getMethodImplementation(type, selector(name)))

    fun addMethod(type: Pointer, name: String, encoding: String, callback: Callback, thread: String): Boolean {
        Native.setCallbackThreadInitializer(callback, CallbackThreadInitializer(true, false, thread))
        retainedBlocks.add(callback)
        return runtime.class_addMethod(type, selector(name), CallbackReference.getFunctionPointer(callback), encoding).toInt() != 0
    }

    fun globalBlock(callback: Callback, thread: String): Pointer {
        Native.setCallbackThreadInitializer(callback, CallbackThreadInitializer(true, false, thread))
        val descriptor = Memory(16)
        descriptor.setLong(0, 0)
        descriptor.setLong(8, 32)
        val literal = Memory(32)
        literal.setPointer(0, NativeLibrary.getInstance("System").getGlobalVariableAddress("_NSConcreteGlobalBlock"))
        literal.setInt(8, 1 shl 28)
        literal.setInt(12, 0)
        literal.setPointer(16, CallbackReference.getFunctionPointer(callback))
        literal.setPointer(24, descriptor)
        retainedBlocks.addAll(listOf(callback, descriptor, literal))
        return literal
    }
}

private fun interface RemoteCommandBlock : Callback {
    fun invoke(block: Pointer, event: Pointer): Long
}

private fun interface ArtworkBlock : Callback {
    fun invoke(block: Pointer, size: MediaPlayerSize.ByValue): Pointer?
}

internal class MacMediaSession {
    private val commandPointers = mutableMapOf<DesktopMediaCommand, Pointer>()
    private val commandTargets = mutableMapOf<DesktopMediaCommand, Pointer>()
    private var callbacks: MacMediaCallbacks? = null
    private var lastState: MediaSessionState? = null
    private var artworkUrl: String? = null
    private var artworkImage: Pointer? = null
    private var artworkItem: Pointer? = null
    private var released = false

    fun update(state: MediaSessionState?, callbacks: MacMediaCallbacks) {
        MacObjectiveC.onMain { updateOnMain(state, callbacks) }
    }

    @Synchronized private fun updateOnMain(state: MediaSessionState?, callbacks: MacMediaCallbacks) {
        if (released) return
        this.callbacks = callbacks
        lastState = state
        if (state == null) {
            runCatching { clearNowPlaying() }.onFailure(::reportFailure)
            return
        }
        runCatching {
            current = this
            if (commandPointers.isEmpty()) registerCommands()
            applyEnabledCommands(state.actions)
            publish(state)
        }.onFailure(::reportFailure)
    }

    fun setArtwork(artwork: MediaSessionArtwork?, bytes: ByteArray?) {
        MacObjectiveC.onMain { setArtworkOnMain(artwork, bytes) }
    }

    @Synchronized private fun setArtworkOnMain(artwork: MediaSessionArtwork?, bytes: ByteArray?) {
        if (released) return
        runCatching {
            val (width, height) = mediaArtworkBounds(artwork?.sizes)
            replaceArtwork(artwork?.url, bytes, width, height)
            lastState?.takeIf { it.metadata.artwork.firstOrNull()?.url == artwork?.url }?.let(::publish)
        }.onFailure(::reportFailure)
    }

    fun release() {
        MacObjectiveC.onMain { releaseOnMain() }
    }

    @Synchronized private fun releaseOnMain() {
        if (released) return
        released = true
        if (current === this) current = null
        runCatching {
            clearNowPlaying()
            for ((command, pointer) in commandPointers) {
                val target = commandTargets[command] ?: continue
                MacObjectiveC.messageVoid(pointer, "removeTarget:", target)
                MacObjectiveC.release(target)
            }
            commandPointers.clear()
            commandTargets.clear()
            replaceArtwork(null, null, 0.0, 0.0)
        }.onFailure(::reportFailure)
    }

    @Synchronized private fun handleRemoteCommand(event: Pointer): Long {
        if (released) return StatusNoActionableNowPlayingItem
        val commandPointer = MacObjectiveC.message(event, "command") ?: return StatusCommandFailed
        val command = commandPointers.entries.firstOrNull { it.value == commandPointer }?.key ?: return StatusCommandFailed
        val eventPosition = if (command == DesktopMediaCommand.ChangePosition) {
            MacObjectiveC.messageDouble(event, "positionTime")?.takeIf { it.isFinite() }?.let { (it * 1000.0).roundToLong() }
        } else null
        val seekPhase = if (MacObjectiveC.messageBool(event, "isKindOfClass:", MacObjectiveC.classNamed("MPSeekCommandEvent"))) {
            MediaSeekPhase.of(MacObjectiveC.messageLong(event, "type"))
        } else null
        return dispatchRemoteCommandLocked(command, eventPosition, seekPhase)
    }

    @Synchronized internal fun dispatchRemoteCommand(
        command: DesktopMediaCommand,
        eventPositionMillis: Long?,
        seekPhase: MediaSeekPhase? = null,
    ): Long = dispatchRemoteCommandLocked(command, eventPositionMillis, seekPhase)

    private fun dispatchRemoteCommandLocked(
        command: DesktopMediaCommand,
        eventPositionMillis: Long?,
        seekPhase: MediaSeekPhase?,
    ): Long {
        if (released) return StatusNoActionableNowPlayingItem
        val state = lastState ?: return StatusNoActionableNowPlayingItem
        val intent = mediaCommandIntent(
            command = command,
            playing = state.playing,
            positionMillis = state.position?.positionMillis ?: 0L,
            durationMillis = state.position?.durationMillis,
            eventPositionMillis = eventPositionMillis,
            actions = state.actions,
            seekPhase = seekPhase,
        ) ?: return StatusCommandFailed
        val callbacks = callbacks ?: return StatusNoActionableNowPlayingItem
        when (intent) {
            DesktopMediaIntent.Ignore -> Unit
            DesktopMediaIntent.Play -> callbacks.play()
            DesktopMediaIntent.Pause -> callbacks.pause()
            is DesktopMediaIntent.SeekTo -> callbacks.seekTo(intent.positionMillis)
            DesktopMediaIntent.Next -> callbacks.next()
            DesktopMediaIntent.Previous -> callbacks.previous()
        }
        return StatusSuccess
    }

    private fun registerCommands() {
        MacObjectiveC.loadFrameworks()
        val center = MacObjectiveC.message(MacObjectiveC.classNamed("MPRemoteCommandCenter"), "sharedCommandCenter")
            ?: error("MPRemoteCommandCenter is unavailable")
        MacObjectiveC.autorelease {
            for (command in DesktopMediaCommand.entries) {
                val pointer = MacObjectiveC.message(center, command.selector) ?: continue
                MacObjectiveC.messageVoid(pointer, "setEnabled:", false)
                val target = MacObjectiveC.message(pointer, "addTargetWithHandler:", commandBlock) ?: continue
                MacObjectiveC.messageVoid(target, "retain")
                commandPointers[command] = pointer
                commandTargets[command] = target
            }
        }
    }

    private fun applyEnabledCommands(actions: Set<MediaSessionAction>) {
        val enabled = enabledMediaCommands(actions)
        for ((command, pointer) in commandPointers) {
            MacObjectiveC.messageVoid(pointer, "setEnabled:", command in enabled)
        }
    }

    private fun publish(state: MediaSessionState) {
        val info = desktopNowPlayingInfo(state) ?: run {
            clearNowPlaying()
            return
        }
        MacObjectiveC.autorelease {
            val center = MacObjectiveC.message(MacObjectiveC.classNamed("MPNowPlayingInfoCenter"), "defaultCenter")
                ?: return@autorelease
            val dictionary = MacObjectiveC.message(MacObjectiveC.classNamed("NSMutableDictionary"), "dictionary")
                ?: return@autorelease
            fun put(symbol: String, value: Pointer?) {
                val key = MacObjectiveC.constant(symbol) ?: return
                if (value != null) MacObjectiveC.messageVoid(dictionary, "setObject:forKey:", value, key)
            }
            put("MPMediaItemPropertyTitle", MacObjectiveC.string(info.title))
            info.artist?.takeIf { it.isNotBlank() }?.let { put("MPMediaItemPropertyArtist", MacObjectiveC.string(it)) }
            info.album?.takeIf { it.isNotBlank() }?.let { put("MPMediaItemPropertyAlbumTitle", MacObjectiveC.string(it)) }
            info.durationSeconds?.let { put("MPMediaItemPropertyPlaybackDuration", MacObjectiveC.number(it)) }
            put("MPNowPlayingInfoPropertyElapsedPlaybackTime", MacObjectiveC.number(info.elapsedSeconds))
            put("MPNowPlayingInfoPropertyPlaybackRate", MacObjectiveC.number(info.playbackRate))
            put("MPNowPlayingInfoPropertyMediaType", MacObjectiveC.number(MediaTypeVideo))
            put("MPNowPlayingInfoPropertyIsLiveStream", MacObjectiveC.number(if (info.live) 1L else 0L))
            if (info.artwork != null && info.artwork.url == artworkUrl) artworkItem?.let { put("MPMediaItemPropertyArtwork", it) }
            MacObjectiveC.messageVoid(center, "setNowPlayingInfo:", dictionary)
            MacObjectiveC.messageVoid(center, "setPlaybackState:", desktopPlaybackState(state).rawValue)
        }
    }

    private fun clearNowPlaying() {
        MacObjectiveC.autorelease {
            val center = MacObjectiveC.message(MacObjectiveC.classNamed("MPNowPlayingInfoCenter"), "defaultCenter")
                ?: return@autorelease
            MacObjectiveC.messageVoid(center, "setNowPlayingInfo:", null)
            MacObjectiveC.messageVoid(center, "setPlaybackState:", DesktopPlaybackState.Stopped.rawValue)
        }
        for (pointer in commandPointers.values) MacObjectiveC.messageVoid(pointer, "setEnabled:", false)
    }

    private fun replaceArtwork(url: String?, bytes: ByteArray?, width: Double, height: Double) {
        val oldItem = artworkItem
        artworkUrl = url
        artworkItem = null
        MacObjectiveC.autorelease {
            val image = if (url != null && bytes != null && bytes.isNotEmpty()) createImage(bytes) else null
            showArtwork(image)
            if (image != null) {
                artworkItem = createArtworkItem(width, height)
                if (artworkItem == null) showArtwork(null)
            }
        }
        MacObjectiveC.release(oldItem)
    }

    private fun showArtwork(image: Pointer?) = synchronized(artworkLock) {
        val oldImage = artworkImage
        artworkImage = image
        if (image != null || shownArtwork == oldImage) shownArtwork = image
        MacObjectiveC.release(oldImage)
    }

    private fun createImage(bytes: ByteArray): Pointer? {
        val data = MacObjectiveC.data(bytes) ?: return null
        return MacObjectiveC.message(
            MacObjectiveC.message(MacObjectiveC.classNamed("NSImage"), "alloc"), "initWithData:", data)
    }

    private fun createArtworkItem(width: Double, height: Double): Pointer? {
        val size = MediaPlayerSize.ByValue().apply {
            this.width = width
            this.height = height
        }
        return MacObjectiveC.message(
            MacObjectiveC.message(MacObjectiveC.classNamed("MPMediaItemArtwork"), "alloc"),
            "initWithBoundsSize:requestHandler:", size, artworkBlock)
    }

    private fun reportFailure(failure: Throwable) {
        System.err.println("VIPTV_MEDIA_SESSION: ${failure::class.simpleName}")
    }

    internal fun artworkHandlerBlock(): Pointer = artworkBlock

    private companion object {
        const val StatusSuccess = 0L
        const val StatusNoActionableNowPlayingItem = 110L
        const val StatusCommandFailed = 200L
        const val MediaTypeVideo = 2L

        @Volatile private var current: MacMediaSession? = null
        // MediaPlayer calls the artwork handler on any thread: never hold this lock while waiting on the main thread.
        private val artworkLock = Any()
        private var shownArtwork: Pointer? = null

        private val commandCallback = RemoteCommandBlock { _, event ->
            current?.handleRemoteCommand(event) ?: StatusCommandFailed
        }
        private val artworkCallback = ArtworkBlock { _, _ ->
            synchronized(artworkLock) {
                shownArtwork?.let { MacObjectiveC.message(MacObjectiveC.message(it, "retain"), "autorelease") }
            }
        }
        private val commandBlock: Pointer by lazy { MacObjectiveC.globalBlock(commandCallback, "viptv-media-session") }
        private val artworkBlock: Pointer by lazy { MacObjectiveC.globalBlock(artworkCallback, "viptv-media-session") }
    }
}
