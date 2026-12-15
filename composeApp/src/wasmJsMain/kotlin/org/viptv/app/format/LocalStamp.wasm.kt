@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.format

internal actual fun localStamp(atMillis: Long): LocalStamp =
    localParts(atMillis.toDouble()).split(',').map(String::toInt).let { LocalStamp(it[0], it[1], it[2], it[3], it[4]) }

@JsFun("""(value) => {
 const d = new Date(value);
 return [d.getFullYear(), d.getMonth() + 1, d.getDate(), d.getHours(), d.getMinutes()].join(',');
}""")
private external fun localParts(value: Double): String
