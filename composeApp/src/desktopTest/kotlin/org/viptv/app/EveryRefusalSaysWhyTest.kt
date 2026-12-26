package org.viptv.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.ServerMessages
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.features.settings.nextEpisodeButtonRow
import org.viptv.app.features.settings.rememberedSourceRow
import org.viptv.app.features.settings.skipCreditsRow
import org.viptv.app.features.settings.skipIntrosRow
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.FailureKind
import org.viptv.app.state.MutationTarget
import org.viptv.app.state.openSettingsSection
import org.viptv.app.state.preferenceTarget
import org.viptv.app.state.refreshPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val captures = System.getenv("VIPTV_RETRY_RENDERS") != null
private val whatFailed = Regex("^Could(n['’]t| not) (?!reach your server)")

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class EveryRefusalSaysWhyTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    class Case(val write: RefusedWrite, val surface: TestSurface) { override fun toString() = "${write.name} on ${surface.name}" }

    class Page(val section: String, val surface: TestSurface, val rows: List<Row>) { override fun toString() = "$section on ${surface.name}" }

    class Row(val title: String, val option: String? = null, val segment: String? = null)

    private val told = refusedWrites.flatMap { write -> (write.on - write.silentOn).map { Case(write, it) } }
    private val silent = refusedWrites.flatMap { write -> write.silentOn.map { Case(write, it) } }
    private val pages = settingsLayouts.flatMap { surface ->
        listOf(Page("Playback", surface, playbackRows + if (surface.television) listOf(Row("Match frame rate")) else emptyList()),
            Page("Subtitles & audio", surface, subtitleRows))
    }

    private fun density(surface: TestSurface) = if (captures) surface.density else 1f

    private fun app(surface: TestSurface, check: RetryApp.() -> Unit) = RetryApp(surface, images, density = density(surface)).use { it.frames(10); it.check() }

    @Test @Each("told") fun theReasonStandsByTheControlWithRetryOnlyWhereItHelps(case: Case) = app(case.surface) {
        val write = case.write
        server.answers += write.answers
        write.open(this)
        frames(30)
        saysWhy(write.name, checkNotNull(write.target), write)
    }

    @Test @Each("silent") fun aKnownGapIsStillOne(case: Case) = app(case.surface) {
        val write = case.write
        server.answers += write.answers
        write.open(this)
        frames(30)
        server.refusing = { it.startsWith(write.ask) }
        val before = server.asked.size
        write.press(this)
        until("the refusal") { server.asked.snapshot().drop(before).any { it.startsWith(write.ask) } && write.target?.let(state.mutations::isPending) != true }
        clock.settle()
        frames(60)
        assertTrue(write.gap(this), "“$case” is no gap any more: take it out of silentOn. ${labels()}")
    }

    @Test @Each("pages") fun everySettingSaysWhyItWasNotSaved(page: Page) {
        val wrong = mutableListOf<String>()
        val left = ArrayDeque(page.rows)
        while (left.isNotEmpty()) app(page.surface) {
            openPage(page)
            while (left.isNotEmpty()) {
                val row = left.removeFirst()
                val write = RefusedWrite(row.title, "updatePreferences", "PUT $PREFERENCES", row.title, open = {}) { change(row) }
                runCatching { saysWhy(row.title, preferenceTarget(row.title), write) }.onFailure { wrong += "${row.title}: ${it.message}"; return@app }
            }
        }
        assertEquals(emptyList(), wrong)
    }

    private fun RetryApp.openPage(page: Page) {
        val settings = """{"revision":1,"preferences":{"subtitle_edge_style":"outline","subtitle_lift":0}}"""
        server.answers += addonAnswers(emptyList()) + mapOf("GET $PREFERENCES" to settings, "PUT $PREFERENCES" to settings)
        controller.mutable.value = state.copy(accountIdentity = AccountIdentity("1", "viewer", "Viewer", "owner"), accountRole = "owner", manageAccount = true)
        controller.openSettingsSection(page.section)
        until(page.section) { !state.busy }
        controller.refreshPreferences()
        until("the settings") { !state.busy && state.preferences?.preferences?.subtitle_lift != null && control(page.rows.first { it.segment == null || !segments }.title) != null }
        frames(30)
    }

    private val RetryApp.segments get() = surface.compact && !surface.browser

    private fun RetryApp.change(row: Row) {
        if (segments && row.segment != null) return tap(row.segment)
        tap(row.title)
        frames(20)
        row.option?.let(::tap)
    }

    private fun RetryApp.saysWhy(name: String, target: MutationTarget, write: RefusedWrite) {
        val retries = write.retriesOn(surface)
        assertNull(again(), "Retry is there before anything failed")
        server.unreachable = { it.startsWith(write.ask) }
        write.press(this)
        failed(target, FailureKind.NoAnswer)
        server.unreachable = { false }
        val unanswered = reads(target)
        assertTrue(whatFailed.containsMatchIn(unanswered) && unanswered.contains("try again", ignoreCase = true), "no answer reads “$unanswered”")
        fun offered() = if (retries == Retries.TheControl) control("Retry ${write.spot}") else again()
        if (retries == Retries.OnItsOwn || retries == Retries.TheControl) assertTrue(offered() != null, "no Retry after no answer: ${labels()}")
        else assertNull(again(), "a Retry the remote cannot reach")
        remoteOn(if (retries == Retries.TheControl) "Retry" else write.spot, "after no answer")
        capture("$name-no-answer")

        server.refusing = { it.startsWith(write.ask) }
        when (retries) {
            Retries.OnItsOwn -> pressAgain()
            Retries.TheControl -> key(Key.Enter)
            Retries.InItsMenu -> { write.menu(this); pressAgain() }
            Retries.ByHand -> write.press(this)
        }
        failed(target, FailureKind.Refused)
        val refused = reads(target)
        assertTrue(whatFailed.containsMatchIn(refused) && ServerMessages.REQUEST_REFUSED in refused, "a refusal reads “$refused”")
        assertFalse(refused.contains("again", ignoreCase = true), "a refusal asks to try again: “$refused”")
        assertNull(offered(), "Retry stays after a refusal")
        remoteOn(if (retries == Retries.InItsMenu) write.menuSpot else write.spot, "after the refusal")
        capture("$name-refused")
        server.refusing = { false }
        if (write.leaves) return

        server.answers += write.onceSaved
        if (retries == Retries.InItsMenu) tap(write.menuSpot) else write.press(this)
        until("the saved change") { !state.mutations.isPending(target) && state.mutations.failure(target) == null }
        frames(40)
        assertFalse(says(refused), "the reason stays after the change was saved")
        remoteOn(write.after, "after the change was saved")
    }

    private fun RetryApp.failed(target: MutationTarget, kind: FailureKind) {
        until("$kind") { state.mutations.failed(target)?.kind == kind }
        clock.settle()
        frames(40)
    }

    private fun RetryApp.reads(target: MutationTarget): String {
        val reason = checkNotNull(state.mutations.failure(target))
        val drawn = lines().filter { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { reason in it.text } }
        assertTrue(drawn.isNotEmpty(), "“$reason” is nowhere on the page: ${labels()}")
        val height = surface.heightDp * density(surface)
        assertTrue(drawn.any { node -> node.boundsInRoot.let { it.top >= 0 && it.bottom <= height && it.height >= node.size.height - 1 && it.width >= node.size.width - 1 } },
            "“$reason” is cut off or off the screen: ${drawn.map { it.boundsInRoot to it.size }}")
        return reason
    }

    private fun RetryApp.pressAgain() {
        until("Retry") { again() != null }
        if (!surface.television) { again()!!.config[SemanticsActions.OnClick].action!!.invoke(); frames(4); return }
        repeat(2) { focus(checkNotNull(again())) }
        assertTrue(again()?.config?.getOrNull(SemanticsProperties.Focused) == true, "the remote cannot reach Retry, it is on ${focused()}")
        key(Key.Enter)
        frames(4)
    }

    private fun RetryApp.remoteOn(spot: String, at: String) {
        if (surface.television) assertTrue(focused().singleOrNull().orEmpty().contains(spot), "$at the remote is on ${focused()}, not on $spot")
    }

    private companion object {
        val playbackRows = listOf(Row(nextEpisodeButtonRow), Row(skipIntrosRow), Row(skipCreditsRow), Row(rememberedSourceRow),
            Row("Default source", "Best match"), Row("Preferred quality", "1080p"), Row("HDR and Dolby Vision", "Prefer"))
        val subtitleRows = listOf(Row("Audio language", "English"), Row("Subtitles", "Never"), Row("Subtitle language", "English"),
            Row("Size", "Large", "L"), Row("Background", "25%", "25%"), Row("Text colour", "Yellow", "Text colour Yellow"),
            Row("Edge style", "Shadow", "Shadow"), Row("Position", "Raised", "Raised"))
    }
}
