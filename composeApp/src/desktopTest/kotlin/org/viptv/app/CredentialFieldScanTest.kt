package org.viptv.app

import java.io.File
import kotlin.test.*

class CredentialFieldScanTest {
    private val root = File("src")
    private val sources = listOf("commonMain", "nativePlayerMain", "androidMain", "desktopMain").flatMap { set ->
        File(root, "$set/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }
    private fun path(file: File) = file.relativeTo(root).invariantSeparatorsPath.substringAfter("org/viptv/app/")

    private val rawField = Regex("""(?<![A-Za-z0-9_.])(OutlinedTextField|BasicTextField|TextField|BasicSecureTextField|OutlinedSecureTextField|SecureTextField)\(""")
    private val credential = Regex("""autocomplete(: String)? = (if \(\w+\) )?"(username|current-password|new-password)"""")

    private val accountFields = setOf(
        "components/TvTextField.kt",
        "features/entry/SignInInput.kt",
        "features/settings/AccountConfirmations.kt",
        "features/settings/AccountEditors.kt",
        "features/settings/DeleteAccountScreen.kt",
        "features/settings/PasskeysScreen.kt",
    )

    @Test fun everyTextFieldSaysWhatAPasswordManagerMayFill() {
        val unmarked = sources.flatMap { file ->
            val text = file.readText()
            rawField.findAll(text).filter { "fieldAutofill(" !in text.substring(it.range.first, minOf(text.length, it.range.first + 400)) }
                .map { path(file) }.toList()
        }
        assertEquals(listOf("DesktopTitleBar.kt"), unmarked,
            "draw AppTextField or AppBasicTextField, or give the field Modifier.fieldAutofill; the desktop title bar never runs on Android")
    }

    @Test fun loginsOfOtherServicesAreKeptFromThePasswordManager() {
        val fields = sources.flatMap { file ->
            file.readText().let { text -> credential.findAll(text).map { path(file) to text.substring(it.range.last, minOf(text.length, it.range.last + 60)) } }.toList()
        }
        assertTrue(fields.isNotEmpty())
        val open = fields.filter { (_, after) -> "autofill = FieldAutofill.Off" !in after }.map { it.first }.toSet()
        assertEquals(accountFields, open, "a field for another service's login needs autofill = FieldAutofill.Off; an account field is listed here")
    }
}
