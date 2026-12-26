package org.viptv.app

import org.junit.Test
import org.junit.runners.BlockJUnit4ClassRunner
import org.junit.runners.model.FrameworkMethod

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Each(val cases: String)

internal fun namedCases(test: String, cases: Iterable<*>): Map<String, Any> {
    val named = cases.map { "$test[$it]" to requireNotNull(it) }
    require(named.isNotEmpty()) { "$test has no cases" }
    require(named.distinctBy { it.first }.size == named.size) { "two cases of $test share a name: ${named.map { it.first }}" }
    return named.toMap()
}

class CaseRunner(type: Class<*>) : BlockJUnit4ClassRunner(type) {
    private class Case(method: FrameworkMethod, private val title: String, private val value: Any) : FrameworkMethod(method.method) {
        override fun getName() = title
        override fun invokeExplosively(target: Any?, vararg params: Any?): Any? = super.invokeExplosively(target, value)
        override fun equals(other: Any?) = other is Case && other.method == method && other.title == title
        override fun hashCode() = title.hashCode()
    }

    override fun computeTestMethods(): List<FrameworkMethod> = super.computeTestMethods().flatMap { method ->
        val each = method.getAnnotation(Each::class.java) ?: return@flatMap listOf(method)
        namedCases(method.name, casesIn(each.cases)).map { (name, value) -> Case(method, name, value) }
    }

    private fun casesIn(property: String): Iterable<*> {
        val type = testClass.javaClass
        return type.getDeclaredField(property).apply { isAccessible = true }.get(type.getDeclaredConstructor().newInstance()) as Iterable<*>
    }

    override fun validateTestMethods(errors: MutableList<Throwable>) = testClass.getAnnotatedMethods(Test::class.java).forEach { method ->
        method.validatePublicVoid(false, errors)
        val expected = if (method.getAnnotation(Each::class.java) == null) 0 else 1
        if (method.method.parameterCount != expected) errors += Exception("${method.name} must take $expected parameters")
    }
}
