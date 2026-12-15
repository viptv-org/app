package org.viptv.app.connection

import android.os.Build

internal actual fun deviceDisplayName(): String =
    androidDeviceName(ViptvClientIdentity.platform == ClientPlatform.AndroidTv, Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty())
