package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RefusedWriteScanTest {
    private val root = File("src/commonMain/kotlin/org/viptv/app")
    private val declared = Regex("""(?m)^(?:[a-z]+ )*fun (?:<[^>]+> )?(?:\w+\.)?(\w+)\(""")
    private val writes = Regex("""\b(?:mutate|profileMutation|enqueuePreferenceWrite|pageWrite)\(|runLiveOrganize\(form""")
    private val undone = Regex("""\bcatch \(error: Exception\)[\s\S]*\berror = failureMessage\(error\)""")

    private val keepTheirDialogOpen = setOf("deleteAccount", "renameDevice", "signOutDevice", "signOutOtherDevices", "signOutAllDevices",
        "grantGatewayAccess", "renameLiveCategory", "createLiveCustomCategory", "changeParentPin", "changeKidsPolicy", "changeProfileLeavePin",
        "saveProfileName", "setSelectedProfilePin", "saveProfileKids", "deleteSelectedProfile", "finishProfileSetup", "createProfile", "renameProfile",
        "deleteProfile", "setProfilePin", "configureSourceIntegration", "createXtreamConnection", "updateXtreamConnection", "replaceXtreamPassword")
    private val shownByTheXtreamTests = setOf("checkXtreamConnection", "syncXtreamConnection", "setXtreamDefaultLive", "deleteXtreamConnection")
    private val settingsRows = setOf("updatePreferences")
    private val silentInThePlayer = setOf("rememberTrackChoice", "savePlaybackPreferences")
    private val runTheWrite = setOf("mutate", "retryMutation", "profileMutation", "pageWrite", "enqueuePreferenceWrite", "retryPreferenceMutation")
    private val changeNothing = setOf("runLiveOrganize", "loadPlayerSources", "offerPasskeyAutofill")

    private fun functions(): Map<String, String> = root.resolve("state").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
        val text = file.readText()
        val starts = declared.findAll(text).toList()
        starts.mapIndexed { index, start -> start.groupValues[1] to text.substring(start.range.first, starts.getOrNull(index + 1)?.range?.first ?: text.length) }
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.joinToString("\n") }

    private val listed = refusedWrites.map { it.by }.toSet() + keepTheirDialogOpen + shownByTheXtreamTests + settingsRows + silentInThePlayer

    @Test fun everyWriteHasAPlaceThatSaysWhyItWasRefused() {
        assertTrue(root.isDirectory, "run from the composeApp module: ${root.absolutePath}")
        val found = functions().filter { (_, body) -> writes.containsMatchIn(body.substringAfter('(')) || "scope.launch" in body && undone.containsMatchIn(body) }.keys
        assertTrue(found.size > 40, "the scan finds only $found")
        assertEquals(emptySet(), found - listed - runTheWrite - changeNothing,
            "add each to RefusedWrites.kt with the control that says why it was refused")
    }

    @Test fun everyListedWriteStillExists() = assertEquals(emptySet(), (listed + runTheWrite) - functions().keys)

    @Test fun thePlayerIsStillSilentAboutItsOwnSettings() {
        val shown = root.resolve("features/player").walkTopDown().filter { it.extension == "kt" }
            .filter { file -> file.readText().let { text -> listOf("MutationFailure(", "mutations.failure", "mutations.failed").any { it in text } } }.map { it.name }.toList()
        assertEquals(emptyList(), shown, "the player says why now: move $silentInThePlayer into RefusedWrites.kt")
    }
}
