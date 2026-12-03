package org.viptv.app.updates

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Bundle

class UpdateStatusActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        sendBroadcast(Intent(installStatusAction(this)).setPackage(packageName).putExtras(intent))
        if (status == PackageInstaller.STATUS_SUCCESS && !UpdateRelaunchReceiver.appOpened) {
            try {
                startActivity(UpdateRelaunchReceiver.launchIntent(this))
            } catch (_: RuntimeException) {
            }
        }
        finish()
    }
}

internal fun installStatusAction(context: android.content.Context) = context.packageName + ".UPDATE_INSTALL_STATUS"
