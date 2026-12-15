package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

internal fun interface TextFileSaver {
    fun save(name: String, text: String, finished: () -> Unit)
}

@Composable
internal expect fun rememberPlatformTextFileSaver(): TextFileSaver?

internal val LocalTextFileSaver = staticCompositionLocalOf<@Composable () -> TextFileSaver?> { { rememberPlatformTextFileSaver() } }

@Composable
internal fun rememberTextFileSaver(): TextFileSaver? = LocalTextFileSaver.current()

internal const val RECOVERY_CODE_FILE_NAME = "viptv-recovery-code.txt"
internal const val SAVE_AS_FILE_LABEL = "Save as file"

internal class FileSaveAction(val saving: Boolean, val save: () -> Unit)

@Composable
internal fun rememberRecoveryCodeSave(codes: List<String>?, server: String?): FileSaveAction? {
    val saver = rememberTextFileSaver() ?: return null
    if (codes.isNullOrEmpty()) return null
    var saving by remember { mutableStateOf(false) }
    return FileSaveAction(saving) {
        if (!saving) {
            saving = true
            saver.save(RECOVERY_CODE_FILE_NAME, recoveryCodeFileText(codes, server)) { saving = false }
        }
    }
}

internal fun recoveryCodeFileText(codes: List<String>, server: String?): String =
    (codes + listOfNotNull(server?.trimEnd('/')?.takeIf(String::isNotBlank))).joinToString("\n", postfix = "\n")
