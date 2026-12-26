package org.viptv.app

import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.connect
import org.viptv.app.state.editProfile
import org.viptv.app.state.manageProfiles
import org.viptv.app.state.nameProfileSetup
import org.viptv.app.state.navigate
import org.viptv.app.state.refresh
import org.viptv.app.state.registerAccount
import org.viptv.app.state.renameProfile
import org.viptv.app.state.restore
import org.viptv.app.state.selectProfile
import org.viptv.app.state.submitProfilePin
import org.viptv.app.connection.SavedRemoteSession
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@TestTimeout(600)
@RunWith(CaseRunner::class)
class ChangeServerWalkTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    enum class From(val coldStart: Boolean = false) {
        ColdStart(true), ColdStartWithDownloads(true), SignIn, Home, Library, Settings, Profiles, ProfilePin, ProfileEdit, FirstProfile, RecoveryCode
    }

    private class Walked(val layout: WalkLayout, val from: From, val outage: Outage, val route: List<String>, val problems: List<String>)

    private val starts = From.entries.filter { it != From.ColdStartWithDownloads }
    private val touchStarts = From.entries

    @Test @Each("touchStarts") fun phone(from: From) = everyOutageReachesAnotherServer(WalkLayout.Phone, from)
    @Test @Each("touchStarts") fun tablet(from: From) = everyOutageReachesAnotherServer(WalkLayout.Tablet, from)
    @Test @Each("starts") fun desktop(from: From) = everyOutageReachesAnotherServer(WalkLayout.Desktop, from)
    @Test @Each("starts") fun television(from: From) = everyOutageReachesAnotherServer(WalkLayout.Tv, from)

    private fun everyOutageReachesAnotherServer(layout: WalkLayout, from: From) {
        val walks = Outage.entries.map { outage -> walk(layout, from, outage) }
        System.getenv("VIPTV_WALK_TABLE_DIR")?.let { report(File(it), layout, from, walks) }
        val stuck = walks.filter { it.problems.isNotEmpty() }
        assertEquals(emptyList(), stuck.map { "${it.outage}: ${it.problems.joinToString("; ")} (${it.route.joinToString(" > ")})" },
            "$layout, $from: ${stuck.size} of ${walks.size} states strand the viewer")
    }

    private fun walk(layout: WalkLayout, from: From, outage: Outage): Walked {
        val route = mutableListOf<String>()
        val problems = mutableListOf<String>()
        val pictures = System.getenv("VIPTV_WALK_CAPTURE_DIR")?.takeIf { outage == Outage.Unreachable }?.let(::File)
        val app = ServerOutageApp(layout, deterministicImages, downloaded = from == From.ColdStartWithDownloads, density = if (pictures != null && !layout.desktop) 2f else 1f)
        attempt(problems) { app.use {
            val picture: (String) -> Unit = { step -> pictures?.let { app.capture(File(it, "${layout.name}-$from-$step.png".lowercase())) } }
            fun focus(where: String) { if (layout.television && app.focused() == null) problems += "nothing has the focus $where" }
            app.open(from, outage)
            picture("0")
            focus("at the start")
            val signedIn = app.store.saved?.origin == OLD_SERVER
            val left = app.reachSignIn(route) { picture("${route.size}") }
            if (left == null) problems += "no way to another server from ${app.place()}"
            else {
                focus("on the sign-in screen")
                app.signIn(TYPO_SERVER)
                app.until("the answer about a server that does not exist") { !app.state.busy }
                picture("no-answer")
                if (signedIn) {
                    if (app.store.saved?.origin != OLD_SERVER) problems += "the old session is gone"
                    if (!app.returnToOldServer()) problems += "no way back to the old server"
                    else {
                        focus("after the way back")
                        if (app.place() != left) problems += "the way back ends on ${app.place()} instead of $left"
                        if (app.reachSignIn(mutableListOf()) == null) problems += "no second way to another server from ${app.place()}"
                    }
                }
                if (app.state.screen == Screen.Connect) {
                    if (outage == Outage.NoNetwork) app.lose(Outage.Unreachable)
                    app.signIn(NEW_SERVER)
                    app.until("the new server") { app.controller.connection?.origin == NEW_SERVER && app.state.selectedProfile == "n1" }
                    if (app.store.saved?.origin != NEW_SERVER) problems += "the new session is not saved"
                }
                val elsewhere = app.engine?.overview?.value?.otherServers?.count ?: 0
                if (app.state.downloads.isNotEmpty()) problems += "the new server lists the old server's downloads"
                if (elsewhere != app.records.size) problems += "the downloads are gone"
            }
        } }
        return Walked(layout, from, outage, route, problems)
    }

    private fun attempt(problems: MutableList<String>, step: () -> Unit) {
        try { step() }
        catch (failure: Throwable) {
            if (failure !is IllegalStateException && failure !is AssertionError) throw failure
            problems += failure.message.orEmpty().take(400)
        }
    }

    private fun ServerOutageApp.open(from: From, outage: Outage) {
        if (from.coldStart) {
            store.saved = SavedRemoteSession(OLD_SERVER, "refresh-0", "family-old.example")
            store.last = alex
            lose(outage)
            controller.restore("/memory/local.sqlite")
            wait(10.seconds)
            return
        }
        if (from == From.SignIn) {
            controller.restore("/memory/local.sqlite")
            frames()
            lose(outage)
            controller.connect(OLD_SERVER, "alex", "a long password")
            wait(1.seconds)
            return
        }
        if (from == From.RecoveryCode) {
            controller.restore("/memory/local.sqlite")
            frames()
            controller.registerAccount(OLD_SERVER, "alex", "Alex", "a long password")
            until("the recovery code") { state.screen == Screen.RecoveryCodes && !state.busy }
            check(press("I saved my recovery code")) { "the recovery code cannot be ticked off" }
            lose(outage)
            check(press("Continue")) { "Continue is out of reach" }
            wait(1.seconds)
            return
        }
        if (from in listOf(From.Profiles, From.ProfilePin, From.ProfileEdit, From.FirstProfile)) servers.oldProfile = null
        servers.firstProfile = from == From.FirstProfile
        controller.restore("/memory/local.sqlite")
        frames()
        controller.connect(OLD_SERVER, "alex", "a long password")
        until("the old server") { controller.connection?.origin == OLD_SERVER && !state.busy && state.screen != Screen.Connect }
        when (from) {
            From.Profiles -> { lose(outage); controller.selectProfile("p1") }
            From.ProfilePin -> { controller.selectProfile("p2"); frames(); lose(outage); controller.submitProfilePin("1234") }
            From.FirstProfile -> { controller.nameProfileSetup("Alex"); frames(20); lose(outage); check(press("Done")) { "Done is out of reach" } }
            From.ProfileEdit -> { controller.manageProfiles(); controller.editProfile("p1"); frames(); lose(outage); controller.renameProfile("Alexis", "") }
            else -> {
                lose(outage)
                controller.refresh()
                clock.settle()
                if (from == From.Settings && state.screen != Screen.Connect) controller.navigate(Screen.Settings)
                if (from == From.Library && state.screen != Screen.Connect) controller.navigate(Screen.Library)
            }
        }
        wait(1.seconds)
    }

    private fun ServerOutageApp.onSignIn() = state.screen == Screen.Connect && !state.starting && !place().startsWith("Startup")

    private fun ServerOutageApp.reachSignIn(route: MutableList<String>, step: () -> Unit = {}): String? {
        val tried = HashSet<String>()
        var left = place()
        repeat(MOST_STEPS) {
            if (onSignIn()) return left
            val sign = nextSign(tried)
            if (sign == null) {
                if (!waiting) return null
                until("the end of the running request") { !waiting }
                return@repeat
            }
            left = place()
            if (follow(sign)) { route += sign; wait(1.seconds); step() }
        }
        return left.takeIf { onSignIn() }
    }

    private fun ServerOutageApp.follow(sign: String): Boolean {
        if (sign != "Back" || !layout.television) return press(sign)
        back()
        return true
    }

    private fun ServerOutageApp.nextSign(tried: MutableSet<String>): String? {
        repeat(if (layout.television) LOOKS_UP else 1) { look ->
            if (look > 0) key(Key.DirectionUp)
            val here = place() + texts().hashCode()
            SIGNS.firstOrNull { "$here:$it" !in tried && (sign(it) != null || below(it)) }?.let { tried += "$here:$it"; return it }
        }
        if (layout.television && goesBack() && tried.add("${place()}:Back")) return "Back"
        return null
    }

    private fun ServerOutageApp.below(sign: String) = state.screen == Screen.Settings && !layout.television &&
        sign in SETTINGS_SIGNS && scrollsTo(sign)

    private fun ServerOutageApp.signIn(server: String) {
        until("the end of the last attempt") { !state.busy }
        if (layout.television && sign("Use without an account") != null && sign("Use a password") == null) press("Sign in")
        if (sign("Use a password") != null) check(press("Use a password")) { "Use a password is out of reach" }
        if (nodes().none { label(it).startsWith(ADDRESS) }) check(press("Use another server")) { "Use another server is out of reach" }
        type(ADDRESS, server)
        if (layout.television) check(press("Connect")) { "Connect is out of reach" }
        type("Username", "alex")
        type("Password", "a long password")
        check(press("Sign in")) { "Sign in is out of reach" }
        wait(1.seconds)
    }

    private fun ServerOutageApp.returnToOldServer(): Boolean {
        repeat(MOST_STEPS) {
            if (!onSignIn()) return true
            val sign = BACK_SIGNS.firstOrNull { sign(it) != null }
            if (sign != null) press(sign) else (systemBack ?: return false).invoke()
            wait(1.seconds)
        }
        return !onSignIn()
    }

    private fun report(dir: File, layout: WalkLayout, from: From, walks: List<Walked>) {
        dir.mkdirs()
        File(dir, "${layout.name.lowercase()}-${from.name.lowercase()}.tsv").writeText(walks.joinToString("\n", postfix = "\n") {
            listOf(it.layout, it.from, it.outage, it.route.joinToString(" > ").ifEmpty { "-" }, it.problems.joinToString("; ").ifEmpty { "ok" })
                .joinToString("\t")
        })
    }

    private companion object {
        const val MOST_STEPS = 9
        const val LOOKS_UP = 5
        const val ADDRESS = "HTTPS server address"
        val SIGNS = listOf("Change server", "Change connection", "Return to sign in", "Sign out", "Settings", "Profile menu", "Account", "Back")
        val SETTINGS_SIGNS = listOf("Change server", "Sign out")
        val BACK_SIGNS = listOf("Back to old.example", "Back", "All sign-in options")
    }
}
