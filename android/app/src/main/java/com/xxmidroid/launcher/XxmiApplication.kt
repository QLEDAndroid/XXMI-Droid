package com.xxmidroid.launcher

import android.app.Application
import android.util.Log

class XxmiApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "XXMI-Droid 0.5.0-dev initialized (Shizuku Static .blk + Zygisk Dual-Mode)")
    }

    companion object {
        private const val TAG = "XXMI_APP"
    }
}
