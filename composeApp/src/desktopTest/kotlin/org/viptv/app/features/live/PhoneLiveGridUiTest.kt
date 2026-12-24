package org.viptv.app.features.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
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
import org.viptv.app.components.LocalBottomBarFades
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.PhoneBottomBar
import org.viptv.app.components.bottomBarClearance
import org.viptv.app.components.bottomBarSlide
import org.viptv.app.renderUntil
import org.viptv.app.state.Screen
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

    private fun dropdown(scene: ImageComposeScene, label: String) = nodes(scene).single {
        it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList && nodeText(it) == label
    }

    private fun pick(scene: ImageComposeScene, label: String) {
        val row = nodes(scene).single {
            it.config.getOrNull(SemanticsProperties.Role) in listOf(Role.RadioButton, Role.Checkbox) && nodeText(it).startsWith(label)
        }
        assertTrue(row.config[SemanticsActions.OnClick].action!!.invoke())
    }

    private fun channelCell(scene: ImageComposeScene, name: String) = nodes(scene).first {
        it.config.contains(SemanticsActions.OnClick) &&
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains(name) } == true
    }

    private fun tile(scene: ImageComposeScene, name: String) = unmergedNodes(scene).first {
        it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideChannelTileTag &&
            channelCell(scene, name).boundsInRoot.let { row -> abs(it.boundsInRoot.top - row.top) < 1f }
    }.boundsInRoot

    private fun stripName(scene: ImageComposeScene, name: String): SemanticsNode {
        val row = channelCell(scene, name).boundsInRoot
        val column = tile(scene, name)
        return unmergedNodes(scene).first { nodeText(it) == name && it.boundsInRoot.left >= column.right &&
            it.boundsInRoot.top >= row.top - 1f && it.boundsInRoot.bottom <= row.bottom + 1f }
    }

    private fun rowBlocks(scene: ImageComposeScene, name: String): List<SemanticsNode> {
        val row = channelCell(scene, name).boundsInRoot
        val column = tile(scene, name)
        return nodes(scene).filter {
            it.config.contains(SemanticsActions.OnClick) &&
                it.boundsInRoot.top >= row.top - 1f && it.boundsInRoot.bottom <= row.bottom + 1f &&
                it.boundsInRoot.left > column.right && it.boundsInRoot.width < row.width - 1f
        }.sortedBy { it.boundsInRoot.left }
    }

    @Test fun rendersControlsPanelNamedChannelColumnAndAcceptanceRows() {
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
                favoriteChanged = {},
                searchChanged = {},
                organize = {},
            )
        }
        try {
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("Channel") }
            val allTexts = texts(scene)
            assertTrue(nodes(scene).any { it.config.contains(SemanticsActions.SetText) }, "Search channels field")
            dropdown(scene, "Group: All")
            assertTrue("Favourites" in allTexts && "Organize" in allTexts, "Favourites and Organize chips: $allTexts")
            assertTrue(nodes(scene).none { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab }, "no chip strip of tabs")
            assertFalse(allTexts.any { it.endsWith(" channels") && it.first().isDigit() }, "no channel count header: $allTexts")
            assertTrue("3625 · CBS News" in allTexts, "panel names the selected channel: $allTexts")
            assertTrue("Watch" in allTexts && "Full guide" in allTexts, "panel actions: $allTexts")
            assertTrue(nodes(scene).any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Favourite channel") == true },
                "the star carries Favourite channel")

            val column = tile(scene, "MSG Sportsnet 2")
            assertTrue(column.width <= 64f, "channel column is at most 64 wide: $column")
            for (name in listOf("CBS News", "MSG Sportsnet 2", "BBC World News", "NESN", "FOX Sports", "Local 5")) {
                val label = stripName(scene, name).boundsInRoot
                val blocks = rowBlocks(scene, name)
                assertTrue(label.left >= tile(scene, name).right && blocks.all { label.bottom <= it.boundsInRoot.top + 1f },
                    "$name is written in the strip above its programmes: $label")
            }

            assertTrue("‹" in allTexts, "programme started before window begins with ‹")
            assertTrue("PWHL Hockey : Seattle Torrent at San Jose Sea Lions" in allTexts)
            assertTrue("LIVE" in allTexts && "NEW" in allTexts, "LIVE and NEW flags")
            assertTrue("Nothing scheduled" in allTexts, "empty event slot reads Nothing scheduled")
            assertTrue(allTexts.none { it.contains("Program information unavailable") })

            val bbc = rowBlocks(scene, "BBC World News")
            assertTrue(nodeText(bbc[0]).contains("Live"), "BBC starts with a Live block: ${nodeText(bbc[0])}")
            assertTrue(nodeText(bbc[1]).contains("BBC World News") && nodeText(bbc[1]).contains("2:45"), "title over start time: ${nodeText(bbc[1])}")
            val msg = rowBlocks(scene, "MSG Sportsnet 2")
            assertEquals(1, msg.size, "MSG Sportsnet 2 has one Live block across the window")
            assertTrue(nodeText(msg.single()).let { it.contains("Live") && it.contains("Sports") })
            val gap = rowBlocks(scene, "FOX Sports")
            assertEquals(2, gap.size, "a 2-minute gap is absorbed by the block before")
            val trail = rowBlocks(scene, "Local 5")
            assertEquals(2, trail.size, "trailing gap after 3:00 is a Live block")
            assertTrue(nodeText(trail[1]).let { it.contains("Live") && it.contains("Boston, MA") })
        } finally { scene.close() }
    }

    @Test fun groupSelectionHoldsThroughTheServerAnswer() {
        var group by mutableStateOf<String?>(null)
        var labels by mutableStateOf(mapOf("sports" to "Sports", "news" to "News"))
        var rows by mutableStateOf(acceptanceChannels)
        val scene = phoneScene {
            LiveScreen(
                channels = rows,
                television = false,
                start = 0,
                now = 24,
                watch = {},
                groupLabels = labels,
                groupChanged = { group = it },
                group = group,
                favoritesFilter = {},
            )
        }
        try {
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("Channel") }
            assertTrue(dropdown(scene, "Group: All").config[SemanticsActions.OnClick].action!!.invoke())
            scene.renderUntil(what = "the group sheet") { nodes(scene).any { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton } }
            pick(scene, "Sports")
            scene.render(frame++ * 16_666_667L).close()
            dropdown(scene, "Group: Sports")
            assertEquals("sports", group)

            rows = acceptanceChannels.filter { it.groupId == "sports" }
            labels = emptyMap()
            frames(scene, 20)
            dropdown(scene, "Group: Sports")
            assertFalse(texts(scene).contains("CBS News"), "news channels left with the group")

            rows = rows.map { it.copy() }
            frames(scene, 20)
            dropdown(scene, "Group: Sports")
        } finally { scene.close() }
    }

    @Test fun thePanelFollowsTheTappedRowInTheSameFrame() {
        val watched = mutableListOf<String>()
        val scene = phoneScene {
            LiveScreen(channels = acceptanceChannels, television = false, start = 0, now = 24, watch = { watched += it.id }, favoriteChanged = {})
        }
        try {
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("3625 · CBS News") }
            channelCell(scene, "NESN").config[SemanticsActions.OnClick].action!!.invoke()
            scene.render(frame++ * 16_666_667L).close()
            assertTrue("3778 · NESN" in texts(scene), "panel shows NESN in the next frame: ${texts(scene)}")
            assertTrue(texts(scene).count { it == "Outside the Fame" } >= 2, "panel and grid both show the programme on now")
            assertEquals(emptyList(), watched, "the first tap selects, it does not play")

            nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && nodeText(it).contains("PWHL Hockey") }
                .config[SemanticsActions.OnClick].action!!.invoke()
            scene.render(frame++ * 16_666_667L).close()
            assertTrue(texts(scene).any { it.startsWith("Starts at") }, "a later programme shows when it starts: ${texts(scene)}")
            assertEquals(emptyList(), watched, "a later programme never plays")

            channelCell(scene, "MSG Sportsnet 2").config[SemanticsActions.OnClick].action!!.invoke()
            scene.render(frame++ * 16_666_667L).close()
            assertTrue("3760 · MSG Sportsnet 2" in texts(scene))
            assertTrue("No programme guide for this channel" in texts(scene), "a channel without guide says so: ${texts(scene)}")
        } finally { scene.close() }
    }

    @Test fun watchAndASecondTapOnTheSelectedRowPlay() {
        val watched = mutableListOf<String>()
        val scene = phoneScene {
            LiveScreen(channels = acceptanceChannels, television = false, start = 0, now = 24, watch = { watched += it.id }, favoriteChanged = {})
        }
        try {
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("3625 · CBS News") }
            nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && nodeText(it) == "Watch" }
                .config[SemanticsActions.OnClick].action!!.invoke()
            assertEquals(listOf("cbs"), watched, "Watch plays the selected channel")

            channelCell(scene, "NESN").config[SemanticsActions.OnClick].action!!.invoke()
            frames(scene, 2)
            channelCell(scene, "NESN").config[SemanticsActions.OnClick].action!!.invoke()
            assertEquals(listOf("cbs", "nesn"), watched, "a second tap on the selected channel plays it")

            nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && nodeText(it).contains("Outside the Fame") && it.boundsInRoot.left > tile(scene, "NESN").right &&
                it.config.contains(SemanticsActions.RequestFocus) }.config[SemanticsActions.OnClick].action!!.invoke()
            assertEquals(listOf("cbs", "nesn", "nesn"), watched, "the selected row's block on now plays")

            rowBlocks(scene, "MSG Sportsnet 2").single().config[SemanticsActions.OnClick].action!!.invoke()
            frames(scene, 2)
            assertEquals(listOf("cbs", "nesn", "nesn"), watched, "another row's Live block selects first")
            rowBlocks(scene, "MSG Sportsnet 2").single().config[SemanticsActions.OnClick].action!!.invoke()
            assertEquals(listOf("cbs", "nesn", "nesn", "msg"), watched, "then plays")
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
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("Channel") }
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

    @Test fun jumpToNowIsNotDarkenedByTheTabBarsFade() {
        val scene = phoneScene {
            Box {
                CompositionLocalProvider(LocalBottomClearance provides bottomBarClearance(), LocalBottomBarFades provides true) {
                    LiveScreen(channels = acceptanceChannels, television = false, start = 0, now = 24, watch = {})
                }
                Box(Modifier.align(Alignment.BottomCenter)) { PhoneBottomBar(Screen.Live, {}, bottomBarSlide(hidden = false)) }
            }
        }
        try {
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("Channel") }
            nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
                .config[SemanticsActions.ScrollBy].action!!.invoke(300f, 0f)
            scene.renderUntil(what = "Jump to now pill") { texts(scene).contains("Jump to now") }
            frames(scene, 30)
            val pill = nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && nodeText(it).contains("Jump to now") }.boundsInRoot
            val betweenDotAndText = pill.left.toInt() + 27
            scene.render(frame++ * 16_666_667L).use(Bitmap::makeFromImage).use { shown ->
                val darkened = (pill.top.toInt() + 1 until pill.bottom.toInt() - 1).filter { shown.getColor(betweenDotAndText, it) != Palette.text.toArgb() }
                assertTrue(pill.height > 30f && darkened.isEmpty(), "the pill $pill is another colour at $darkened")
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

    @Test fun blockFillsReflectChosenOnNowLiftedAndLaterSurfaceAndFocusedPrimary() {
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
            val onNowBounds = nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && nodeText(it).contains("Outside the Fame") }.boundsInRoot
            val laterBounds = nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && nodeText(it).contains("PWHL Hockey") }.boundsInRoot
            scene.render(frame++ * 16_666_667L).use { image ->
                Bitmap.makeFromImage(image).use { bmp ->
                    val onNowColor = bmp.getColor((onNowBounds.left + 8f).toInt(), (onNowBounds.bottom - 4f).toInt())
                    val laterColor = bmp.getColor((laterBounds.left + 8f).toInt(), (laterBounds.bottom - 4f).toInt())
                    assertEquals(Palette.surface3.toArgb(), onNowColor, "the chosen on-now block uses the ringed surface3 fill")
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
            val liveBlock = rowBlocks(scene, "MSG Sportsnet 2").single()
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

    @Test fun recentGroupListsRecentChannelsNewestFirst() {
        var recentAsked = 0
        var visiting by mutableStateOf(true)
        val scene = phoneScene {
            val routes = rememberSaveableStateHolder()
            if (visiting) routes.SaveableStateProvider("live") { LiveScreen(
                channels = acceptanceChannels,
                television = false,
                start = 0,
                now = 24,
                watch = {},
                groupLabels = mapOf("sports" to "Sports"),
                groupChanged = {},
                recent = listOf("far", "nesn"),
                recentChannels = listOf(channel("far", "9001", "Far Away TV", "Elsewhere")),
                recentWanted = { recentAsked++ },
            ) }
        }
        try {
            scene.renderUntil(what = "the phone grid") { texts(scene).contains("Channel") }
            assertTrue(dropdown(scene, "Group: All").config[SemanticsActions.OnClick].action!!.invoke())
            scene.renderUntil(what = "the group sheet") { nodes(scene).any { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton } }
            pick(scene, "Recent")
            scene.renderUntil(what = "Recent channels") {
                texts(scene).contains("Far Away TV") && !texts(scene).contains("MSG Sportsnet 2")
            }
            dropdown(scene, "Group: Recent")
            assertEquals(1, recentAsked)
            scene.renderUntil(what = "the closed group sheet") { nodes(scene).none { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton } }
            val shown = texts(scene)
            assertTrue(shown.indexOf("Far Away TV") < shown.lastIndexOf("NESN"), "newest first: $shown")
            visiting = false; frames(scene)
            visiting = true; frames(scene, 1)
            dropdown(scene, "Group: Recent")
            assertEquals(shown, texts(scene), "Back keeps the Recent group")
        } finally { scene.close() }
    }

    @Test fun landscapePutsControlsOnOneLineAndThePanelInAStrip() {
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
                favoriteChanged = {},
                searchChanged = {},
            )
        }
        try {
            scene.renderUntil(what = "landscape phone grid") { texts(scene).contains("Channel") }
            val search = nodes(scene).first { it.config.contains(SemanticsActions.SetText) }.boundsInRoot
            val group = dropdown(scene, "Group: All").boundsInRoot
            assertTrue(abs(search.center.y - group.center.y) < 12f, "search and chips share a line: $search / $group")
            val watch = nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && nodeText(it) == "Watch" }.boundsInRoot
            val channelLine = unmergedNodes(scene).first { nodeText(it) == "3625 · CBS News" }.boundsInRoot
            assertTrue(abs(watch.center.y - channelLine.center.y) < 24f, "the panel is one strip: $watch / $channelLine")
            val header = unmergedNodes(scene).first { nodeText(it) == "Channel" }.boundsInRoot
            assertTrue(header.top < 160f, "the grid keeps most of the height: $header")
            val cell = tile(scene, "CBS News")
            assertTrue(cell.width <= 64f, "landscape channel column is at most 64 wide: $cell")
        } finally { scene.close() }
    }

    @Test fun everyNameReadsInFullAndStaysPinnedOnEveryPhoneSize() {
        val rows = acceptanceChannels.map { if (it.id == "msg") it.copy(qualityLabel = "FHD") else it }
        for ((width, height) in phoneSizes) for (set in listOf(rows, longNameChannels)) {
            frame = 0L
            val scene = phoneScene(width, height) {
                LiveScreen(channels = set, television = false, start = 0, now = 24, watch = {}, favoriteChanged = {})
            }
            try {
                scene.renderUntil(what = "the phone grid at ${width}x$height") { texts(scene).contains("Channel") }
                val viewport = nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }.boundsInRoot
                fun shown() = set.filter { channel ->
                    nodes(scene).any { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.endsWith(channel.name) } == true &&
                        node.boundsInRoot.height >= node.size.height - 0.5f }
                }
                fun check(stage: String): Map<String, Float> = shown().associate { channel ->
                    val name = stripName(scene, channel.name)
                    val bounds = name.boundsInRoot
                    val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                    assertTrue(name.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                    val layout = layouts.single()
                    assertEquals(channel.name.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true),
                        "${channel.name} reads in full at ${width}x$height $stage")
                    assertTrue(bounds.left >= viewport.left - 1f && bounds.right <= viewport.right + 1f,
                        "${channel.name} stays inside the viewport at ${width}x$height $stage: $bounds / $viewport")
                    assertTrue(tile(scene, channel.name).width <= 64f, "the column is at most 64 wide at ${width}x$height")
                    channel.name to bounds.left
                }
                assertTrue(shown().size >= 3, "rows are on screen at ${width}x$height")
                val selected = set.first()
                val panel = unmergedNodes(scene).first { nodeText(it) == "${selected.number} · ${selected.name}" }
                val panelLayouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                assertTrue(panel.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(panelLayouts))
                val panelLayout = panelLayouts.single()
                assertEquals(panelLayout.layoutInput.text.text.length, panelLayout.getLineEnd(panelLayout.lineCount - 1, visibleEnd = true),
                    "the panel channel name reads in full at ${width}x$height")
                assertTrue(panelLayout.lineCount <= 2, "the panel channel name takes at most two lines at ${width}x$height: ${panelLayout.lineCount}")
                if (set === rows) assertEquals(1, panelLayout.lineCount, "a short panel channel name stays on one line at ${width}x$height")
                val before = check("at rest")
                nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
                    .config[SemanticsActions.ScrollBy].action!!.invoke(120 * 6.5f, 0f)
                frames(scene, 20)
                val after = check("after a 2h scroll")
                for ((name, left) in after) before[name]?.let { assertEquals(it, left, 0.5f, "$name stays pinned at ${width}x$height") }
                if (set === rows) {
                    val msg = stripName(scene, "MSG Sportsnet 2").boundsInRoot
                    val badge = unmergedNodes(scene).first { nodeText(it) == "FHD" }.boundsInRoot
                    assertTrue(badge.top >= msg.top - 1f && (badge.left >= msg.right || badge.top >= msg.bottom - 1f),
                        "FHD follows the name in the strip at ${width}x$height: $badge / $msg")
                }
            } finally { scene.close() }
        }
        val veryLong = "Northline Sports 6 · 2026 Lakeside Championship Games: Harbor City vs Northfield, Semi-final Two, Live from the Arena"
        for ((width, height) in phoneSizes) {
            frame = 0L
            val only = channel("long-panel", "4499", veryLong, "Sports")
            val scene = phoneScene(width, height) {
                LiveScreen(channels = listOf(only), television = false, start = 0, now = 24, watch = {}, favoriteChanged = {})
            }
            try {
                scene.renderUntil(what = "the phone panel at ${width}x$height") { texts(scene).contains("Channel") }
                val panel = unmergedNodes(scene).first { nodeText(it) == "4499 · $veryLong" }
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                assertTrue(panel.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                assertEquals(2, layouts.single().lineCount, "an over-long panel channel name wraps to two lines at ${width}x$height")
            } finally { scene.close() }
        }
    }

    @Test fun theLandscapeStripTileReadsPlayingAlone() {
        val scene = phoneScene(width = 844, height = 390) {
            LiveScreen(channels = acceptanceChannels, television = false, start = 0, now = 24, watch = {}, playing = acceptanceChannels[3])
        }
        try {
            scene.renderUntil(what = "the landscape strip") { texts(scene).contains("Playing") }
            assertTrue(texts(scene).none { it.startsWith("Playing ·") }, "the strip tile drops the channel: ${texts(scene)}")
        } finally { scene.close() }
    }

    private val longNameChannels = listOf(
        channel("espn-dep", "4410", "ESPN Deportes Plus Alternate Feed", "Sports",
            LiveProgram("futbol", "Fútbol Picante", -20, 40), groupId = "long", favorite = true),
        channel("nbc-celtics", "4421", "NBC Sports Boston Celtics Overflow 4K", "Sports",
            LiveProgram("celtics", "Celtics Pregame Live", 0, 30, flag = "LIVE"), groupId = "long").copy(qualityLabel = "4K"),
        channel("bein", "4433", "beIN SPORTS XTRA en Español Event Channel 12", "Sports", groupId = "long"),
        channel("sky-main", "4440", "Sky Sports Main Event Ultra HD Backup", "Sports",
            LiveProgram("mnf", "Monday Night Football", -10, 110), groupId = "long").copy(qualityLabel = "HD"),
    )

    private val phoneSizes = listOf(390 to 844, 360 to 800, 844 to 390)

    @Test fun capturePhoneRendersWhenRequested() {
        val dir = System.getenv("VIPTV_PHONE_LIVE_CAPTURE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val rows = acceptanceChannels.map { if (it.id == "msg") it.copy(qualityLabel = "FHD") else it } + longNameChannels
        val labels = mapOf("sports" to "Sports", "news" to "News", "long" to "Long names")
        class State(val name: String, val channels: List<LiveChannel>, val search: String = "", val group: String? = null,
            val playing: LiveChannel? = null, val scroll: Float = 0f)
        val states = listOf(
            State("rest", rows),
            State("scroll-2h", rows, scroll = 120 * 6.5f),
            State("playing", rows, playing = rows.first { it.id == "nesn" }),
            State("search-sport", rows.filter { it.name.contains("sport", ignoreCase = true) }, search = "sport"),
            State("long-names", longNameChannels, group = "long"),
        )
        for (state in states) for ((width, height) in phoneSizes) {
            frame = 0L
            val scene = phoneScene(width, height) {
                LiveScreen(
                    channels = state.channels, television = false, start = 0, now = 24, watch = {},
                    groupLabels = labels, groupChanged = {}, group = state.group, favoritesFilter = {},
                    search = state.search, searchChanged = {}, playing = state.playing, favoriteChanged = {}, organize = {},
                )
            }
            try {
                scene.waitFor(what = "${state.name} ${width}x$height") { texts(scene).contains("Channel") }
                if (state.scroll > 0f) {
                    nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
                        .config[SemanticsActions.ScrollBy].action!!.invoke(state.scroll, 0f)
                }
                frames(scene, 20)
                scene.render(frame++ * 16_666_667L).use { image ->
                    image.encodeToData()!!.use { File(dir, "${state.name}-${width}x$height.png").writeBytes(it.bytes) }
                }
            } finally { scene.close() }
        }
    }
}
