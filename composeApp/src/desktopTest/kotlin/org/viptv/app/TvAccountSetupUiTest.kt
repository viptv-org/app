@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.connection.DevicePairingDisplay
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RecoveryKit
import org.viptv.app.connection.USERNAME_TAKEN
import org.viptv.app.features.entry.*
import org.viptv.app.state.ProfileSetup
import org.viptv.app.state.ProfileSetupPurpose
import org.viptv.app.state.ProfileSetupStep
import kotlin.test.*

class TvAccountSetupUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val tv720 = TestSurface("tv-720", 640, 360, 2f, FormFactor.Television)
    private val noActions = ProfileSetupActions({}, {}, {}, {}, {})

    @Test fun tvSignInChoiceShowsCreateAccountAndHidesItWhenRegistrationIsDisabled() {
        val enabled = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvSignIn("https://watch.example", false, null, null, { _, _, _ -> }, {},
                    initialStep = TvSignInStep.Choice, registrationEnabled = true)
            }
        }
        try {
            frames(enabled)
            assertTrue(nodes(enabled).any { text(it) == "Create account" })
            click(enabled, "Create account")
            frames(enabled, 20)
            assertTrue(nodes(enabled).any { text(it) == "Use your phone" })
            assertTrue(nodes(enabled).any { text(it) == "Use the remote" })
            assertTrue(focusedText(enabled)?.contains("Use your phone") == true)
        } finally { enabled.close() }

        val disabled = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvSignIn("https://watch.example", false, null, null, { _, _, _ -> }, {},
                    initialStep = TvSignInStep.Choice, registrationEnabled = false)
            }
        }
        try {
            frames(disabled)
            assertFalse(nodes(disabled).any { text(it) == "Create account" })
        } finally { disabled.close() }
    }

    @Test fun tvCreateAccountUseYourPhoneShowsCreateQrAddressAndSwitchesToRemote() {
        assertEquals("https://watch.example/device?code=12345678&create=1",
            createAccountPairingUrl("https://watch.example/device?code=12345678", "12345678"))
        assertEquals("https://watch.example/device?code=12345678&create=1",
            createAccountPairingUrl("https://watch.example/device", "1234-5678"))

        var startedFor: String? = null
        val pairing = DevicePairingDisplay("https://watch.example/device", "https://watch.example/device?code=12345678", "12345678", 540)
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvSignIn("https://watch.example", false, null, null, { _, _, _ -> }, {},
                    initialStep = TvSignInStep.CreateChoice, remotePairing = pairing,
                    startPairing = { startedFor = it }, registerNative = { _, _, _, _ -> })
            }
        }
        try {
            frames(scene)
            click(scene, "Use your phone")
            frames(scene, 20)
            assertEquals("https://watch.example", startedFor)
            assertTrue(nodes(scene).any { text(it) == TV_CREATE_PHONE_BODY })
            assertTrue(nodes(scene).any { label(it) == "Create account QR code" })
            assertTrue(nodes(scene).any { text(it) == "watch.example/device?code=12345678&create=1" })
            assertTrue(nodes(scene).any { text(it) == "12345678" })
            click(scene, "Use the remote")
            frames(scene, 40)
            assertTrue(nodes(scene).any { text(it) == CREATE_ACCOUNT_HEADING })
        } finally { scene.close() }
    }

    @Test fun tvCreateAccountUseTheRemoteEnforcesRulesAndReturnsFocusOnTakenUsername() {
        val error = mutableStateOf<String?>(null)
        var submitted: List<String>? = null
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvSignIn("https://watch.example", false, error.value, null, { _, _, _ -> }, {},
                    initialStep = TvSignInStep.CreateRemote,
                    registerNative = { s, u, n, p -> submitted = listOf(s, u, n, p); error.value = USERNAME_TAKEN })
            }
        }
        try {
            scene.renderUntil { focused(scene)?.config?.contains(SemanticsActions.SetText) == true }
            val fields = nodes(scene).filter { it.config.contains(SemanticsActions.SetText) }
            assertEquals(4, fields.size)
            assertEquals("Username", label(focused(scene)!!))

            fields[2].config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("short"))
            frames(scene, 20)
            assertTrue(nodes(scene).any { text(it) == "Use at least 12 characters." })

            listOf("member", "Member", "a long test password", "a long test password").forEachIndexed { index, value ->
                fields[index].config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
                frames(scene, 40 + index * 4)
            }
            click(scene, "Create account")
            frames(scene, 80)
            assertEquals(listOf("https://watch.example", "member", "Member", "a long test password"), submitted)
            assertEquals(1, nodes(scene).count { text(it) == USERNAME_TAKEN })
            scene.renderUntil { focused(scene)?.let(::label) == "Username" }
        } finally { scene.close() }
    }

    @Test fun tvRecoveryCodeRequiresCheckingSavedBeforeContinuing() {
        var continued = 0
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                RecoveryCodesScreen(RecoveryKit(listOf("K7QX-2M9D-WF4R-8HTN"), recovered = false),
                    busy = false, error = null, proceed = { continued++ }, signIn = {}, television = true)
            }
        }
        try {
            frames(scene)
            assertTrue(nodes(scene).any { text(it) == "Save your recovery code" })
            assertTrue(nodes(scene).any { text(it) == NEW_ACCOUNT_RECOVERY })
            assertFalse(nodes(scene).any { text(it).contains("VIPTV does not save a copy") })
            assertTrue(focusedText(scene)?.contains("I saved my recovery code") == true)
            assertTrue(clickable(scene, "Continue").config.contains(SemanticsProperties.Disabled))

            press(scene, Key.DirectionCenter)
            assertFalse(clickable(scene, "Continue").config.contains(SemanticsProperties.Disabled))
            click(scene, "Continue")
            assertEquals(1, continued)
        } finally { scene.close() }
    }

    @Test fun tvAddProfileOpensSetupFlowAndMemberWithoutCreateSeesOwnerNote() {
        var added = 0
        val owner = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                ProfilesScreen(listOf(Profile("1", "Owner", null)), busy = false, error = null, local = true,
                    managing = false, compact = false, desktop = false, select = {}, edit = {}, manage = {}, done = {},
                    create = { fail("TV Add a profile must use the setup flow, not the name-only dialog") },
                    television = true, addProfile = { added++ })
            }
        }
        try {
            frames(owner)
            click(owner, "Add a profile")
            assertEquals(1, added)
        } finally { owner.close() }

        for (canManage in listOf(false, true)) {
            val member = Surfaces.tv.scene(deterministicImages) {
                Surfaces.tv.Themed {
                    ProfilesScreen(listOf(Profile("1", "Member", null)), busy = false, error = null, local = canManage,
                        managing = false, compact = false, desktop = false, select = {}, edit = {}, manage = {}, done = {},
                        create = {}, television = true, askOwner = true)
                }
            }
            try {
                frames(member)
                assertTrue(nodes(member).any { text(it) == ASK_OWNER_FOR_PROFILES }, "canManage=$canManage")
                assertFalse(nodes(member).any { text(it) == "Add a profile" }, "canManage=$canManage")
            } finally { member.close() }
        }
    }

    @Test fun tvProfileSetupSeedsFocusOnNameThenDefaultOrCurrentAvatar() {
        runBlocking { loadAvatarCatalog() }
        var named: String? = null
        val nameStep = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                ProfileSetupScreen(ProfileSetup(ProfileSetupPurpose.FirstProfile, "Sam", ProfileSetupStep.Name),
                    saving = false, error = null, layout = AvatarPickerLayout.Television,
                    actions = ProfileSetupActions({ named = it }, {}, {}, {}, {}))
            }
        }
        try {
            sceneFocus(nameStep, "Name")
            click(nameStep, "Next")
            assertEquals("Sam", named)
        } finally { nameStep.close() }

        var skipped = 0
        val defaultAvatar = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                ProfileSetupScreen(ProfileSetup(ProfileSetupPurpose.FirstProfile, "Sam", ProfileSetupStep.Avatar),
                    saving = false, error = null, layout = AvatarPickerLayout.Television,
                    actions = ProfileSetupActions({}, {}, {}, { skipped++ }, {}))
            }
        }
        try {
            defaultAvatar.renderUntil { focusedLabel(defaultAvatar) == "Creatures 1" }
            click(defaultAvatar, "Skip")
            assertEquals(1, skipped)
        } finally { defaultAvatar.close() }

        val savedAvatar = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                ProfileSetupScreen(ProfileSetup(ProfileSetupPurpose.AddProfile, "Kid", ProfileSetupStep.Avatar,
                    avatarStyle = "clay", avatarChoice = 20),
                    saving = false, error = null, layout = AvatarPickerLayout.Television, actions = noActions)
            }
        }
        try {
            savedAvatar.renderUntil { focusedLabel(savedAvatar) == "Clay friends 20" }
            assertTrue(nodes(savedAvatar).any { text(it) == "Clay friends · 2 / 3" })
        } finally { savedAvatar.close() }
    }

    @Test fun tvAvatarPickerDpadWalksGridChipsGridPageChangeNextAndActionRow() {
        runBlocking { loadAvatarCatalog() }
        var picked: AvatarPick? = null
        var doneCount = 0
        var skipCount = 0
        val setup = ProfileSetup(ProfileSetupPurpose.FirstProfile, "Ann", ProfileSetupStep.Avatar)
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                ProfileSetupScreen(setup, saving = false, error = null, layout = AvatarPickerLayout.Television,
                    actions = ProfileSetupActions({}, { picked = it }, { doneCount++ }, { skipCount++ }, {}))
            }
        }
        try {
            scene.renderUntil { focusedLabel(scene) == "Creatures 1" }
            assertTrue(nodes(scene).any { text(it) == "Creatures · 1 / 3" })

            press(scene, Key.DirectionUp)
            assertEquals("Creatures", focusedText(scene))
            val chipRow = nodes(scene).first { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) }
            assertTrue(chipRow.boundsInRoot.right <= Surfaces.tv.width + 1f, "chip row clips inside the screen")

            press(scene, Key.DirectionRight)
            val secondWorld = focusedText(scene)
            assertNotNull(secondWorld)
            assertNotEquals("Creatures", secondWorld)
            press(scene, Key.DirectionLeft)
            assertEquals("Creatures", focusedText(scene))
            press(scene, Key.DirectionDown)
            assertEquals("Creatures 1", focusedLabel(scene))

            press(scene, Key.DirectionLeft)
            assertTrue(nodes(scene).any { text(it) == "Creatures · 3 / 3" })
            assertEquals("Creatures 42", focusedLabel(scene))
            press(scene, Key.DirectionRight)
            assertTrue(nodes(scene).any { text(it) == "Creatures · 1 / 3" })
            assertEquals("Creatures 1", focusedLabel(scene))

            repeat(3) { press(scene, Key.DirectionDown) }
            assertEquals("Next", focusedText(scene))
            press(scene, Key.DirectionCenter)
            assertTrue(nodes(scene).any { text(it) == "Creatures · 2 / 3" })
            assertEquals("Creatures 19", focusedLabel(scene))

            press(scene, Key.DirectionCenter)
            assertEquals(AvatarPick("critters", 19), picked)
            repeat(3) { press(scene, Key.DirectionDown) }
            assertEquals("Next", focusedText(scene))
            press(scene, Key.DirectionDown)
            assertEquals("Done", focusedText(scene))
            press(scene, Key.DirectionLeft)
            assertEquals("Skip", focusedText(scene))
            press(scene, Key.DirectionRight)
            assertEquals("Done", focusedText(scene))
            press(scene, Key.DirectionCenter)
            assertEquals(1, doneCount)
            assertEquals(0, skipCount)

            press(scene, Key.DirectionUp)
            assertEquals("Next", focusedText(scene))
            press(scene, Key.DirectionUp)
            repeat(3) { press(scene, Key.DirectionUp) }
            assertEquals("Creatures", focusedText(scene))
            repeat(15) {
                if (focusedText(scene) == "Disney favorites") return@repeat
                press(scene, Key.DirectionLeft)
            }
            assertEquals("Disney favorites", focusedText(scene))
            assertTrue(nodes(scene).any { text(it) == "Disney favorites · 1 / 1" })
            press(scene, Key.DirectionDown)
            assertEquals("Mickey Mouse", focusedLabel(scene))
            assertTrue(nodes(scene).any { text(it) == "Mickey Mouse · 1 / 1" })
            repeat(3) { press(scene, Key.DirectionDown) }
            assertEquals("Done", focusedText(scene))
        } finally { scene.close() }
    }

    @Test fun tvEditProfileChangeAvatarOpensSharedCatalogPicker() {
        runBlocking { loadAvatarCatalog() }
        val profile = Profile("p1", "Sam", null, avatarStyle = "clay", avatarChoice = 20)
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvProfileEditScreen(profile, 2, busy = false, error = null, back = {},
                    rename = { _, _ -> }, setPin = { _, _ -> }, setAvatar = { _, _, _ -> }, delete = {}, pinAvailable = false)
            }
        }
        try {
            frames(scene)
            click(scene, "Change avatar")
            frames(scene, 20)
            assertTrue(nodes(scene).any { text(it) == "Choose an avatar" })
            assertTrue(nodes(scene).any { text(it) == "624 avatars. Pick a world, then pick your character." })
            assertTrue(nodes(scene).any { text(it) == "Clay friends · 2 / 3" })
        } finally { scene.close() }
    }

    @Test fun tvSetupScreensRenderCrisplyAt1080p720pAndLargeText() {
        runBlocking { loadAvatarCatalog() }
        val pairing = TvPairingSession("https://watch.example/device?code=12345678", "watch.example/device", "12345678", "14:52")
        val screens: List<Pair<String, @Composable () -> Unit>> = listOf(
            "create-choice" to {
                TvSignIn("https://watch.example", false, null, null, { _, _, _ -> }, {}, initialStep = TvSignInStep.CreateChoice)
            },
            "create-phone" to {
                TvSignIn("https://watch.example", false, null, null, { _, _, _ -> }, {}, initialStep = TvSignInStep.CreatePhone, pairing = pairing)
            },
            "create-remote" to {
                TvSignIn("https://watch.example", false, null, null, { _, _, _ -> }, {}, initialStep = TvSignInStep.CreateRemote)
            },
            "recovery-code" to {
                RecoveryCodesScreen(RecoveryKit(listOf("K7QX-2M9D-WF4R-8HTN"), recovered = false),
                    busy = false, error = null, proceed = {}, signIn = {}, television = true)
            },
            "profile-name" to {
                ProfileSetupScreen(ProfileSetup(ProfileSetupPurpose.FirstProfile, "Sam", ProfileSetupStep.Name),
                    saving = false, error = null, layout = AvatarPickerLayout.Television, actions = noActions)
            },
            "profile-avatar" to {
                ProfileSetupScreen(ProfileSetup(ProfileSetupPurpose.FirstProfile, "Sam", ProfileSetupStep.Avatar),
                    saving = false, error = null, layout = AvatarPickerLayout.Television, actions = noActions)
            },
        )
        for (surface in listOf(Surfaces.tv, tv720, Surfaces.tvLargeText)) {
            for ((name, content) in screens) {
                val scene = surface.scene(deterministicImages) { surface.Themed(content) }
                try {
                    frames(scene)
                    val screenRect = Rect(0f, 0f, surface.width.toFloat(), surface.height.toFloat())
                    val issues = mutableListOf<String>()
                    for ((node, ancestors) in nodesWithAncestors(scene)) {
                        if (!node.config.contains(SemanticsProperties.Text) || !node.config.contains(SemanticsActions.GetTextLayoutResult)) continue
                        val t = text(node)
                        if (t.isBlank() || node.boundsInRoot.width <= 0f || node.boundsInRoot.height <= 0f) continue
                        val drawn = Rect(node.positionInRoot.x, node.positionInRoot.y,
                            node.positionInRoot.x + node.size.width, node.positionInRoot.y + node.size.height)
                        if (!screenRect.overlaps(drawn)) continue
                        if (ancestors.any { it.scrolls() && !it.boundsInRoot.containsRect(drawn) }) continue
                        if (!screenRect.containsRect(drawn)) issues += "'$t' outside screen ($drawn vs $screenRect)"
                        val results = mutableListOf<TextLayoutResult>()
                        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
                        val layout = results.singleOrNull() ?: continue
                        if (layout.size.height < layout.multiParagraph.height - 1f) issues += "'$t' vertically cut"
                        if (layout.overflowsWidth()) issues += "'$t' overflows width"
                        if ((0 until layout.lineCount).any { layout.isLineEllipsized(it) } || layout.multiParagraph.didExceedMaxLines) {
                            issues += "'$t' ellipsized"
                        }
                    }
                    assertTrue(issues.isEmpty(), "${surface.name} / $name:\n" + issues.joinToString("\n"))
                } finally { scene.close() }
            }
        }
    }

    private fun sceneFocus(scene: ImageComposeScene, expectedLabel: String) {
        scene.renderUntil { focused(scene)?.let(::label) == expectedLabel }
    }

    private fun frames(scene: ImageComposeScene, offset: Int = 0) =
        repeat(16) { scene.render((offset + it) * 16_666_667L).close() }

    private fun press(scene: ImageComposeScene, key: Key) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        frames(scene)
    }

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun nodesWithAncestors(scene: ImageComposeScene) =
        scene.semanticsOwners.flatMap { flattenAncestors(it.unmergedRootSemanticsNode, emptyList()) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun flattenAncestors(node: SemanticsNode, ancestors: List<SemanticsNode>): List<Pair<SemanticsNode, List<SemanticsNode>>> =
        listOf(node to ancestors) + node.children.flatMap { flattenAncestors(it, ancestors + node) }
    private fun SemanticsNode.scrolls() =
        config.contains(SemanticsProperties.VerticalScrollAxisRange) || config.contains(SemanticsProperties.HorizontalScrollAxisRange)
    private fun Rect.containsRect(other: Rect) =
        other.left >= left - 0.5f && other.top >= top - 0.5f && other.right <= right + 0.5f && other.bottom <= bottom + 0.5f
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
    private fun label(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
    private fun focused(scene: ImageComposeScene) = nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
    private fun focusedLabel(scene: ImageComposeScene) =
        focused(scene)?.let { node -> label(node).ifEmpty { flatten(node).map(::label).firstOrNull { it.isNotEmpty() }.orEmpty() } }
    private fun focusedText(scene: ImageComposeScene) =
        focused(scene)?.let { node -> flatten(node).map(::text).firstOrNull { it.isNotEmpty() } }
    private fun clickable(scene: ImageComposeScene, label: String) =
        nodes(scene).first { flatten(it).any { child -> text(child) == label } && it.config.contains(SemanticsActions.OnClick) }
    private fun click(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "a clickable '$label'") {
            nodes(scene).firstOrNull { flatten(it).any { child -> text(child) == label } && it.config.contains(SemanticsActions.OnClick) }
        }
    }
}
