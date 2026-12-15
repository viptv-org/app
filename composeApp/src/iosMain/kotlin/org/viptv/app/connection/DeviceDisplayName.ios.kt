package org.viptv.app.connection

import platform.UIKit.UIDevice

internal actual fun deviceDisplayName(): String = if (UIDevice.currentDevice.model.startsWith("iPad")) "iPad" else "iPhone"
