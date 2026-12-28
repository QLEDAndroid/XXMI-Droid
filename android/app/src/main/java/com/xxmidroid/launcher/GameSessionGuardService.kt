package com.xxmidroid.launcher

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore

class GameSessionGuardService : Service() {
    @Volatile
    private var monitoring = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pkg = intent?.getStringExtra(EXTRA_PACKAGE_NAME)
            ?: GameDataVault.readJournal(this)?.optString("pkg").orEmpty()

        ensureForeground(pkg)

        if (pkg.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!monitoring) {
            monitoring = true
            worker = Thread {
                monitorUntilExit(pkg)
            }.apply {
                name = "xxmi-vault-guard"
                start()
            }
        }
        return START_STICKY
    }

    private fun monitorUntilExit(pkg: String) {
        try {
            // Phase 1 (Startup wait): poll every 500ms for up to 30s until target is seen running
            var seenRunning = false
            for (i in 0 until 60) {
                if (!monitoring) return
                if (isTargetRunning(pkg)) {
                    seenRunning = true
                    break
                }
                Thread.sleep(500)
            }

            if (seenRunning) {
                // Phase 2 (Active watch): poll every 1500ms until not running for 2 consecutive checks (3s)
                var consecutiveStopped = 0
                while (monitoring) {
                    Thread.sleep(1500)
                    if (!monitoring) return
                    if (isTargetRunning(pkg)) {
                        consecutiveStopped = 0
                    } else {
                        consecutiveStopped++
                        if (consecutiveStopped >= 2) break
                    }
                }
            } else {
                Log.w(TAG, "Target $pkg never observed running within 30s; proceeding to safe revert")
            }

            // Wait 750ms after exit before atomic revert
            Thread.sleep(750)
            GameDataVault.revertToHost(applicationContext)
                .onSuccess { msg -> Log.i(TAG, msg) }
                .onFailure { err -> Log.e(TAG, "Revert failed: ${err.message}", err) }
        } catch (ie: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            monitoring = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun isTargetRunning(pkg: String): Boolean {
        val bcoreRunning = runCatching { BlackBoxCore.isRunningApplication(pkg, 0) }.getOrDefault(false)
        if (bcoreRunning) return true
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return am.runningAppProcesses.orEmpty().any { proc ->
            proc.processName == pkg || proc.processName.contains(":p0")
        }
    }

    private fun ensureForeground(pkg: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "XXMI Data Bridge Guard",
                NotificationManager.IMPORTANCE_LOW,
            )
            nm.createNotificationChannel(channel)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("XXMI-Droid Data Bridge Active")
            .setContentText("Guarding $pkg data until game exits")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        monitoring = false
        worker?.interrupt()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "XXMI_GUARD"
        private const val CHANNEL_ID = "xxmi_vault_guard"
        private const val NOTIFICATION_ID = 4041
        const val EXTRA_PACKAGE_NAME = "package_name"

        fun start(context: Context, pkg: String) {
            val intent = Intent(context, GameSessionGuardService::class.java).apply {
                putExtra(EXTRA_PACKAGE_NAME, pkg)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
