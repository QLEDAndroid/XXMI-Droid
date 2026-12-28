package com.xxmidroid.launcher

import android.app.Application
import android.content.Context
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import top.niunaijun.blackbox.app.configuration.ClientConfiguration
import java.io.File

class XxmiApplication : Application() {
    private var hostFilesDir: File? = null

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        if (Application.getProcessName().endsWith(":game")) return
        if (base == null) return
        hostFilesDir = base.filesDir

        runCatching { BlackBoxCore.get().closeCodeInit() }
            .onFailure { Log.w(TAG, "closeCodeInit failed: ${it.message}") }

        runCatching { BlackBoxCore.get().onBeforeMainApplicationAttach(this, base) }
            .onFailure { Log.w(TAG, "onBeforeMainApplicationAttach failed: ${it.message}") }

        runCatching {
            BlackBoxCore.get().doAttachBaseContext(
                base,
                object : ClientConfiguration() {
                    override fun getHostPackageName(): String = base.packageName
                    override fun isEnableDaemonService(): Boolean = false
                },
            )
        }.onFailure {
            Log.e(TAG, "doAttachBaseContext failed: ${it.message}", it)
        }

        runCatching {
            BlackBoxCore.get().addAppLifecycleCallback(
                object : AppLifecycleCallback() {
                    override fun beforeCreateApplication(
                        packageName: String?,
                        processName: String?,
                        context: Context?,
                        userId: Int,
                    ) {
                        val pkg = packageName ?: return
                        val rootFiles = hostFilesDir
                            ?: runCatching { BlackBoxCore.getContext().filesDir }.getOrNull()
                            ?: context?.filesDir
                        val manifestFile = rootFiles?.let {
                            File(it, "xxmi/games/$pkg/active_manifest.json")
                        }
                        if (manifestFile == null || !manifestFile.exists()) {
                            Log.i(TAG, "Skipping nativeInitRuntime for $pkg (no active_manifest.json)")
                            return
                        }
                        val hasEnabledBundles = runCatching {
                            val json = org.json.JSONObject(manifestFile.readText())
                            val bundles = json.optJSONArray("enabled_bundles")
                            bundles != null && bundles.length() > 0
                        }.getOrDefault(false)
                        if (!hasEnabledBundles) {
                            Log.i(TAG, "Skipping nativeInitRuntime for $pkg (0 enabled_bundles)")
                            return
                        }
                        val manifestPath = manifestFile.absolutePath

                        runCatching {
                            val initJson = XxmiNativeBridge.nativeInitRuntime(manifestPath)
                            Log.i(
                                TAG,
                                "Pre-Vulkan hook injected for $pkg (proc=$processName, user=$userId, " +
                                    "manifest=$manifestPath): $initJson",
                            )
                        }.onFailure { err ->
                            Log.e(TAG, "nativeInitRuntime failed for $pkg: ${err.message}", err)
                        }
                    }
                },
            )
        }.onFailure {
            Log.e(TAG, "addAppLifecycleCallback failed: ${it.message}", it)
        }

        runCatching { BlackBoxCore.get().onAfterMainApplicationAttach(this, base) }
            .onFailure { Log.w(TAG, "onAfterMainApplicationAttach failed: ${it.message}") }
    }

    override fun onCreate() {
        super.onCreate()
        if (Application.getProcessName().endsWith(":game")) return
        runCatching { BlackBoxCore.get().doCreate() }
            .onFailure { Log.e(TAG, "BlackBoxCore.doCreate failed: ${it.message}", it) }
    }

    companion object {
        private const val TAG = "XXMI_APP"
    }
}
