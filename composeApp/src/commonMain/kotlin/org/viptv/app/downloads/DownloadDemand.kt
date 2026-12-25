package org.viptv.app.downloads

internal enum class DownloadPhase { Idle, Ready, WaitingForNetwork, WaitingForInternet, Later }

internal data class DownloadDemand(
    val phase: DownloadPhase = DownloadPhase.Idle,
    val userStarted: Boolean = false,
    val wifiOnly: Boolean = true,
    val dueAtMillis: Long? = null,
)

data class DownloadTransfers(val left: Int = 0, val title: String? = null, val seriesTitle: String? = null,
    val bytesDone: Long = 0, val bytesTotal: Long? = null, val running: Boolean = false)
