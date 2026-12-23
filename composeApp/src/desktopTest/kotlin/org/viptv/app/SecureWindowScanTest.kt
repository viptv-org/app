package org.viptv.app

import java.io.File
import kotlin.test.*

class SecureWindowScanTest {
    private val root = File("src/commonMain/kotlin/org/viptv/app")
    private val secretMarkers = listOf(
        Regex("""PasswordVisualTransformation"""),
        Regex("""KeyboardType\.NumberPassword"""),
        Regex("""\bsecret\s*=\s*(?!false\b)"""),
        Regex("""CredentialFields\.recover"""),
        Regex("""\bkit\??\.codes\b|\bcode\.kit\.codes\b"""),
        Regex("""CredentialForm\("""),
    )
    private val sharedFields = setOf(
        "components/AppTextField.kt",
        "components/CredentialForm.kt",
        "components/TvTextField.kt",
        "features/settings/TvDialogPanel.kt",
    )

    private fun secretScreens(): List<String> = root.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .filter { file ->
            file.readText().let { code -> "@Composable" in code && secretMarkers.any { it.containsMatchIn(code) } }
        }
        .map { it.relativeTo(root).invariantSeparatorsPath }
        .filter { it !in sharedFields }
        .sorted()
        .toList()

    @Test fun everyScreenShowingAPasswordPinOrRecoveryCodeCallsSecureWindow() {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val missing = secretScreens().filter { relative ->
            val code = File(root, relative).readText()
            "SecureWindow(" !in code
        }
        assertEquals(emptyList(), missing,
            "call SecureWindow() in the screen or field that shows a password, PIN or recovery code")
    }

    @Test fun theScanSeesTheKnownSecretScreens() {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val screens = secretScreens()
        for (known in listOf(
            "features/entry/RecoveryCodesScreen.kt",
            "features/entry/ProfilePinScreen.kt",
            "features/settings/DeleteAccountScreen.kt",
            "features/settings/ChangePasswordScreen.kt",
        )) {
            assertTrue(known in screens, "$known must be recognised as a secret screen")
        }
    }
}
