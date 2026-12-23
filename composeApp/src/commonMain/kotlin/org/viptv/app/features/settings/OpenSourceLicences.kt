package org.viptv.app.features.settings

import androidx.compose.runtime.Composable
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

internal expect fun generatedLicenceWorks(): List<LicenceWork>

private fun handWorks(build: LicenceBuild): List<LicenceWork> = when (build) {
    LicenceBuild.Android -> androidWorks
    LicenceBuild.Desktop, LicenceBuild.Ios, LicenceBuild.Web -> emptyList()
}

internal fun licenceWorks(build: LicenceBuild): List<LicenceWork> {
    val generated = if (build == licenceBuild()) generatedLicenceWorks() else emptyList()
    val native = handWorks(build) + generated
    return commonWorks + native.sortedBy { it.name.lowercase() }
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
        for (work in works) load(work)
    }

    suspend fun load(work: LicenceWork) {
        if (loaded[work.name] is LicenceNotice.Loaded) return
        loaded[work.name] = read(work)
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
internal fun rememberLicenceNotices(): LicenceNotices = remember { LicenceNotices() }
