package org.viptv.app.connection

import android.content.Context

actual fun remoteSessionStore(): RemoteSessionStore = NativeRemoteSessionStore(recordsFactory = ::AndroidSessionRecords)

private class AndroidSessionRecords : SessionPreferenceStore {
    private val preferences = AndroidSecrets.context.getSharedPreferences("session-records", Context.MODE_PRIVATE)

    override fun get(key: String): String? = preferences.getString(key, null)
    override fun put(key: String, value: String) { check(preferences.edit().putString(key, value).commit()) }
    override fun remove(key: String) { check(preferences.edit().remove(key).commit()) }
}
