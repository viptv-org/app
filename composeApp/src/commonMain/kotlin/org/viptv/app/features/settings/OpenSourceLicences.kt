package org.viptv.app.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.CancellationException
import org.viptv.app.resources.Res

internal enum class LicenceBuild { Android, Desktop, Ios, Web }

internal expect fun licenceBuild(): LicenceBuild

internal class LicenceWork(val name: String, val licence: String, val sources: List<String>, val texts: List<String>) {
    val row: String get() = "$name — $licence"
}

private fun work(name: String, licence: String, sources: List<String>, vararg texts: String) =
    LicenceWork(name, licence, sources, texts.toList())

private val commonWorks = listOf(
    work("VIPTV application", "GNU General Public License v2", listOf("https://github.com/viptv-org/app"),
        "licenses/application.txt"),
    work("Onest and Bricolage Grotesque", "SIL Open Font License 1.1",
        listOf("https://github.com/simpals/onest", "https://github.com/ateliertriay/bricolage"),
        "licenses/onest.txt", "licenses/bricolage-grotesque.txt"),
    work("Live sport photography", "CC0",
        listOf("https://commons.wikimedia.org/wiki/File:Well_lit_soccer_stadium_(Unsplash).jpg", "https://unsplash.com/photos/70YxSTWa2Zw"),
        "licenses/live-photography.txt"),
)

private val androidWorks = listOf(
    work("Expat", "MIT License", listOf("https://github.com/libexpat/libexpat"), "licenses/expat.txt"),
    work("FFmpeg audio decoders with the Media3 extension", "GNU LGPL v2.1 or later, Apache License 2.0",
        listOf("https://ffmpeg.org", "https://github.com/androidx/media"),
        "licenses/media3-ffmpeg/FFMPEG-LGPL-2.1", "licenses/media3-ffmpeg/MEDIA3-LICENSE", "licenses/media3-ffmpeg/NOTICE.txt"),
    work("Fontconfig", "MIT-style licence", listOf("https://gitlab.freedesktop.org/fontconfig/fontconfig"), "licenses/fontconfig.txt"),
    work("FreeType", "FreeType License", listOf("https://gitlab.freedesktop.org/freetype/freetype"), "licenses/freetype.txt"),
    work("FriBidi", "GNU Lesser General Public License v2.1", listOf("https://github.com/fribidi/fribidi"), "licenses/fribidi.txt"),
    work("HarfBuzz", "Old MIT License", listOf("https://github.com/harfbuzz/harfbuzz"), "licenses/harfbuzz.txt"),
    work("libass", "ISC License", listOf("https://github.com/libass/libass"), "licenses/libass.txt"),
    work("libass-android", "MIT License", listOf("https://github.com/peerless2012/libass-android"), "licenses/libass-android.txt"),
    work("libunibreak", "zlib License", listOf("https://github.com/adah1972/libunibreak"), "licenses/libunibreak.txt"),
)

internal expect fun licenceRuntimeVersions(): Map<String, String>

private class DesktopLibrary(val key: String, val label: String, val licence: String, val source: String, val texts: List<String>, val pinned: String)

private val desktopLibraries = listOf(
    DesktopLibrary("dav1d", "dav1d", "BSD 2-Clause License", "https://code.videolan.org/videolan/dav1d", listOf("licenses/desktop/dav1d.txt"), "1.5.1"),
    DesktopLibrary("ffmpeg", "FFmpeg", "GNU General Public License v2", "https://ffmpeg.org", listOf("licenses/desktop/ffmpeg.txt"), "8.0.4"),
    DesktopLibrary("harfbuzz", "HarfBuzz", "Old MIT License", "https://github.com/harfbuzz/harfbuzz", listOf("licenses/harfbuzz.txt"), "12.3.2"),
    DesktopLibrary("libass", "libass", "ISC License", "https://github.com/libass/libass", listOf("licenses/libass.txt"), "0.17.5"),
    DesktopLibrary("libplacebo", "libplacebo", "GNU Lesser General Public License v2.1", "https://github.com/haasn/libplacebo", listOf("licenses/desktop/libplacebo.txt"), "7.351.0"),
    DesktopLibrary("libunibreak", "libunibreak", "zlib License", "https://github.com/adah1972/libunibreak", listOf("licenses/libunibreak.txt"), "6.1"),
    DesktopLibrary("libxml2", "libxml2", "MIT License", "https://gitlab.gnome.org/GNOME/libxml2", listOf("licenses/desktop/libxml2.txt"), "2.14.6"),
    DesktopLibrary("mpv", "mpv", "GNU General Public License v2", "https://github.com/mpv-player/mpv",
        listOf("licenses/mpv/LICENSE.GPL", "licenses/mpv/LICENSE.LGPL", "licenses/mpv/NOTICE.txt"), "0.41.0"),
    DesktopLibrary("zimg", "zimg", "WTFPL", "https://github.com/sekrit-twc/zimg", listOf("licenses/desktop/zimg.txt"), "3.0.6"),
)

private fun desktopWorks(): List<LicenceWork> {
    val versions = licenceRuntimeVersions()
    return desktopLibraries.map { library ->
        LicenceWork("${library.label} ${versions[library.key] ?: library.pinned}", library.licence, listOf(library.source), library.texts)
    }
}

internal fun licenceWorks(build: LicenceBuild): List<LicenceWork> = commonWorks + when (build) {
    LicenceBuild.Android -> androidWorks
    LicenceBuild.Desktop -> desktopWorks()
    LicenceBuild.Ios, LicenceBuild.Web -> emptyList()
}

internal sealed interface LicenceNotice {
    data object Loading : LicenceNotice
    data object Unreadable : LicenceNotice
    class Loaded(val text: String) : LicenceNotice
}

internal const val LICENCE_UNREADABLE = "The packaged notice could not be opened."

@Stable
internal class LicenceNotices {
    private val loaded = mutableStateMapOf<String, LicenceNotice>()

    fun of(work: LicenceWork): LicenceNotice = loaded[work.name] ?: LicenceNotice.Loading

    suspend fun load(works: List<LicenceWork>) {
        for (work in works) {
            if (loaded[work.name] is LicenceNotice.Loaded) continue
            loaded[work.name] = read(work)
        }
    }

    private suspend fun read(work: LicenceWork): LicenceNotice {
        val parts = ArrayList<String>(work.texts.size)
        for (path in work.texts) {
            try {
                parts += Res.readBytes("files/$path").decodeToString()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return LicenceNotice.Unreadable
            }
        }
        return LicenceNotice.Loaded(parts.joinToString("\n\n"))
    }
}

@Composable
internal fun rememberLicenceNotices(works: List<LicenceWork>): LicenceNotices {
    val notices = remember(works) { LicenceNotices() }
    LaunchedEffect(works) { notices.load(works) }
    return notices
}
