package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule
import org.viptv.app.features.remote.RemoteHeaderButton
import org.viptv.app.features.remote.TvRemoteOverlay
import org.viptv.app.features.remote.VizioRemoteEngine
import org.viptv.app.features.settings.VizioPairProblem
import org.viptv.app.features.settings.VizioPairResult
import org.viptv.app.features.settings.VizioPairStart
import org.viptv.app.features.settings.VizioSetupEngine
import org.viptv.app.features.settings.VizioTv
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.VizioControllerOutput
import org.viptv.engine.wire.VizioControllerOutputKind
import org.viptv.engine.wire.VizioFailure
import org.viptv.engine.wire.VizioFailureKind
import org.viptv.engine.wire.VizioPairingChallenge
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class)
class TvRemoteSheetUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val tv = VizioTv("Living Room", "https://192.168.1.20:7345")
    private val bedroom = VizioTv("Bedroom", "https://192.168.1.21:7345", "V4K55X-0804")

    private class FakeEngine(vararg outputs: VizioControllerOutput) : VizioRemoteEngine {
        val operations = RecordedList<Pair<String, JsonObject>>()
        private val queue = ArrayDeque(outputs.toList())
        override suspend fun run(operation: String, input: JsonObject): VizioControllerOutput {
            operations += operation to input
            return if (queue.isEmpty()) complete() else queue.removeFirst()
        }
        override fun close() = Unit
        fun keys(key: String) = operations.filter { it.first == "key" && it.second["key"]?.jsonPrimitive?.content == key }.map { it.second }
    }

    private class FakeSetup(
        private val probed: VizioTv? = null,
        private val refreshFn: (VizioTv) -> VizioTv? = { null },
        private val relocated: suspend () -> VizioTv? = { null },
    ) : VizioSetupEngine {
        val refreshed = RecordedList<VizioTv>()
        val probedOrigins = RecordedList<String>()
        override suspend fun search(limit: Int, onResult: (VizioTv) -> Unit) = Unit
        override suspend fun probe(origin: String): VizioTv? { probedOrigins += origin; return probed }
        override suspend fun refresh(tv: VizioTv): VizioTv? { refreshed += tv; return refreshFn(tv) }
        override suspend fun beginPair(tv: VizioTv): VizioPairStart = VizioPairStart.Failed(VizioPairProblem.Unreachable)
        override suspend fun finishPair(tv: VizioTv, challenge: VizioPairingChallenge, pin: String): VizioPairResult = VizioPairResult.Paired
        override suspend fun cancelPair(tv: VizioTv) = Unit
        override suspend fun unpair(tv: VizioTv) = Unit
        override suspend fun relocate(tv: VizioTv, moved: (VizioTv) -> Boolean) = relocated()?.let(moved) ?: false
    }

    @Test fun theRemoteLooksForATvThatMovedAndConnectsAtItsNewAddress() {
        val moved = tv.copy(origin = "https://192.168.1.44:7345")
        val found = CompletableDeferred<VizioTv?>()
        val setup = FakeSetup { found.await() }
        val opened = mutableListOf<String>()
        var current by mutableStateOf(tv)
        val scene = scene(390, 844) { scope ->
            val shown = current
            TvRemoteOverlay(shown, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}, setupEngine = setup,
                onMoveDevice = { from, to -> assertEquals(tv, from); current = to; true }) {
                opened += shown.origin
                if (shown == tv) FakeEngine(error(VizioFailureKind.TRANSPORT)) else FakeEngine()
            }
        }
        val probe = Probe(scene)
        try {
            probe.await("the search") { probe.has("Looking for Living Room…") }
            assertTrue(probe.has("It didn't answer at its last address. Checking your Wi-Fi for it."), probe.texts().toString())
            assertFalse(probe.has("Can't reach Living Room"), probe.texts().toString())
            assertFalse(probe.enabled("Try again"), "The search is already running")
            assertTrue(probe.enabled("Pair again"))
            found.complete(moved)
            probe.await("the connected remote") { probe.has("Watch VIPTV on this TV") && probe.has("OK") }
            assertEquals(listOf(tv.origin, moved.origin), opened)
        } finally { scene.close() }
    }

    @Test fun aSearchThatFindsNothingSaysHowToReachTheTvAndMovesNoButton() {
        val found = CompletableDeferred<VizioTv?>()
        val setup = FakeSetup { found.await() }
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}, setupEngine = setup) {
                FakeEngine(error(VizioFailureKind.TRANSPORT))
            }
        }
        val probe = Probe(scene)
        try {
            probe.await("the search") { probe.has("Looking for Living Room…") }
            val buttons = listOf("Try again", "Pair again", "More controls")
            val whileLooking = buttons.map(probe::bounds)
            found.complete(null)
            probe.await("the offline card") { probe.has("Can't reach Living Room") }
            assertTrue(probe.enabled("Try again"))
            assertEquals(whileLooking, buttons.map(probe::bounds))
        } finally { scene.close() }
    }

    @Test fun aDeviceAtTheOldAddressDoesNotRenameTheTv() {
        val renamed = mutableListOf<VizioTv>()
        val setup = FakeSetup(probed = bedroom.copy(origin = tv.origin))
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}, setupEngine = setup,
                onUpdateDevice = { renamed += it }) { FakeEngine(error(VizioFailureKind.TRANSPORT)) }
        }
        val probe = Probe(scene)
        try {
            probe.await("the offline card") { probe.has("Can't reach Living Room") }
            assertTrue(renamed.isEmpty(), "Only the TV that holds the pin may change the entry: $renamed")
        } finally { scene.close() }
    }

    @Test fun refreshKeepsTheEntryWhenAnotherVizioHasItsAddress() {
        val updated = mutableListOf<VizioTv>()
        val setup = FakeSetup(probed = VizioTv("Guest Room", tv.origin, "V4K65X"), refreshFn = { null })
        var devices by mutableStateOf(listOf(tv, bedroom))
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}, devices = devices,
                setupEngine = setup,
                onUpdateDevice = { found ->
                    updated += found
                    devices = devices.map { if (it.origin == found.origin) found else it }
                }) { FakeEngine(error(VizioFailureKind.TRANSPORT)) }
        }
        val probe = Probe(scene)
        try {
            probe.await("the offline card") { probe.has("Can't reach Living Room") }
            probe.click("Living Room")
            probe.await("the device picker") { probe.has("Paired devices") && probe.has("Bedroom") }
            probe.click("Refresh")
            probe.await("the offline row") { probe.has("Offline") }
            assertTrue(probe.has("Living Room"), probe.texts().toString())
            assertFalse(probe.has("Guest Room"), probe.texts().toString())
            assertTrue(updated.isEmpty(), "Another TV must not change the entry: $updated")
            assertEquals(listOf(tv, bedroom), devices)
            assertEquals(listOf(tv, bedroom), setup.refreshed.toList())
            assertTrue(setup.probedOrigins.isEmpty(), "Refresh must not probe without the pin")
        } finally { scene.close() }
    }

    @Test fun refreshUpdatesTheEntryFromTheTvThatHoldsThePin() {
        val refreshed = tv.copy(name = "Living Room 65", model = "V4K65X")
        val setup = FakeSetup(refreshFn = { if (it.origin == tv.origin) refreshed else null })
        var devices by mutableStateOf(listOf(tv))
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}, devices = devices,
                setupEngine = setup,
                onUpdateDevice = { found -> devices = devices.map { if (it.origin == found.origin) found else it } }) {
                FakeEngine(error(VizioFailureKind.TRANSPORT))
            }
        }
        val probe = Probe(scene)
        try {
            probe.await("the offline card") { probe.has("Can't reach Living Room") }
            probe.click("Living Room")
            probe.await("the device picker") { probe.has("Paired devices") }
            probe.click("Refresh")
            probe.await("the refreshed row") { probe.has("Living Room 65") && probe.has("V4K65X") }
            assertEquals(listOf(tv), setup.refreshed.toList())
            assertEquals(listOf(refreshed), devices)
        } finally { scene.close() }
    }

    @Test fun theOnlineRemoteRefreshesTheNameOnlyThroughThePinnedCheck() {
        val refreshed = tv.copy(name = "Living Room 65", model = "V4K65X")
        val updates = mutableListOf<VizioTv>()
        val setup = FakeSetup(refreshFn = { if (it.origin == tv.origin) refreshed else null })
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}, setupEngine = setup,
                onUpdateDevice = { updates += it }) { FakeEngine() }
        }
        val probe = Probe(scene)
        try {
            probe.await("the pinned name refresh") { updates.isNotEmpty() }
            assertEquals(listOf(refreshed), updates)
            assertEquals(listOf(tv), setup.refreshed.toList())
            assertTrue(setup.probedOrigins.isEmpty(), "The online name refresh must not probe without the pin")
        } finally { scene.close() }
    }

    @Test fun theSheetShowsEveryControlAndSendsKeysOnceOnline() {
        val engine = FakeEngine()
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the connected sheet") { probe.has("Vizio TV") }
            assertTrue(probe.has("Living Room"), probe.texts().toString())
            assertTrue(probe.has("Watch VIPTV on this TV"), probe.texts().toString())
            for (control in listOf("Netflix", "YouTube", "Prime", "Hulu", "Input", "Menu", "Home", "Play", "More", "OK")) {
                assertTrue(probe.has(control), "missing $control in ${probe.texts()}")
            }
            for (control in listOf("Back", "Mute", "Volume up", "Volume down")) {
                assertTrue(control in probe.contents(), "missing $control in ${probe.contents()}")
            }
            probe.click("OK")
            probe.await("the OK key") { engine.keys("OK").isNotEmpty() }
            probe.frames()
            assertEquals(listOf<String?>(null), engine.keys("OK").map { it["action"]?.jsonPrimitive?.content })
        } finally { scene.close() }
    }

    @Test fun holdingAKeySendsKeyDownThenKeyUp() {
        val engine = FakeEngine()
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the connected sheet") { probe.has("Vizio TV") }
            val at = probe.center("OK")
            scene.sendPointerEvent(PointerEventType.Press, at)
            probe.await("the OK key down") { engine.keys("OK").isNotEmpty() }
            scene.sendPointerEvent(PointerEventType.Release, at)
            probe.await("the OK key up") { engine.keys("OK").size == 2 }
            assertEquals(listOf<String?>("KEYDOWN", "KEYUP"), engine.keys("OK").map { it["action"]?.jsonPrimitive?.content })
        } finally { scene.close() }
    }

    @Test fun everyHoldKeyLightsUpOnHoverAndPressAndTapsOnce() {
        for (pointer in listOf(true, false)) {
            val engine = FakeEngine()
            val scene = scene(390, 844, pointer) { scope ->
                TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}) { engine }
            }
            val probe = Probe(scene)
            try {
                probe.await("the connected sheet") { probe.has("Vizio TV") }
                for ((label, key) in holdKeys) {
                    val bounds = probe.bounds(label)
                    assertTrue(bounds.width >= 44f && bounds.height >= 44f, "$label is at least the minimum tap target: $bounds")
                    val rest = probe.pixels(bounds)
                    if (pointer) {
                        scene.sendPointerEvent(PointerEventType.Move, bounds.center)
                        assertNotEquals(rest, probe.pixels(bounds), "$label lights up under the pointer")
                    }
                    scene.sendPointerEvent(PointerEventType.Press, bounds.center)
                    assertNotEquals(rest, probe.pixels(bounds), "$label shows the press (pointer=$pointer)")
                    scene.sendPointerEvent(PointerEventType.Release, bounds.center)
                    probe.await("the $key key") { engine.keys(key).isNotEmpty() }
                    probe.frames()
                    assertEquals(listOf<String?>(null), engine.keys(key).map { it["action"]?.jsonPrimitive?.content }, "$label taps once")
                    if (pointer) scene.sendPointerEvent(PointerEventType.Move, androidx.compose.ui.geometry.Offset(1f, 843f))
                    probe.frames()
                }
            } finally { scene.close() }
        }
    }

    @Test fun aTapAfterAHoldStillSendsOneKeyPress() {
        val engine = FakeEngine()
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the connected sheet") { probe.has("Vizio TV") }
            val at = probe.center("OK")
            scene.sendPointerEvent(PointerEventType.Press, at)
            probe.await("the OK key down") { engine.keys("OK").isNotEmpty() }
            scene.sendPointerEvent(PointerEventType.Release, at)
            probe.await("the OK key up") { engine.keys("OK").size == 2 }
            scene.sendPointerEvent(PointerEventType.Press, at)
            scene.sendPointerEvent(PointerEventType.Release, at)
            probe.await("the OK key press") { engine.keys("OK").size == 3 }
            probe.frames()
            assertEquals(listOf<String?>("KEYDOWN", "KEYUP", null), engine.keys("OK").map { it["action"]?.jsonPrimitive?.content })
        } finally { scene.close() }
    }

    @Test fun anUnreachableTvShowsTheOfflineCard() {
        val engine = FakeEngine(error(VizioFailureKind.TRANSPORT))
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the offline card") { probe.has("Can't reach Living Room") }
            assertTrue(probe.has("Turn the TV on and check it's on the same Wi-Fi as this phone."), probe.texts().toString())
            assertTrue(probe.has("Try again"), probe.texts().toString())
            assertTrue(probe.has("Pair again"), probe.texts().toString())
            assertFalse(probe.has("Watch VIPTV on this TV"), probe.texts().toString())
        } finally { scene.close() }
    }

    @Test fun aRefusedLaunchSaysSoInsteadOfDoingNothing() {
        val engine = FakeEngine(complete(), error(VizioFailureKind.INVALIDPARAMETER), error(VizioFailureKind.INVALIDPARAMETER))
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the connected sheet") { probe.has("Vizio TV") }
            probe.click("Watch VIPTV on this TV")
            probe.await("the launch failure") { probe.has("The TV didn't open VIPTV. Try again.") }
            assertEquals(3, engine.operations.size, engine.operations.toString())
        } finally { scene.close() }
    }

    @Test fun aRemoteWithoutAServerExplainsItCannotOpenTheTv() {
        val engine = FakeEngine()
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "", false, {}, scope, {}) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the connected sheet") { probe.has("Vizio TV") }
            assertTrue(probe.has("Sign in to your server to open VIPTV on the TV."), probe.texts().toString())
            assertFalse(probe.has("Watch VIPTV on this TV"), probe.texts().toString())
        } finally { scene.close() }
    }

    @Test fun pairAgainFromTheOfflineCardInvokesTheRecovery() {
        val engine = FakeEngine(error(VizioFailureKind.TRANSPORT))
        var paired = 0
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}, onPairAgain = { paired++ }) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the offline card") { probe.has("Can't reach Living Room") }
            probe.click("Pair again")
            assertEquals(1, paired)
        } finally { scene.close() }
    }

    @Test fun swipeModeLivesInMoreAndReplacesTheDpad() {
        val engine = FakeEngine()
        val swipe = mutableStateOf(false)
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", swipe.value, { swipe.value = it }, scope, {}) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the connected sheet") { probe.has("Vizio TV") }
            probe.click("More")
            probe.await("the more panel") { probe.has("More controls") }
            probe.click("Swipe")
            probe.click("Done")
            probe.await("the touchpad") { probe.has("Swipe to move · Tap for OK") }
        } finally { scene.close() }
    }

    @Test fun anAppTileLaunchesItsVizioConfig() {
        val engine = FakeEngine()
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the connected sheet") { probe.has("Vizio TV") }
            probe.click("Netflix")
            probe.await("the Netflix launch") { engine.operations.any { it.first == "launchApp" && it.second["appId"]?.jsonPrimitive?.content == "1" && it.second["nameSpace"]?.jsonPrimitive?.content == "3" } }
        } finally { scene.close() }
    }

    @Test fun primeUsesTheChipsetPayload() {
        val engine = FakeEngine()
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(bedroom.copy(chipset = "MT5586"), "https://example.invalid/tv/?platform=vizio", false, {}, scope, {}) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the connected sheet") { probe.has("V4K55X-0804") }
            probe.click("Prime")
            probe.await("the Prime launch") { engine.operations.any { it.first == "launchApp" && it.second["appId"]?.jsonPrimitive?.content == "3" && it.second["nameSpace"]?.jsonPrimitive?.content == "3" } }
        } finally { scene.close() }
    }

    @Test fun theHeaderOpensThePickerAndSelectingSwitchesTheTv() {
        val engine = FakeEngine()
        var selected: VizioTv? = null
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {},
                devices = listOf(tv, bedroom), onSelectDevice = { selected = it }) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the connected sheet") { probe.has("Vizio TV") }
            probe.click("Living Room")
            probe.await("the device picker") { probe.has("Paired devices") && probe.has("Bedroom") }
            probe.click("Bedroom")
            assertEquals("Bedroom", selected?.name)
        } finally { scene.close() }
    }

    @Test fun deviceDetailsOfferForget() {
        val engine = FakeEngine()
        var forgotten: VizioTv? = null
        val scene = scene(390, 844) { scope ->
            TvRemoteOverlay(tv, "https://example.invalid/tv/?platform=vizio", false, {}, scope, {},
                devices = listOf(tv, bedroom), onForgetDevice = { forgotten = it }) { engine }
        }
        val probe = Probe(scene)
        try {
            probe.await("the connected sheet") { probe.has("Vizio TV") }
            probe.click("Living Room")
            probe.await("the device picker") { probe.has("Paired devices") }
            probe.clickContent("About Bedroom")
            probe.await("the details") { probe.has("Address") }
            probe.click("Forget")
            assertEquals("Bedroom", forgotten?.name)
        } finally { scene.close() }
    }

    @Test fun theHeaderTipPointsAtTheRemoteAndDismisses() {
        var dismissed = 0
        var opened = 0
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                RemoteHeaderButton("Living Room", showTip = true, dismissTip = { dismissed++ }, open = { opened++ })
            } }
        }
        val probe = Probe(scene)
        try {
            probe.frames(8)
            assertTrue(probe.has("Your TV remote"), probe.texts().toString())
            assertTrue(probe.has("It stays up here on Home, Live and My List. Turn it off in Settings › Watch on TV."), probe.texts().toString())
            probe.click("Got it")
            assertEquals(1, dismissed)
            probe.clickContent("TV remote: Living Room")
            assertEquals(1, opened)
        } finally { scene.close() }
    }

    private val holdKeys = listOf("Up" to "UP", "Down" to "DOWN", "Left" to "LEFT", "Right" to "RIGHT", "OK" to "OK",
        "Menu" to "MENU", "Home" to "HOME", "Back" to "BACK", "Volume down" to "VOL_DOWN", "Volume up" to "VOL_UP")

    private fun scene(width: Int, height: Int, pointer: Boolean = false, content: @Composable (kotlinx.coroutines.CoroutineScope) -> Unit): ImageComposeScene =
        ImageComposeScene(width, height, Density(1f)) {
            ViptvTheme(pointer = pointer) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                content(scope)
            } }
        }

    private class Probe(val scene: ImageComposeScene) {
        private var frame = 0L
        fun frames(count: Int = 20) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        fun texts() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
        fun contents() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        fun has(value: String) = value in texts()
        fun enabled(value: String) = !assertNotNull(action(value), "No clickable \"$value\" in ${texts()}").config.contains(SemanticsProperties.Disabled)
        private fun action(value: String) = nodes().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true
        }
        private fun contentAction(value: String) = nodes().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(value) == true
        }
        fun bounds(value: String) = assertNotNull(action(value) ?: contentAction(value), "No clickable \"$value\" in ${texts()} ${contents()}").boundsInRoot
        fun pixels(bounds: androidx.compose.ui.geometry.Rect): List<Int> {
            frames(12)
            val bitmap = scene.render(frame++ * 16_666_667L).use { org.jetbrains.skia.Bitmap.makeFromImage(it) }
            return (bounds.top.toInt() until bounds.bottom.toInt()).flatMap { y ->
                (bounds.left.toInt() until bounds.right.toInt()).map { x -> bitmap.getColor(x, y) }
            }
        }
        fun center(value: String) = assertNotNull(action(value), "No clickable \"$value\" in ${texts()}").boundsInRoot.center
        fun click(value: String) {
            frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame, click = { node ->
                assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke(), "Could not click \"$value\"")
            }) { action(value) }
            frames()
        }
        fun clickContent(value: String) {
            frame = scene.clickWhenReady(what = "clickable content '$value'", from = frame, click = { node ->
                assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke(), "Could not click content \"$value\"")
            }) { contentAction(value) }
            frames()
        }
        fun await(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(timeout = 10.seconds, from = frame, what = what, condition = condition)
            frames()
        }
    }
}

private fun complete() = VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null, null, null, false)

private fun error(kind: VizioFailureKind) = VizioControllerOutput(
    VizioControllerOutputKind.ERROR, null, null, null,
    VizioFailure(kind, "failed", false, null), false,
)
