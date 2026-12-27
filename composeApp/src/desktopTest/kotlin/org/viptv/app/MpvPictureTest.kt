package org.viptv.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.viptv.app.player.mpv.MpvPicture
import org.viptv.app.player.mpv.mpvPicture
import kotlin.test.Test
import kotlin.test.assertEquals

class MpvPictureTest {
    private fun tracks(json: String): List<JsonObject> = Json.parseToJsonElement("[$json]").jsonArray.map { it.jsonObject }

    @Test fun aPictureIsWaitedForOnlyWhenMpvPlaysIt() {
        val sound = """{"type":"audio","selected":true}"""
        val playing = """{"type":"video","selected":true}"""
        val idle = """{"type":"video","selected":false}"""
        for ((what, listed, videoOff, picture) in listOf(
            Case("nothing yet", "", false, MpvPicture.None),
            Case("sound only", sound, false, MpvPicture.None),
            Case("a film", "$playing,$sound", false, MpvPicture.Selected),
            Case("a second camera", "$idle,$playing,$sound", false, MpvPicture.Selected),
            Case("a cover", """$sound,{"type":"video","selected":true,"albumart":true}""", false, MpvPicture.None),
            Case("a cover that can't be read", """$sound,{"type":"video","selected":false,"albumart":true}""", false, MpvPicture.None),
            Case("video turned off", "$idle,$sound", true, MpvPicture.None),
            Case("no decoder", "$idle,$sound", false, MpvPicture.Undecodable),
            Case("no decoder, but a cover", """$idle,$sound,{"type":"video","selected":true,"albumart":true}""", false, MpvPicture.Undecodable),
        )) assertEquals(picture, mpvPicture(tracks(listed), videoOff), what)
    }

    private data class Case(val what: String, val tracks: String, val videoOff: Boolean, val picture: MpvPicture)
}
