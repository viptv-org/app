package org.viptv.app.cast

import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals

class CastReceiverNameTest {
    private val target = CastTarget(Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "iptv", title = "Arrival", badges = emptyList()))

    @Test
    fun namedEntitiesDecodeInEveryDeviceLine() {
        val device = castReceiver("55&quot; Living Room &amp; TV")
        assertEquals("55\" Living Room & TV", device.name)
        assertEquals("Casting to 55\" Living Room & TV", CastLink.Connected(device).accessibleName)
        assertEquals("Connecting to 55\" Living Room & TV", CastLink.Connecting(device).accessibleName)
        assertEquals("Casting to 55\" Living Room & TV", CastSession(device, target, CastPhase.Playing).castingLine)
        assertEquals("Disconnected from 55\" Living Room & TV", CastSession(device, target, CastPhase.Disconnected).castingLine)
        assertEquals("Arrival didn't start on 55\" Living Room & TV.", CastSession(device, target, CastPhase.ChannelFailed).failure)
    }

    @Test
    fun numericHexAndAposEntitiesDecode() {
        assertEquals("Sam's TV", castReceiver("Sam&#39;s TV").name)
        assertEquals("Sam's TV", castReceiver("Sam&#x27;s TV").name)
        assertEquals("Sam's TV", castReceiver("Sam&apos;s TV").name)
        assertEquals("55\" TV", castReceiver("55&#34; TV").name)
    }

    @Test
    fun angleBracketsSurviveDecoding() {
        assertEquals("Den <Main> TV", castReceiver("Den &lt;Main&gt; TV").name)
        assertEquals("Den <Main> TV", castReceiver("Den <Main> TV").name)
    }

    @Test
    fun plainAndDoubleEncodedNamesDecodeOnce() {
        assertEquals("Living Room TV", castReceiver("Living Room TV").name)
        assertEquals("AT&T Box", castReceiver("AT&T Box").name)
        assertEquals("Fish &amp; Chips", castReceiver("Fish &amp;amp; Chips").name)
        assertEquals("Q&amp TV", castReceiver("Q&amp TV").name)
    }

    @Test
    fun missingOrBlankNamesFallBackToTv() {
        assertEquals("TV", castReceiver(null).name)
        assertEquals("TV", castReceiver("  ").name)
        assertEquals("TV", castReceiver("&#32;").name)
    }
}
