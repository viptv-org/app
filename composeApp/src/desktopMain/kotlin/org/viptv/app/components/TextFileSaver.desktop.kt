package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

@Composable
internal actual fun rememberPlatformTextFileSaver(): TextFileSaver? = remember {
    TextFileSaver { name, text, finished ->
        runCatching {
            val dialog = FileDialog(null as Frame?, SAVE_AS_FILE_LABEL, FileDialog.SAVE)
            dialog.file = name
            dialog.isVisible = true
            val chosen = dialog.file
            val directory = dialog.directory
            if (chosen != null && directory != null) File(directory, chosen).writeText(text)
        }
        finished()
    }
}
