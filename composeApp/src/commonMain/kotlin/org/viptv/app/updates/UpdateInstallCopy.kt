package org.viptv.app.updates

data class UpdateInstallCopy(
    val writing: String,
    val confirming: String,
    val restarts: String,
    val closes: String,
    val closesOnTv: String,
    val failure: String,
    val installing: String = confirming,
)

val AndroidInstallCopy = UpdateInstallCopy(
    writing = "Writing the update.",
    confirming = "Confirm the update in the dialog Android is showing.",
    installing = "Installing the update.",
    restarts = "VIPTV restarts by itself when the update is installed.",
    closes = "VIPTV closes when the update is installed. Open it again from the notification or your apps.",
    closesOnTv = "VIPTV closes when the update is installed. Open it again from your apps.",
    failure = "Android didn't install the update.",
)
