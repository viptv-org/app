package org.viptv.baselineprofile

import android.app.UiModeManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.ByteArrayOutputStream

internal object Journeys {
    const val TARGET = "org.viptv.experiment"

    fun device(): UiDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    fun television(): Boolean =
        (InstrumentationRegistry.getInstrumentation().context.getSystemService(UiModeManager::class.java).currentModeType ==
            Configuration.UI_MODE_TYPE_TELEVISION)

    fun previewIntent(screen: String, variant: String = "Movie"): Intent =
        Intent().setComponent(ComponentName(TARGET, "$TARGET.MainActivity"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra("ui_preview", true)
            .putExtra("ui_screen", screen)
            .putExtra("ui_variant", variant)
            .putExtra("ui_media_uri", BuildConfig.MEDIA_URI)

    fun sleep(millis: Long) = Thread.sleep(millis)
}

internal fun UiDevice.waitForSelector(selector: BySelector, timeout: Long = 15_000): UiObject2 =
    wait(Until.findObject(selector), timeout) ?: error("Missing $selector\n${hierarchy()}")

internal fun UiDevice.waitForLabel(label: String, timeout: Long = 15_000): UiObject2 {
    wait(Until.findObject(By.text(label)), timeout / 2)?.let { return it }
    wait(Until.findObject(By.textContains(label)), timeout / 2)?.let { return it }
    wait(Until.findObject(By.descContains(label)), timeout / 2)?.let { return it }
    error("Missing label $label\n${hierarchy()}")
}

internal fun UiDevice.hierarchy(): String {
    val out = ByteArrayOutputStream()
    runCatching { dumpWindowHierarchy(out) }
    return out.toString().replace(Regex("<node[^>]*content-desc=\"\"[^>]*text=\"\"[^>]*/?>|<node[^>]*text=\"\"[^>]*content-desc=\"\"[^>]*/?>"), "").takeLast(8_000)
}

internal fun UiDevice.clickLabel(label: String, timeout: Long = 15_000) {
    repeat(5) { attempt ->
        try {
            waitForLabel(label, timeout).click()
            Journeys.sleep(250)
            return
        } catch (stale: StaleObjectException) {
            if (attempt == 4) throw stale
            Journeys.sleep(300)
        }
    }
}

internal fun UiDevice.focusedDescription(): String {
    repeat(3) {
        try {
            val focused = findObject(By.focused(true)) ?: return ""
            return listOfNotNull(focused.text, focused.contentDescription).joinToString(" ")
        } catch (_: StaleObjectException) {
            Journeys.sleep(150)
        }
    }
    return ""
}

internal fun UiDevice.openFocusedCard(patterns: List<String>, rows: Int = 12, columns: Int = 8) {
    fun matches() = focusedDescription().let { focused -> patterns.any { focused.contains(it) } }
    fun press(key: Int, pause: Long): String {
        pressKeyCode(key)
        Journeys.sleep(pause)
        return focusedDescription()
    }
    var vertical = KeyEvent.KEYCODE_DPAD_DOWN
    var flipped = false
    repeat(rows) {
        if (matches()) {
            pressKeyCode(KeyEvent.KEYCODE_DPAD_CENTER)
            Journeys.sleep(500)
            return
        }
        var moves = 0
        while (moves < columns) {
            val before = focusedDescription()
            if (press(KeyEvent.KEYCODE_DPAD_RIGHT, 220) == before) break
            moves++
            if (matches()) {
                pressKeyCode(KeyEvent.KEYCODE_DPAD_CENTER)
                Journeys.sleep(500)
                return
            }
        }
        repeat(moves) { press(KeyEvent.KEYCODE_DPAD_LEFT, 120) }
        val before = focusedDescription()
        if (press(vertical, 450) == before) {
            if (flipped) error("No focused card matching $patterns (last='$before')\n${hierarchy()}")
            vertical = KeyEvent.KEYCODE_DPAD_UP
            flipped = true
        }
    }
    error("No focused card matching $patterns (last='${focusedDescription()}')\n${hierarchy()}")
}

internal fun UiDevice.openCard(patterns: List<String>, rows: Int = 8) {
    repeat(rows) {
        for (pattern in patterns) {
            val card = findObject(By.descContains(pattern).clickable(true)) ?: findObject(By.descContains(pattern)) ?: continue
            if (runCatching { card.click() }.isSuccess) {
                Journeys.sleep(500)
                return
            }
        }
        pressKeyCode(KeyEvent.KEYCODE_DPAD_DOWN)
        Journeys.sleep(450)
    }
    openFocusedCard(patterns)
}

internal fun UiDevice.waitForHome(timeout: Long = 20_000) {
    waitForLabel("Continue Watching", timeout)
}

internal fun tvHomeToPlayer(device: UiDevice) {
    device.waitForHome()
    device.openCard(listOf("The Whisper Man", "Weapons", "The Invite"))
    device.clickLabel("Play", 20_000)
    device.waitForLabel("Choose a source", 20_000)
    device.clickLabel("Torrentio", 20_000)
    device.waitForLabel("Flower", 20_000)
    device.pressKeyCode(KeyEvent.KEYCODE_DPAD_CENTER)
    Journeys.sleep(10_000)
    device.pressKeyCode(KeyEvent.KEYCODE_BACK)
    Journeys.sleep(400)
    device.pressKeyCode(KeyEvent.KEYCODE_BACK)
    Journeys.sleep(500)
}

internal fun UiDevice.chooseSource(provider: String) {
    waitForLabel(provider, 20_000)
    repeat(3) {
        for (index in findObjects(By.textContains(provider)).indices.reversed()) {
            runCatching { findObjects(By.textContains(provider))[index].click() }
            if (wait(Until.gone(By.textContains("Choose a source")), 3_000) == true) return
        }
    }
    error("No $provider source opened the player\n${hierarchy()}")
}

internal fun phoneHomeToPlayer(device: UiDevice) {
    device.waitForHome()
    val width = device.displayWidth
    val height = device.displayHeight
    repeat(3) {
        if (runCatching { device.waitForLabel("The Whisper Man", 2_000) }.isSuccess) return@repeat
        device.swipe(width / 2, (height * 0.78f).toInt(), width / 2, (height * 0.28f).toInt(), 24)
        Journeys.sleep(500)
    }
    device.clickLabel("The Whisper Man", 10_000)
    device.clickLabel("Play", 20_000)
    device.waitForLabel("Choose a source", 20_000)
    device.chooseSource("Torrentio")
    Journeys.sleep(12_000)
    device.pressKeyCode(KeyEvent.KEYCODE_BACK)
    Journeys.sleep(400)
    device.pressKeyCode(KeyEvent.KEYCODE_BACK)
    Journeys.sleep(500)
}

internal fun searchTyping(device: UiDevice) {
    fun field() = runCatching { device.waitForSelector(By.clazz("android.widget.EditText"), 10_000) }
        .getOrElse { device.waitForLabel("the w", 10_000) }
    repeat(3) { if (runCatching { field().click() }.isSuccess) return@repeat }
    Journeys.sleep(400)
    val edited = runCatching { field().setText("the wild robot"); true }.getOrDefault(false)
    if (!edited) {
        device.executeShellCommand("input keyevent KEYCODE_MOVE_END")
        repeat(5) { device.pressKeyCode(KeyEvent.KEYCODE_DEL) }
        device.executeShellCommand("input text the%swild%swrobot")
    }
    Journeys.sleep(400)
    repeat(4) { device.pressKeyCode(KeyEvent.KEYCODE_A + it) }
    device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
    Journeys.sleep(1_500)
}

internal fun liveGuideScroll(device: UiDevice) {
    device.waitForLabel("WNBC", 15_000)
    repeat(8) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT); Journeys.sleep(160) }
    repeat(4) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_DOWN); Journeys.sleep(220) }
    repeat(6) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_LEFT); Journeys.sleep(140) }
    repeat(2) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_UP); Journeys.sleep(200) }
    Journeys.sleep(500)
}

internal fun phoneLiveScroll(device: UiDevice) {
    device.waitForLabel("WNBC", 15_000)
    val width = device.displayWidth
    val height = device.displayHeight
    repeat(3) {
        device.swipe(width / 2, (height * 0.78f).toInt(), width / 2, (height * 0.28f).toInt(), 24)
        Journeys.sleep(350)
    }
}
