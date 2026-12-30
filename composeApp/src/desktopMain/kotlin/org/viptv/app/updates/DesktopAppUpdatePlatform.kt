package org.viptv.app.updates

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.viptv.app.refreshLegacyLinuxDesktopEntry

internal data class DesktopBuild(val versionCode: Long, val versionName: String, val feedOverride: String?, val feedFallback: String? = null) {
    companion object {
        val native by lazy {
            if (System.getProperty("org.graalvm.nativeimage.imagecode") != "runtime") null
            else fromNativeImage(checkNotNull(DesktopBuild::class.java.getResourceAsStream("/VIPTV.cfg")).bufferedReader().use { it.readText() })
        }

        fun fromNativeImage(config: String): DesktopBuild {
            val options = config.lineSequence().filter { it.startsWith("java-options=-D") }.associate {
                val option = it.removePrefix("java-options=-D")
                option.substringBefore('=') to option.substringAfter('=')
            }
            return DesktopBuild(options.getValue("viptv.version.code").toLong(), options.getValue("viptv.version.name"),
                options["viptv.update.feed"], options["viptv.update.fallback"])
        }

        fun current(): DesktopBuild? {
            native?.let { return it }
            val code = System.getProperty("viptv.version.code")?.toLongOrNull() ?: return null
            return DesktopBuild(code, desktopBuildVersionName() ?: code.toString(),
                System.getProperty("viptv.update.feed"), System.getProperty("viptv.update.fallback"))
        }
    }
}

internal class DesktopAppUpdatePlatform(
    private val build: DesktopBuild,
    val install: DesktopInstall,
    private val files: UpdateStateStore,
    private val installer: DesktopInstaller,
    private val refreshLegacyDesktopEntry: () -> Unit = ::refreshLegacyLinuxDesktopEntry,
    private val clock: () -> Long = System::currentTimeMillis,
) : AppUpdatePlatform {
    private val downloads = UpdateDownloads(File(files.directory, "updates")) { install.extension }

    override val installedVersionCode get() = build.versionCode
    override val installedVersionName get() = build.versionName
    override fun nowMillis() = clock()

    override var lastCheckMillis: Long?
        get() = files.read("last_check")?.toLongOrNull()
        set(value) = rememberState { files.write("last_check", value?.toString()) }

    override suspend fun fetchFeed(url: String): String {
        val text = downloads.fetchFeed(url)
        val feed = parseUpdateFeed(text, url)
        if (feed.kind != install.kind) throw UpdateFeedException("Feed kind ${feed.kind} is not ${install.kind}")
        return text
    }

    override suspend fun download(feed: UpdateFeed, progress: (bytes: Long) -> Unit) = downloads.download(feed, progress)
    override suspend fun hasVerifiedDownload(feed: UpdateFeed) = downloads.hasVerifiedDownload(feed)
    override fun deleteDownloads(keep: UpdateFeed?) = downloads.deleteDownloads(keep)
    override var savedDownload by downloads::saved

    override val relaunchesAfterUpdate get() = install.relaunches
    override fun allows(setting: UpdateSetting) = true
    override fun allowedChanges(setting: UpdateSetting): Flow<Unit> = emptyFlow()
    override fun hasSettingsScreen(setting: UpdateSetting) = false
    override fun openSettingsScreen(setting: UpdateSetting) = false
    override var reopenStepDone: Boolean
        get() = true
        set(_) = Unit

    override var reopenRoute: SavedReopenRoute?
        get() {
            val route = files.read("reopen_route") ?: return null
            return SavedReopenRoute(files.read("reopen_route_version")?.toLongOrNull() ?: -1, route)
        }
        set(value) = rememberState {
            files.write("reopen_route_version", value?.versionCode?.toString())
            files.write("reopen_route", value?.route)
        }

    override val installCopy get() = install.copy
    override val returnCancelsInstall get() = false

    private inline fun rememberState(write: () -> Unit) {
        try { write() } catch (_: IOException) { }
    }

    override suspend fun install(feed: UpdateFeed, progress: (bytes: Long) -> Unit, confirming: () -> Unit, result: (InstallResult) -> Unit) =
        installer.install(downloads.requireVerified(feed), feed, progress, result)

    val buildFeeds = BuildFeeds(build.feedOverride, build.feedFallback?.replace("{slug}", install.slug), desktopUpdateFeedPath(install.slug))

    fun started(updater: AppUpdater, rolledBack: String? = System.getenv(ROLLED_BACK_ENV)) {
        val pending = files.pending
        when {
            pending != null && pending.to == build.versionCode -> {
                files.pending = null
                updater.announceUpdated(build.versionName)
                (install as? DesktopInstall.LinuxArchive)?.let {
                    refreshLegacyDesktopEntry()
                    pruneVersions(it, setOf(pending.to, pending.from))
                }
            }
            pending != null && pending.from == build.versionCode -> files.pending = null
        }
        (install as? DesktopInstall.MacDmg)?.let { mac ->
            mac.bundle.parent?.resolve(".${mac.bundle.fileName}.old")?.toFile()?.deleteRecursively()
        }
        rolledBack?.split(':', limit = 2)?.takeIf { it.size == 2 }?.let { (code, name) ->
            code.toLongOrNull()?.let { updater.announceRolledBack(name, it) }
        }
    }
}

internal class DesktopUpdates(val updater: AppUpdater, val platform: DesktopAppUpdatePlatform)

internal fun desktopUpdates(
    scope: CoroutineScope,
    dataDirectory: File,
    host: DesktopUpdateHost,
    feeds: (BuildFeeds) -> UpdateFeeds?,
    build: DesktopBuild? = DesktopBuild.current(),
    appPath: String? = desktopLauncher(),
): DesktopUpdates? {
    build ?: return null
    val install = detectDesktopInstall(desktopOs(), desktopArch(), appPath) ?: return null
    val files = DesktopUpdateFiles(dataDirectory)
    val context = DesktopInstallContext(JvmDesktopSystem(File(dataDirectory, "update.log")), host, files, scope,
        build.versionCode, build.versionName)
    val platform = DesktopAppUpdatePlatform(build, install, files, desktopInstaller(install, context))
    val updater = AppUpdater(platform, scope) { feeds(platform.buildFeeds) }
    return DesktopUpdates(updater, platform)
}
