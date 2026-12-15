package org.viptv.app.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

private class PendingTextFile(val text: String, val finished: () -> Unit)

@Composable
internal actual fun rememberPlatformTextFileSaver(): TextFileSaver? {
    val context = LocalContext.current
    val pending = remember { arrayOfNulls<PendingTextFile>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val file = pending[0] ?: return@rememberLauncherForActivityResult
        pending[0] = null
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(file.text.encodeToByteArray()) }
        }
        file.finished()
    }
    return remember(launcher) {
        TextFileSaver { name, text, finished ->
            pending[0] = PendingTextFile(text, finished)
            runCatching { launcher.launch(name) }.onFailure {
                pending[0] = null
                finished()
            }
        }
    }
}
