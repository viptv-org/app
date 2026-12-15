package org.viptv.app.features.live

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.DeterministicImageLoaderRule
import org.viptv.app.UiThreadRule
import org.viptv.app.renderUntil
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import kotlin.math.abs
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PhoneLiveGridUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val clock = run {
        val origin = java.time.LocalDate.of(2026, 12, 10)
            .atTime(14, 30)
            .atZone(java.time.ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        LiveClock(originMillis = origin, nowMillis = origin + 24 * 60_000L)
    }

    private fun channel(
        id: String,
        number: String,
        name: String,
        detail: String,
        vararg programs: LiveProgram,
        displayName: String? = null,
        groupId: String? = null,
        emptySlot: Boolean = false,
        favorite: Boolean = false,
    ) = LiveChannel(
        card = Card(MediaIdentity(id, "live", emptyList()), provider_id = "xtream:1", title = name, badges = emptyList()),
        number = number,
        category = detail,
        programs = programs.toList(),
        id = id,
        groupId = groupId,
        favorite = favorite,
        emptySlot = emptySlot,
        displayName = displayName,
    )

    private val acceptanceChannels = listOf(
        channel(
            "cbs", "3625", "US (CBS 3625) | CBS News", "News",
            LiveProgram("daily", "The Daily Report", -30, 30, description = "Afternoon news desk."),
            LiveProgram("evening", "CBS Evening News", 30, 60, flag = "NEW", description = "Top stories of the day."),
            displayName = "CBS News",
            groupId = "news",
        ),
        channel(
            "msg", "3760", "MSG Sportsnet 2", "Sports",
            groupId = "sports",
            favorite = true,
        ),
        channel(
            "bbc", "3765", "BBC World News", "News",
            LiveProgram("bbc-world", "BBC World News", 15, 60, description = "Global headlines."),
            groupId = "news",
        ),
        channel(
            "nesn", "3778", "NESN", "Sports",
            LiveProgram("fame", "Outside the Fame", 0, 30, description = "Inside New England sports."),
            LiveProgram("pwhl", "PWHL Hockey : Seattle Torrent at San Jose Sea Lions", 30, 180, flag = "LIVE", description = "Live pro women's hockey."),
            groupId = "sports",
        ),
        channel(
            "gap", "3790", "FOX Sports", "Sports",
            LiveProgram("floor", "The Floor", -30, 28, description = "Short pre-game."),
            LiveProgram("beat", "99 to Beat", 30, 90, description = "Competition hour."),
            groupId = "sports",
        ),
        channel(
            "trail", "3810", "Local 5", "Boston, MA",
            LiveProgram("early", "Early Bulletin", 0, 30, description = "Ends at 3:00."),
            groupId = "news",
        ),
        channel(
            "slot", "8221", "FloSports 517", "FloSports event",
            groupId = "sports",
            emptySlot = true,
        ),
    )

    private fun phoneScene(
        width: Int = 390,
        height: Int = 844,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ) = ImageComposeScene(width, height, Density(1f)) {
        ViptvTheme(false) {
            CompositionLocalProvider(LocalLiveClock provides clock) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) { content() }
            }
        }
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

    private fun unmergedNodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> =
        listOf(node) + node.children.flatMap(::flatten)

    private fun texts(scene: ImageComposeScene): List<String> =
        unmergedNodes(scene).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { s -> s.text } }

    private fun nodeText(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }

    private var frame = 0L

    private fun frames(scene: ImageComposeScene, count: Int = 12) =
        repeat(count) { scene.render(frame++ * 16_666_667L).close() }

    private fun ImageComposeScene.waitFor(what: String, condition: () -> Boolean) {
        frame = renderUntil(from = frame, what = what, condition = condition)
    }

    @Test fun rendersAcceptanceRowsHeaderChipsStickyColumnAndRuler() {
        val scene = phoneScene {
            LiveScreen(
                channels = acceptanceChannels,
                television = false,
                start = 0,
                now = 24,
                watch = {},
                groupLabels = mapOf("sports" to "Sports", "news" to "News"),
                groupChanged = {},
                favoritesFilter = {},
                searchChanged = {},
            )
        }
        try {
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("Today") }
            val allTexts = texts(scene)
            assertTrue("Live" in allTexts, "header shows Live: $allTexts")
            assertTrue("7 channels" in allTexts, "header shows channel count: $allTexts")
            val tabLabels = nodes(scene)
                .filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab }
                .map(::nodeText)
            assertEquals(listOf("All", "Favourites", "Recent", "Sports", "News"), tabLabels)
            assertTrue("Today" in allTexts, "ruler starts with Today")
            assertTrue("‹" in allTexts, "programme started before window begins with ‹")
            assertTrue("The Daily Report" in allTexts)
            assertTrue("Outside the Fame" in allTexts)
            assertTrue("2:30 – 3:00" in allTexts, "NESN shows 2:30 – 3:00 under the now line: $allTexts")
            assertTrue("PWHL Hockey : Seattle Torrent at San Jose Sea Lions" in allTexts)
            assertTrue("LIVE" in allTexts, "LIVE badge follows title")
            assertTrue("NEW" in allTexts, "NEW badge follows title")
            assertTrue("Nothing scheduled" in allTexts, "empty event slot reads Nothing scheduled")
            assertTrue(allTexts.none { it.contains("Program information unavailable") })

            val msgLogo = nodes(scene).first {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains("MSG Sportsnet 2") } == true
            }
            assertEquals(72f, msgLogo.boundsInRoot.width, 1.5f, "sticky logo column is 72dp wide")
            assertEquals(56f, msgLogo.boundsInRoot.height, 1.5f, "rows are 56dp tall")

            val bbcRow = nodes(scene).first {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains("BBC World News") } == true
            }
            val bbcBlocks = nodes(scene).filter {
                it.config.contains(SemanticsActions.OnClick) &&
                    abs(it.boundsInRoot.top - bbcRow.boundsInRoot.top) < 2f &&
                    it.boundsInRoot.left > bbcRow.boundsInRoot.right
            }.sortedBy { it.boundsInRoot.left }
            assertTrue(bbcBlocks.size >= 2, "BBC World News has a Live gap block before its 2:45 programme")
            assertTrue(nodeText(bbcBlocks[0]).contains("Live"), "BBC World News starts with a Live block: ${nodeText(bbcBlocks[0])}")
            assertTrue(nodeText(bbcBlocks[1]).contains("BBC World News"), "BBC World News follows after 2:45: ${nodeText(bbcBlocks[1])}")

            val msgBlocks = nodes(scene).filter {
                it.config.contains(SemanticsActions.OnClick) &&
                    abs(it.boundsInRoot.top - msgLogo.boundsInRoot.top) < 2f &&
                    it.boundsInRoot.left > msgLogo.boundsInRoot.right
            }
            assertEquals(1, msgBlocks.size, "MSG Sportsnet 2 has one Live block across the window")
            assertTrue(nodeText(msgBlocks.single()).let { it.contains("Live") && it.contains("Sports") }, "MSG reads Live · Sports")

            val gapRow = nodes(scene).first {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains("FOX Sports") } == true
            }
            val gapBlocks = nodes(scene).filter {
                it.config.contains(SemanticsActions.OnClick) &&
                    abs(it.boundsInRoot.top - gapRow.boundsInRoot.top) < 2f &&
                    it.boundsInRoot.left > gapRow.boundsInRoot.right
            }.sortedBy { it.boundsInRoot.left }
            assertEquals(2, gapBlocks.size, "a 2-minute gap is absorbed by the block before")
            assertTrue(nodeText(gapBlocks[0]).contains("The Floor"))
            assertFalse(nodeText(gapBlocks[0]).contains("Live"))
            assertTrue(nodeText(gapBlocks[1]).contains("99 to Beat"))

            val trailRow = nodes(scene).first {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains("Local 5") } == true
            }
            val trailBlocks = nodes(scene).filter {
                it.config.contains(SemanticsActions.OnClick) &&
                    abs(it.boundsInRoot.top - trailRow.boundsInRoot.top) < 2f &&
                    it.boundsInRoot.left > trailRow.boundsInRoot.right
            }.sortedBy { it.boundsInRoot.left }
            assertEquals(2, trailBlocks.size, "trailing gap after 3:00 is a Live block")
            assertTrue(nodeText(trailBlocks[0]).contains("Early Bulletin"))
            assertTrue(nodeText(trailBlocks[1]).let { it.contains("Live") && it.contains("Boston, MA") })
        } finally { scene.close() }
    }

    @Test fun tappingLogoOnNowOrLivePlaysWhileLaterProgrammeOpensDetails() {
        val watched = mutableListOf<String>()
        val scene = phoneScene {
            LiveScreen(
                channels = acceptanceChannels,
                television = false,
                start = 0,
                now = 24,
                watch = { watched += it.id },
                favoriteChanged = {},
            )
        }
        try {
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("Outside the Fame") }

            val nesnLogo = nodes(scene).first {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains("NESN") } == true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            nesnLogo.config[SemanticsActions.OnClick].action!!.invoke()
            frames(scene)
            assertEquals(listOf("nesn"), watched, "tapping logo plays channel")

            val onNow = nodes(scene).first {
                it.config.contains(SemanticsActions.OnClick) && nodeText(it).contains("Outside the Fame")
            }
            onNow.config[SemanticsActions.OnClick].action!!.invoke()
            frames(scene)
            assertEquals(listOf("nesn", "nesn"), watched, "tapping on-now programme plays channel")

            val msgLogo = nodes(scene).first {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains("MSG Sportsnet 2") } == true
            }
            val msgLiveBlock = nodes(scene).first {
                it.config.contains(SemanticsActions.OnClick) &&
                    abs(it.boundsInRoot.top - msgLogo.boundsInRoot.top) < 2f &&
                    it.boundsInRoot.left > msgLogo.boundsInRoot.right
            }
            msgLiveBlock.config[SemanticsActions.OnClick].action!!.invoke()
            frames(scene)
            assertEquals(listOf("nesn", "nesn", "msg"), watched, "tapping Live block plays channel")

            val later = nodes(scene).first {
                it.config.contains(SemanticsActions.OnClick) && nodeText(it).contains("PWHL Hockey")
            }
            later.config[SemanticsActions.OnClick].action!!.invoke()
            scene.renderUntil(what = "programme detail sheet") {
                texts(scene).any { it.contains("Live pro women's hockey.") }
            }
            assertEquals(listOf("nesn", "nesn", "msg"), watched, "tapping later programme opens details instead of playing")
            assertTrue(texts(scene).contains("Watch"), "detail sheet offers Watch")
            assertTrue(texts(scene).contains("Favourite channel"), "detail sheet offers Favourite channel")

            val watchButton = nodes(scene).first {
                it.config.contains(SemanticsActions.OnClick) && nodeText(it) == "Watch"
            }
            watchButton.config[SemanticsActions.OnClick].action!!.invoke()
            frames(scene)
            assertEquals(listOf("nesn", "nesn", "msg", "nesn"), watched, "Watch in details plays the channel")
        } finally { scene.close() }
    }

    @Test fun jumpToNowAppearsWhenNowLineScrollsOutOfViewAndScrollsBack() {
        val scene = phoneScene {
            LiveScreen(
                channels = acceptanceChannels,
                television = false,
                start = 0,
                now = 24,
                watch = {},
            )
        }
        try {
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("Today") }
            assertFalse(texts(scene).contains("Jump to now"), "Jump to now is hidden while now line is visible")

            val rulerScroll = nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
            rulerScroll.config[SemanticsActions.ScrollBy].action!!.invoke(300f, 0f)
            scene.renderUntil(what = "Jump to now pill") { texts(scene).contains("Jump to now") }

            val scrolledValue = nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
                .config[SemanticsProperties.HorizontalScrollAxisRange].value()
            assertTrue(scrolledValue > 150f, "timeline scrolled right past now line: $scrolledValue")

            val pill = nodes(scene).first {
                it.config.contains(SemanticsActions.OnClick) && nodeText(it).contains("Jump to now")
            }
            pill.config[SemanticsActions.OnClick].action!!.invoke()
            scene.renderUntil(what = "scroll back to now") {
                !texts(scene).contains("Jump to now") &&
                    nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
                        .config[SemanticsProperties.HorizontalScrollAxisRange].value() < 1f
            }
        } finally { scene.close() }
    }

    @Test fun batchedGuideLoadFiresOnceOnSettleAndReplacesLiveBlocksInPlace() {
        val batched = mutableListOf<List<String>>()
        val singleRequested = mutableListOf<String>()
        var rows by mutableStateOf(
            listOf(
                channel("msg", "3760", "MSG Sportsnet 2", "Sports"),
                channel("nesn", "3778", "NESN", "Sports"),
            )
        )
        val scene = phoneScene {
            LiveScreen(
                channels = rows,
                television = false,
                start = 0,
                now = 24,
                watch = {},
                guideRequested = { singleRequested += it.id },
                guidesWanted = { batched += it.map(LiveChannel::id) },
            )
        }
        try {
            scene.waitFor(what = "batched guide request") { batched.isNotEmpty() }
            assertEquals(listOf(listOf("msg", "nesn")), batched, "visible rows load in one batched request")
            assertEquals(emptyList(), singleRequested, "phone grid never triggers per-channel guideRequested")

            val rulerScroll = nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
            rulerScroll.config[SemanticsActions.ScrollBy].action!!.invoke(90f, 0f)
            frames(scene, 40)
            val beforeScroll = nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
                .config[SemanticsProperties.HorizontalScrollAxisRange].value()
            assertTrue(beforeScroll > 50f, "scrolled horizontally before late guide arrived: $beforeScroll")

            rows = listOf(
                rows[0],
                rows[1].copy(
                    programs = listOf(
                        LiveProgram("fame", "Outside the Fame", 0, 30),
                        LiveProgram("pwhl", "PWHL Hockey : Seattle Torrent at San Jose Sea Lions", 30, 180, flag = "LIVE"),
                    )
                ),
            )
            scene.waitFor(what = "late guide replacement") { texts(scene).contains("Outside the Fame") }
            frames(scene, 10)
            val afterScroll = nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
                .config[SemanticsProperties.HorizontalScrollAxisRange].value()
            assertEquals(beforeScroll, afterScroll, 0.5f, "late guide updates in place without moving horizontal scroll")
            assertEquals(1, batched.size, "arriving guides do not re-trigger another batch request")
        } finally { scene.close() }
    }

    @Test fun blockFillsReflectOnNowRaisedAndLaterSurfaceAndFocusedPrimary() {
        var inputMode: InputModeManager? = null
        val scene = phoneScene {
            inputMode = LocalInputModeManager.current
            LiveScreen(
                channels = listOf(
                    channel(
                        "nesn", "3778", "NESN", "Sports",
                        LiveProgram("fame", "Outside the Fame", 0, 30),
                        LiveProgram("pwhl", "PWHL Hockey", 30, 180, flag = "LIVE"),
                    ),
                    channel("msg", "3760", "MSG Sportsnet 2", "Sports"),
                ),
                television = false,
                start = 0,
                now = 24,
                watch = {},
            )
        }
        try {
            scene.waitFor(what = "NESN row") { texts(scene).contains("Outside the Fame") }
            val onNowBounds = nodes(scene).first { nodeText(it).contains("Outside the Fame") }.boundsInRoot
            val laterBounds = nodes(scene).first { nodeText(it).contains("PWHL Hockey") }.boundsInRoot
            scene.render(frame++ * 16_666_667L).use { image ->
                Bitmap.makeFromImage(image).use { bmp ->
                    val onNowColor = bmp.getColor((onNowBounds.left + 8f).toInt(), (onNowBounds.bottom - 4f).toInt())
                    val laterColor = bmp.getColor((laterBounds.left + 8f).toInt(), (laterBounds.bottom - 4f).toInt())
                    assertEquals(Palette.raised.toArgb(), onNowColor, "on-now block uses raised fill")
                    assertEquals(Palette.surface.toArgb(), laterColor, "later block uses surface fill")
                }
            }
            assertTrue(inputMode!!.requestInputMode(InputMode.Keyboard))
            frames(scene, 2)
            val laterNode = nodes(scene).first {
                it.config.contains(SemanticsActions.RequestFocus) && nodeText(it).contains("PWHL Hockey")
            }
            assertTrue(laterNode.config[SemanticsActions.RequestFocus].action!!.invoke(), "programme block accepts focus")
            frames(scene, 6)
            val focusedNodes = nodes(scene).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map { "${it.id}:${nodeText(it)}" }
            val focusedLater = nodes(scene).first { it.config.contains(SemanticsActions.RequestFocus) && nodeText(it).contains("PWHL Hockey") }
            assertEquals(true, focusedLater.config.getOrNull(SemanticsProperties.Focused),
                "PWHL Hockey (id=${focusedLater.id}, was=${laterNode.id}, inputMode=${inputMode.inputMode}, focused=$focusedNodes) reports Focused=true")
            val focusedBounds = focusedLater.boundsInRoot
            scene.render(frame++ * 16_666_667L).use { image ->
                Bitmap.makeFromImage(image).use { bmp ->
                    val sampleX = (focusedBounds.left + 8f).toInt().coerceIn(80, 380)
                    val focusedColor = bmp.getColor(sampleX, (focusedBounds.bottom - 4f).toInt())
                    assertEquals(Palette.text.toArgb(), focusedColor, "focused programme block fills with text.primary (bounds=$focusedBounds, x=$sampleX)")
                }
            }
            val msgLogo = nodes(scene).first {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains("MSG Sportsnet 2") } == true
            }
            val liveBlock = nodes(scene).first {
                it.config.contains(SemanticsActions.RequestFocus) &&
                    abs(it.boundsInRoot.top - msgLogo.boundsInRoot.top) < 2f &&
                    it.boundsInRoot.left > msgLogo.boundsInRoot.right
            }
            val liveBounds = liveBlock.boundsInRoot
            assertTrue(liveBlock.config[SemanticsActions.RequestFocus].action!!.invoke(), "Live block accepts focus")
            frames(scene, 6)
            scene.render(frame++ * 16_666_667L).use { image ->
                Bitmap.makeFromImage(image).use { bmp ->
                    val focusedLiveColor = bmp.getColor((liveBounds.left + 8f).toInt(), (liveBounds.bottom - 4f).toInt())
                    assertEquals(Palette.text.toArgb(), focusedLiveColor, "focused Live block fills with text.primary")
                }
            }
        } finally { scene.close() }
    }

    @Test fun recentChipListsRecentChannelsNewestFirst() {
        var recentAsked = 0
        val scene = phoneScene {
            LiveScreen(
                channels = acceptanceChannels,
                television = false,
                start = 0,
                now = 24,
                watch = {},
                recent = listOf("far", "nesn"),
                recentChannels = listOf(channel("far", "9001", "Far Away TV", "Elsewhere")),
                recentWanted = { recentAsked++ },
            )
        }
        try {
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("Recent") }
            val recentTab = nodes(scene).single {
                it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && nodeText(it) == "Recent"
            }
            recentTab.config[SemanticsActions.OnClick].action!!.invoke()
            scene.renderUntil(what = "Recent channels") {
                texts(scene).contains("Far Away TV") && !texts(scene).contains("MSG Sportsnet 2")
            }
            assertEquals(1, recentAsked)
            val shown = texts(scene)
            assertTrue(shown.indexOf("Far Away TV") < shown.indexOf("NESN"), "newest first: $shown")
        } finally { scene.close() }
    }

    @Test fun landscapePhoneUsesTheGridLayoutWithoutCramping() {
        val scene = phoneScene(width = 844, height = 390) {
            LiveScreen(
                channels = acceptanceChannels,
                television = false,
                start = 0,
                now = 24,
                watch = {},
                groupLabels = mapOf("sports" to "Sports", "news" to "News"),
                groupChanged = {},
                favoritesFilter = {},
                searchChanged = {},
            )
        }
        try {
            scene.renderUntil(what = "landscape phone grid") { texts(scene).contains("Today") }
            val allTexts = texts(scene)
            assertTrue("Today" in allTexts, "landscape uses phone time grid")
            assertTrue("Outside the Fame" in allTexts)
            assertFalse(allTexts.contains("Full guide"), "landscape phone never renders desktop Full guide button")
        } finally { scene.close() }
    }

    @Test fun capturePhoneRendersWhenRequested() {
        val dir = System.getenv("VIPTV_PHONE_LIVE_CAPTURE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val unguided = acceptanceChannels.map { it.copy(programs = emptyList()) }
        val cases = listOf(
            Triple("phone-390x844-with-guide", 390 to 844, acceptanceChannels),
            Triple("phone-390x844-without-guide", 390 to 844, unguided),
            Triple("phone-844x390-with-guide", 844 to 390, acceptanceChannels),
            Triple("phone-844x390-without-guide", 844 to 390, unguided),
        )
        for ((name, size, rows) in cases) {
            frame = 0L
            val scene = phoneScene(width = size.first, height = size.second) {
                LiveScreen(
                    channels = rows,
                    television = false,
                    start = 0,
                    now = 24,
                    watch = {},
                    groupLabels = mapOf("sports" to "Sports", "news" to "News", "movies" to "Movies"),
                    groupChanged = {},
                    favoritesFilter = {},
                    sources = mapOf("xtream:1" to "Main IPTV", "m3u:2" to "Backup"),
                    selectedSource = null,
                    sourceChanged = {},
                    searchChanged = {},
                    playing = rows.firstOrNull(),
                )
            }
            try {
                scene.waitFor(what = name) { texts(scene).contains("Today") }
                frames(scene, 10)
                scene.render(frame++ * 16_666_667L).use { image ->
                    image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) }
                }
                if (name == "phone-390x844-with-guide") {
                    val timeline = nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
                    timeline.config[SemanticsActions.ScrollBy].action!!.invoke(300f, 0f)
                    scene.waitFor(what = "Jump to now render") { texts(scene).contains("Jump to now") }
                    frames(scene, 20)
                    scene.render(frame++ * 16_666_667L).use { image ->
                        image.encodeToData()!!.use { File(dir, "phone-390x844-jump-to-now.png").writeBytes(it.bytes) }
                    }
                }
            } finally { scene.close() }
        }
    }
}
