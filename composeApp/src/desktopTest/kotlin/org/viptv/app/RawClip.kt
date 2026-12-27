package org.viptv.app

import java.io.File

// The mpv the app ships has no lavfi source, so a drawn clip reaches it as an uncompressed Y4M file.
internal fun rawClip(width: Int, height: Int, framesPerSecond: Int, seconds: Int, colour: (frame: Int, x: Int, y: Int) -> Int): File =
    File.createTempFile("viptv-clip-", ".y4m").apply {
        deleteOnExit()
        outputStream().use { out ->
            out.write("YUV4MPEG2 W$width H$height F$framesPerSecond:1 Ip A1:1 C420jpeg\n".encodeToByteArray())
            repeat(framesPerSecond * seconds) { frame ->
                out.write("FRAME\n".encodeToByteArray())
                fun plane(step: Int, red: Int, green: Int, blue: Int, zero: Int) = out.write(ByteArray((width / step) * (height / step)) { index ->
                    val rgb = colour(frame, index % (width / step) * step, index / (width / step) * step)
                    (zero + ((red * (rgb shr 16 and 0xFF) + green * (rgb shr 8 and 0xFF) + blue * (rgb and 0xFF) + 128) shr 8)).toByte()
                })
                plane(1, 66, 129, 25, 16)
                plane(2, -38, -74, 112, 128)
                plane(2, 112, -94, -18, 128)
            }
        }
    }
