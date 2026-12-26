package org.viptv.app

import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@RunWith(CaseRunner::class)
class CaseRunnerTest {
    private val names = listOf("two words", "1.3", "slash/ed", "with (brackets)")
    private val sizes = listOf(1f, 1.3f)

    @Test @Each("names") fun aCaseMayBeCalledAnything(name: String) = assertTrue(name in names)

    @Test @Each("sizes") fun aCaseIsAnyValue(size: Float) = assertTrue(size in sizes)

    @Test fun everyCaseIsATestOfItsOwn() {
        val tests = CaseRunner(CaseRunnerTest::class.java).description.children.map { it.methodName }
        assertEquals(names.map { "aCaseMayBeCalledAnything[$it]" }, tests.filter { it.startsWith("aCaseMayBeCalledAnything") })
        assertEquals(listOf("aCaseIsAnyValue[1.0]", "aCaseIsAnyValue[1.3]"), tests.filter { it.startsWith("aCaseIsAnyValue") })
    }

    @Test fun noCasesOrTwoWithTheSameNameAreRefused() {
        assertFailsWith<IllegalArgumentException> { namedCases("opens", emptyList<String>()) }
        assertFailsWith<IllegalArgumentException> { namedCases("opens", listOf("Home", "Home")) }
    }
}
