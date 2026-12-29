package org.viptv.app.flow

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.Density
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import org.viptv.app.components.InputSurface
import org.viptv.app.components.bindsActivationKeys
import org.viptv.app.semanticsLabel
import org.viptv.app.semanticsNodes
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

internal class FlowHandle<S, I, F>(
    val state: StateFlow<S>,
    val send: (I) -> Unit,
    val observe: (F) -> Unit,
    val close: () -> Unit,
)

internal class FlowRig<S, I, F, E>(
    val open: (scope: CoroutineScope, clock: FlowClock, effect: (E) -> Unit) -> FlowHandle<S, I, F>,
    val skin: @Composable (surface: SkinSurface, state: S, send: (I) -> Unit) -> Unit,
) {
    fun run(surface: SkinSurface, script: FlowScript<S, F, E>): List<String> = SkinScene(this, surface).use { it.play(script) }

    fun assertParity(script: FlowScript<S, F, E>, surfaces: List<SkinSurface> = SurfaceMatrix.player) {
        val traces = surfaces.associateWith { run(it, script) }
        val (reference, expected) = traces.entries.first()
        traces.forEach { (surface, trace) ->
            assertEquals(expected.joinToString("\n"), trace.joinToString("\n"),
                "${surface.name} must answer the script exactly as ${reference.name} does")
        }
    }

    fun assertDrawsEveryState(states: List<S>, surfaces: List<SkinSurface> = SurfaceMatrix.player) {
        surfaces.forEach { surface ->
            states.forEach { state ->
                val nodes = still(surface, state) { scene -> scene.semanticsNodes() }
                val drawn = nodes.filter { it.size.width > 0 && it.size.height > 0 && it.semanticsLabel() != "unlabelled" }
                assertTrue(drawn.isNotEmpty(), "${surface.name} draws nothing for $state")
            }
        }
    }

    fun renderEveryState(states: List<Pair<String, S>>, dir: File, surfaces: List<SkinSurface> = SurfaceMatrix.player) {
        dir.mkdirs()
        surfaces.forEach { surface ->
            states.forEach { (name, state) ->
                still(surface, state) { scene ->
                    scene.render(SETTLE_FRAMES * FRAME_NANOS).use { image ->
                        image.encodeToData()!!.use { File(dir, "${surface.fileName}-$name.png").writeBytes(it.bytes) }
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun <T> still(surface: SkinSurface, state: S, read: (ImageComposeScene) -> T): T {
        val scene = ImageComposeScene(surface.width, surface.height, Density(surface.density)) {
            SkinFrame(surface) { skin(surface, state) {} }
        }
        return try {
            repeat(SETTLE_FRAMES) { scene.render(it * FRAME_NANOS).close() }
            read(scene)
        } finally { scene.close() }
    }
}

private const val FRAME_NANOS = 16_666_667L
private const val SETTLE_FRAMES = 8

private val SkinSurface.fileName get() = name.lowercase().replace(' ', '-')

@Composable
private fun SkinFrame(surface: SkinSurface, content: @Composable () -> Unit) {
    ViptvTheme(surface.television, pointer = surface.pointer, activationKeys = surface.input.bindsActivationKeys) {
        Box(Modifier.fillMaxSize().background(Palette.background)) { content() }
    }
}

@OptIn(ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)
private class SkinScene<S, I, F, E>(rig: FlowRig<S, I, F, E>, private val surface: SkinSurface) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val clock = SceneFlowClock()
    private val effects = mutableListOf<E>()
    private val handle = rig.open(scope, clock) { effects += it }
    private val back = DirectNavigationEventInput()
    private var frame = 0L
    private var unchecked = 0
    private var traced = 0

    private val scene = ImageComposeScene(surface.width, surface.height, Density(surface.density)) {
        val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
        DisposableEffect(dispatcher) { dispatcher.addInput(back); onDispose { dispatcher.removeInput(back) } }
        clock.Drive()
        SkinFrame(surface) {
            val state by handle.state.collectAsState()
            rig.skin(surface, state, handle.send)
        }
    }

    fun play(script: FlowScript<S, F, E>): List<String> {
        val trace = mutableListOf<String>()
        frames(SETTLE_FRAMES)
        script.steps.forEach { step ->
            @Suppress("UNCHECKED_CAST")
            when (step) {
                is ScriptStep.Facts<*> -> { step.facts.forEach { handle.observe(it as F) }; frames(1) }
                is ScriptStep.Press -> press(step.input)
                is ScriptStep.Advance -> advance(step.millis)
                is ScriptStep.Expect<*> -> {
                    val state = handle.state.value
                    if (!(step as ScriptStep.Expect<S>).check(state)) fail("${surface.name}: expected ${step.what}, the flow is $state")
                }
                is ScriptStep.ExpectEffects<*> -> {
                    assertEquals(step.effects, effects.drop(unchecked), "${surface.name}: effects after ${trace.lastOrNull()}")
                    unchecked = effects.size
                }
            }
            if (step !is ScriptStep.Expect<*> && step !is ScriptStep.ExpectEffects<*>) {
                trace += "$step -> ${handle.state.value} ${effects.drop(traced)}"
                traced = effects.size
            }
        }
        handle.close()
        assertEquals(emptyList(), scope.coroutineContext.job.children.toList(), "${surface.name}: closing the flow leaves no child job")
        return trace
    }

    private fun frames(count: Int) = repeat(count) { scene.render(frame++ * FRAME_NANOS).close() }

    private fun advance(millis: Long) {
        val target = clock.nowMillis() + millis
        while (clock.nowMillis() < target) frames(1)
    }

    private fun press(input: SkinInput) {
        when (input) {
            is SkinInput.Activate -> {
                val node = target(input.label)
                if (surface.television) {
                    val focus = node.config.getOrElseNullable(SemanticsActions.RequestFocus) { null }?.action
                        ?: fail("${surface.name}: \"${input.label}\" cannot take D-pad focus")
                    focus()
                }
                frames(1)
                if (surface.television) key(Key.DirectionCenter)
                else {
                    val at = node.boundsInRoot.center
                    val type = if (surface.input == InputSurface.Touch) PointerType.Touch else PointerType.Mouse
                    scene.sendPointerEvent(PointerEventType.Press, at, type = type)
                    scene.sendPointerEvent(PointerEventType.Release, at, type = type)
                }
            }
            is SkinInput.Navigate -> {
                frames(1)
                if (surface.input != InputSurface.Touch) key(when (input.direction) {
                    Direction.Up -> Key.DirectionUp
                    Direction.Down -> Key.DirectionDown
                    Direction.Left -> Key.DirectionLeft
                    Direction.Right -> Key.DirectionRight
                })
            }
            SkinInput.Back -> {
                frames(1)
                when (surface.input) {
                    InputSurface.Television -> key(Key.Back, orElse = back::backCompleted)
                    InputSurface.Desktop -> key(Key.Escape, orElse = back::backCompleted)
                    InputSurface.Touch, InputSurface.Browser -> back.backCompleted()
                }
            }
        }
        frames(2)
    }

    private fun key(key: Key, orElse: () -> Unit = {}) {
        if (!scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))) orElse()
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
    }

    private fun target(label: String): SemanticsNode {
        val nodes = scene.semanticsNodes()
        return nodes.singleOrNull { it.config.contains(SemanticsActions.OnClick) && it.semanticsLabel() == label }
            ?: fail("${surface.name}: no single control \"$label\" among ${nodes.filter { it.config.contains(SemanticsActions.OnClick) }.map { it.semanticsLabel() }}")
    }

    override fun close() { scene.close(); scope.cancel() }
}
