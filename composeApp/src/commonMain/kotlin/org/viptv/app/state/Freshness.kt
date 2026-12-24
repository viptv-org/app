package org.viptv.app.state

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

typealias Revisions = Map<String, String>

private val MOVES_NO_TITLE = setOf("library", "preferences", "profiles")

private fun Revisions.listingRules(): Revisions = this - MOVES_NO_TITLE

class Freshness(internal val time: TimeSource = TimeSource.Monotonic, private val idleAfter: Duration = IDLE) {
    private var foreground = true
    private var supported = true
    private var requested: TimeMark? = null
    private var finished: TimeMark? = null
    private var builtAt: TimeMark? = null
    private var lastInput = time.markNow()
    private var baseline: Revisions? = null
    private var homeWhole = true

    fun foreground(value: Boolean) { foreground = value; if (!value) requested = null }
    fun active() = foreground
    fun input() { lastInput = time.markNow() }
    fun unsupported() { supported = false }
    fun checkRequested() { requested = time.markNow() }
    fun checkFinished() { finished = time.markNow(); requested = null }

    fun homeBuilt(revisions: Revisions?) {
        builtAt = time.markNow()
        revisions?.let(::adopt)
    }
    fun adopt(revisions: Revisions) { baseline = revisions }
    fun homeRead(whole: Boolean) { homeWhole = whole }
    fun knownRevisions(): Revisions? = baseline
    // The server answers with Home only when the app does not name the configuration it holds.
    fun heldRevisions(): Revisions? = if (homeWhole) baseline else baseline?.minus("configuration")

    fun reset() {
        supported = true; requested = null; finished = null; builtAt = null; baseline = null; homeWhole = true
        lastInput = time.markNow()
    }

    fun checkDue(polling: Boolean): Boolean {
        if (!foreground || !supported) return false
        val since = listOfNotNull(requested, finished).minOfOrNull { it.elapsedNow() } ?: return true
        return since >= if (polling) POLL else EVENT_GAP
    }

    fun changed(observed: Revisions): Boolean = !homeWhole || baseline != observed
    fun libraryChanged(observed: Revisions): Boolean = moved(observed, "library")
    fun addonsChanged(observed: Revisions): Boolean = moved(observed, "addons")
    fun configurationChanged(observed: Revisions): Boolean = moved(observed, "configuration")
    fun listingRules(): Revisions? = baseline?.listingRules()
    fun titlesStay(observed: Revisions?): Boolean = baseline != null && observed?.listingRules() == listingRules()
    private fun moved(observed: Revisions, token: String) = baseline?.let { it[token] != observed[token] } ?: true

    fun homeStale(): Boolean = builtAt?.let { it.elapsedNow() >= HOME_MAX_AGE } ?: false
    fun idle(): Boolean = lastInput.elapsedNow() >= idleAfter
    fun untilIdle(): Duration = idleAfter - lastInput.elapsedNow()

    companion object {
        val EVENT_GAP = 2.seconds
        val POLL = 15.seconds
        val HOME_MAX_AGE = 5.minutes
        val IDLE = 20.seconds
        val TICK = 5.seconds
    }
}
