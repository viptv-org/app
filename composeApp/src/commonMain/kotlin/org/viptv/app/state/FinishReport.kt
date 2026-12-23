package org.viptv.app.state

import org.viptv.engine.wire.Card

// Read and change it only while holding progressGate.
internal class FinishReport(private val profileId: String? = null, private val title: Card? = null) {
    private var reported = false

    fun covers(profileId: String, title: Card): Boolean = this.profileId == profileId && sameTitle(this.title, title)

    suspend fun send(ended: Boolean, request: suspend () -> Unit) {
        if (!ended || !reported) request()
        reported = ended
    }

    fun forget() { reported = false }
}

internal fun ApplicationController.finishReportFor(profile: String, card: Card, reopenedAtMillis: Long?): FinishReport =
    (finishReport?.takeIf { (reopenedAtMillis ?: 0L) > 0L && it.covers(profile, card) } ?: FinishReport(profile, card)).also { finishReport = it }
