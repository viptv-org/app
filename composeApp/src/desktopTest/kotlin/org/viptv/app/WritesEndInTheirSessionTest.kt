package org.viptv.app

import org.junit.runner.RunWith
import org.viptv.app.features.home.MY_LIST_ROW
import org.viptv.app.state.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@RunWith(CaseRunner::class)
internal class WritesEndInTheirSessionTest {
    internal class Case(val write: LeftWrite) { override fun toString() = write.by }
    private val cases = leftWrites.map(::Case)

    private fun differing(expected: ApplicationState, actual: ApplicationState) = ApplicationState::class.java.declaredFields
        .filterNot { it.isSynthetic || java.lang.reflect.Modifier.isStatic(it.modifiers) || it.name in notCompared }
        .mapNotNull { field ->
            field.isAccessible = true
            val (left, right) = field.get(expected) to field.get(actual)
            "${field.name}: $right instead of $left".takeIf { left != right }
        }

    private val notCompared = setOf("notice", "myListUndo", "continueUndo", "continueNext", "parentSettingsNotice", "listingRules", "listedUnder",
        "listAnswers", "titleVisit", "profilePageSaved", "parentSettingsSaved")

    private fun after(case: Case, steps: WriteViewer.() -> Unit): ApplicationState = WriteViewer(case.write).use { it.steps(); it.state }

    @Test @Each("cases") fun anAnswerAfterAServerChangeEndsInTheSessionItCameFrom(case: Case) {
        var reading = false
        fun WriteViewer.comeBack() { controller.returnToServer(); clock.settle() }
        fun WriteViewer.readAgain() {
            if (reading) { controller.closeParentTitles(); controller.requestQuiet(QuietWork.Refresh) }
            if (!state.addonsLoaded) controller.refreshAddonConfiguration()
            clock.settle()
        }
        val actual = after(case) {
            press()
            reading = state.busy
            controller.changeServer(); clock.settle()
            val other = state
            answer()
            assertEquals(emptyList(), differing(other, state), "drawn into the other session")
            assertEquals(1, landed, "the server got it")
            comeBack()
            if (reading) assertEquals(null, state.parentTitles, "a list read before the write")
            readAgain()
        }
        val expected = after(case) { press(); answer(); controller.changeServer(); clock.settle(); comeBack(); readAgain() }
        assertEquals(emptyList(), differing(expected, actual))
    }

    @Test @Each("cases") fun aProfileSwitchLetsARunningWriteEndFirst(case: Case) {
        fun WriteViewer.change() { controller.navigate(Screen.Profiles); clock.settle(); controller.selectProfile("2"); clock.settle() }
        val expected = after(case) { press(); answer(); change() }
        val actual = after(case) {
            press(); change()
            if (state.mutations.running(MutationKind.Profile)) { answer(); change() } else answer()
            assertEquals(1, landed, "the server got it")
        }
        assertEquals("2", actual.selectedProfile)
        assertEquals(emptyList(), differing(expected, actual))
    }

    @Test @Each("cases") fun aWriteStillRunningAfterAProfileSwitchDrawsNothing(case: Case) {
        fun WriteViewer.change() { controller.navigate(Screen.Profiles); clock.settle(); controller.selectProfile("2"); clock.pass(7.seconds) }
        val expected = after(case) { change(); clock.pass(7.seconds) }
        val actual = after(case) {
            press(); change()
            if (state.mutations.running(MutationKind.Profile)) { answer(); change() } else { answer(); clock.pass(7.seconds) }
        }
        assertEquals("2", actual.selectedProfile)
        assertEquals(emptyList(), differing(expected, actual))
    }

    @Test @Each("cases") fun signingOutLeavesNothingOfARunningWrite(case: Case) {
        val actual = after(case) { press(); controller.signOut(); clock.pass(12.seconds); answer(); clock.pass(1.seconds) }
        assertEquals(emptyList(), differing(ApplicationState(), actual))
    }

    @Test fun theMyListThatComesWithAProfileIsDrawn() = WriteViewer(leftWrites.first()).use { viewer ->
        fun drawn() = viewer.state.home?.rows?.any { it.id == MY_LIST_ROW } to viewer.state.favoriteKeys
        assertEquals(true to emptySet(), drawn(), "after signing in")
        viewer.controller.navigate(Screen.Profiles); viewer.clock.settle()
        viewer.controller.selectProfile("2"); viewer.clock.settle()
        assertEquals("2", viewer.state.selectedProfile)
        assertEquals(true to emptySet(), drawn(), "after a profile switch")
    }
}
