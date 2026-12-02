package org.viptv.app.features.settings

internal class ThirdPartyNotice(val name: String, val licence: String, val source: String, val file: String) {
    val path get() = "third-party/$file"
}

internal const val THIRD_PARTY_INTRO = "Android and Android TV draw styled subtitles with libass, which includes the libraries below. Each licence is bundled with the app."

internal val thirdPartyNotices = listOf(
    ThirdPartyNotice("libass", "ISC License", "github.com/libass/libass", "libass"),
    ThirdPartyNotice("libass-android", "MIT License", "github.com/peerless2012/libass-android", "libass-android"),
    ThirdPartyNotice("FreeType", "FreeType License", "gitlab.freedesktop.org/freetype/freetype", "freetype"),
    ThirdPartyNotice("HarfBuzz", "Old MIT License", "github.com/harfbuzz/harfbuzz", "harfbuzz"),
    ThirdPartyNotice("Fontconfig", "MIT-style licence", "gitlab.freedesktop.org/fontconfig/fontconfig", "fontconfig"),
    ThirdPartyNotice("Expat", "MIT License", "github.com/libexpat/libexpat", "expat"),
    ThirdPartyNotice("libunibreak", "zlib License", "github.com/adah1972/libunibreak", "libunibreak"),
    ThirdPartyNotice("FriBidi", "GNU LGPL v2.1", "github.com/fribidi/fribidi", "fribidi"),
)
