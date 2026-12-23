package org.viptv.app.downloads

internal enum class DownloadPhase { Idle, Ready, WaitingForNetwork, WaitingForInternet, Later }

internal data class DownloadDemand(
    val phase: DownloadPhase = DownloadPhase.Idle,
    val userStarted: Boolean = false,
    val wifiOnly: Boolean = true,
    val dueAtMillis: Long? = null,
)
