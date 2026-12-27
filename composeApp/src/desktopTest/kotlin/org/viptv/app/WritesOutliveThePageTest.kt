package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import org.junit.runner.RunWith
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.state.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(CaseRunner::class)
internal class WritesOutliveThePageTest {
    internal class Case(val write: LeftWrite) { override fun toString() = write.by }
    private val cases = leftWrites.map(::Case)

    private val ways: Map<String, ApplicationController.() -> Unit> = mapOf(
        "Back" to { navigateBack() }, "Home" to { navigate(Screen.Home) }, "Movies" to { navigate(Screen.Movies) },
        "My List" to { navigate(Screen.Library) }, "a title" to { open(RetryServer().card("movie", 5)) })

    private fun everyWay(case: Case, check: WriteViewer.(String) -> List<String>) {
        val wrong = ways.keys.mapNotNull { way ->
            WriteViewer(case.write).use { viewer -> viewer.press(); viewer.check(way).takeIf { it.isNotEmpty() }?.let { "$way: ${it.joinToString()}" } }
        }
        assertEquals(emptyList(), wrong)
    }

    @Test @Each("cases") fun aWriteReachesTheServerWhenTheViewerLeavesThePage(case: Case) = everyWay(case) { way ->
        ways.getValue(way)(controller); clock.settle()
        val left = state
        answer()
        problems(expected = 1) + listOfNotNull(
            "the late answer moved the viewer from ${left.screen} to ${state.screen}".takeIf { state.screen != left.screen },
            "the late answer changed the way back".takeIf { state.navBack.map { it.screen } != left.navBack.map { it.screen } },
            "it says ${state.notice?.text}".takeIf { state.notice?.target != null })
    }

    @Test @Each("cases") fun aWriteRefusedAfterTheViewerLeftSaysSoWhereTheyAre(case: Case) = everyWay(case) { way ->
        refused = true
        val asked = state.screen
        ways.getValue(way)(controller); clock.settle()
        val left = state
        answer()
        problems(expected = 0) + listOfNotNull(
            "the viewer went from ${left.screen} to ${state.screen}".takeIf { state.screen != left.screen },
            "nothing says that it failed".takeIf { state.notice?.text?.startsWith("Could") != true && (state.screen != asked || !saidBesideTheControl) })
    }

    private fun held(by: String, open: (ApplicationController.() -> Unit)? = null, press: (ApplicationController.() -> Unit)? = null, check: WriteViewer.() -> Unit) {
        val write = leftWrites.first { it.by == by }
        WriteViewer(LeftWrite(by, write.ask, write.answers, write.saved, open ?: write.open, press ?: write.press)).use(check)
    }

    private fun ApplicationController.subtitleSize(scale: Double) = updatePreferences(ProfilePreferences(subtitle_font_scale = scale), "Size")

    @Test fun ofTwoSettingsSavedInARowTheLastOneIsKept() = held("updatePreferences", press = { subtitleSize(1.5) }) {
        press()
        controller.navigate(Screen.Movies); clock.settle()
        controller.subtitleSize(2.0); clock.settle()
        answer()
        assertEquals(listOf(1.5, 2.0), bodies.map { Regex(""""subtitle_font_scale":([\d.]+)""").find(it)!!.groupValues[1].toDouble() })
        assertEquals(emptyList(), problems(expected = 2))
    }

    @Test fun aStarPressedWhileTheTitleStillLoadsIsSaved() = held("toggleFavorite", open = {}) {
        val reads = CompletableDeferred<Unit>().also { opening = it }
        controller.open(firstCard); clock.settle()
        press()
        controller.navigateBack(); clock.settle()
        reads.complete(Unit); answer()
        assertEquals(emptyList(), problems(expected = 1))
    }

    @Test fun aFavouriteChannelIsSavedWhenHomeIsRefreshed() = held("toggleLiveFavorite") {
        press()
        controller.navigate(Screen.Home); clock.settle()
        controller.refresh(); clock.settle()
        answer()
        assertEquals(emptyList(), problems(expected = 1))
        assertEquals(setOf("channel-0"), state.liveFavorites)
    }

    @Test fun everyWriteIsHeldAndLeftHere() {
        val root = File("src/commonMain/kotlin/org/viptv/app/state")
        assertTrue(root.isDirectory, "run from the composeApp module: ${root.absolutePath}")
        val declared = Regex("""(?m)^(?:[a-z]+ )*fun (?:<[^>]+> )?ApplicationController\.(\w+)\(""")
        val writes = Regex("""\b(?:mutate|profileMutation|profileEdit|enqueuePreferenceWrite|sendPolicy|send)\(""")
        val found = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            val starts = declared.findAll(text).toList()
            starts.mapIndexed { index, start -> start.groupValues[1] to text.substring(start.range.last, starts.getOrNull(index + 1)?.range?.first ?: text.length) }
        }.filter { (_, body) -> writes.containsMatchIn(body) }.map { it.first }.toSet()
        val runTheWrite = setOf("mutate", "retryMutation", "profileMutation", "profileEdit", "enqueuePreferenceWrite", "retryPreferenceMutation", "sendPolicy")
        val progressOfAPlayback = setOf("writeProgress", "sendQueuedProgress")
        val endTheSession = setOf("signOutAllDevices", "deleteAccount", "deleteSelectedProfile")
        val onlyOnADevice = setOf("setProfilePin", "setSelectedProfilePin")
        assertEquals(emptySet(), found - leftWrites.map { it.by }.toSet() - runTheWrite - endTheSession - onlyOnADevice - progressOfAPlayback)
        assertEquals(emptySet(), leftWrites.map { it.by }.toSet() - found)
    }
}
