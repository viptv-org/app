package org.viptv.app.flow

internal enum class Direction { Up, Down, Left, Right }

internal sealed interface SkinInput {
    data class Activate(val label: String) : SkinInput
    data class Navigate(val direction: Direction) : SkinInput
    data object Back : SkinInput
}

internal sealed interface ScriptStep<in S, out F, out E> {
    class Facts<F>(val facts: List<F>) : ScriptStep<Any?, F, Nothing> {
        override fun toString() = "facts $facts"
    }
    class Press(val input: SkinInput) : ScriptStep<Any?, Nothing, Nothing> {
        override fun toString() = "press $input"
    }
    class Advance(val millis: Long) : ScriptStep<Any?, Nothing, Nothing> {
        override fun toString() = "advance $millis ms"
    }
    class Expect<S>(val what: String, val check: (S) -> Boolean) : ScriptStep<S, Nothing, Nothing> {
        override fun toString() = "expect $what"
    }
    class ExpectEffects<E>(val effects: List<E>) : ScriptStep<Any?, Nothing, E> {
        override fun toString() = "expect effects $effects"
    }
}

internal class FlowScript<S, F, E>(val steps: List<ScriptStep<S, F, E>>)

internal class FlowScriptBuilder<S, F, E> {
    private val steps = mutableListOf<ScriptStep<S, F, E>>()

    fun facts(vararg facts: F) { steps += ScriptStep.Facts(facts.toList()) }
    fun press(input: SkinInput) { steps += ScriptStep.Press(input) }
    fun activate(label: String) = press(SkinInput.Activate(label))
    fun navigate(direction: Direction) = press(SkinInput.Navigate(direction))
    fun back() = press(SkinInput.Back)
    fun advance(millis: Long) { steps += ScriptStep.Advance(millis) }
    fun expect(what: String, check: (S) -> Boolean) { steps += ScriptStep.Expect(what, check) }
    fun expectEffects(vararg effects: E) { steps += ScriptStep.ExpectEffects(effects.toList()) }

    fun build() = FlowScript(steps.toList())
}

internal fun <S, F, E> flowScript(build: FlowScriptBuilder<S, F, E>.() -> Unit): FlowScript<S, F, E> =
    FlowScriptBuilder<S, F, E>().apply(build).build()
