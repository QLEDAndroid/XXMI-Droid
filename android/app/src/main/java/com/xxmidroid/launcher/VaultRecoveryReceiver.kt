package com.xxmidroid.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class VaultRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!GameDataVault.hasPendingJournal(context)) return

        val pendingResult = goAsync()
        Thread {
            try {
                if (GameDataVault.hasShizukuPermission()) {
                    val msg = GameDataVault.recoverIfNeeded(context)
                    if (msg != null) Log.i("XXMI_VAULT", msg)
                } else {
                    Log.w("XXMI_VAULT", "Boot recovery pending, waiting for Shizuku authorization")
                }
            } finally {
                pendingResult.finish()
            }
        }.start()
    }
}
