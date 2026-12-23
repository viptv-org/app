package org.viptv.app

import org.viptv.app.player.mpv.smokeMedia
import org.viptv.app.player.mpv.smokeReport
import kotlin.test.Test
import kotlin.test.assertEquals

class MpvSmokeReportTest {
    @Test
    fun splitsTheMediaListAndDropsEmptyEntries() {
        assertEquals(listOf("C:\\media\\a.mp4", "http://127.0.0.1:8099/hls.m3u8"),
            smokeMedia(" C:\\media\\a.mp4 ; http://127.0.0.1:8099/hls.m3u8 ;"))
        assertEquals(emptyList(), smokeMedia(null))
        assertEquals(emptyList(), smokeMedia("  ;  "))
    }

    @Test
    fun writesOneTabSeparatedLinePerFixture() {
        assertEquals("media=C:\\media\\a.mp4\thwdec=d3d11va-copy\tsub=",
            smokeReport(listOf("media" to "C:\\media\\a.mp4", "hwdec" to "d3d11va-copy", "sub" to "")))
        assertEquals("sub=Zażółć gęślą jaźń", smokeReport(listOf("sub" to "Zażółć gęślą jaźń")))
    }

    @Test
    fun keepsLineBreaksAndTabsOutOfTheReport() {
        val line = smokeReport(listOf("media" to "a.mp4", "sub" to "line one\nline two\r\t"))
        assertEquals("media=a.mp4\tsub=line one line two ", line)
        assertEquals(1, line.count { it == '\t' })
    }
}
