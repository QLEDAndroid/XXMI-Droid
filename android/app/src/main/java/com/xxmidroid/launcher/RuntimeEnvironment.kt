package com.xxmidroid.launcher

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class EnvStatus(
    val isRooted: Boolean,
    val zygiskActive: Boolean,
    val suSummary: String = "",
)

object RuntimeEnvironment {
    private const val TAG = "XXMI_ENV"
    private const val STAGING_ROOT = "/data/local/tmp/xxmi"
    private const val ZYGISK_MODULE_DIR = "/data/adb/modules/xxmi_droid_zygisk"
    private const val ZYGISK_ASSET_NAME = "xxmi-droid-zygisk.zip"

    fun detect(): EnvStatus {
        val idResult = runSu("id", timeoutSec = 2)
        val isRooted = idResult.first == 0 && idResult.second.contains("uid=0(")
        if (!isRooted) {
            return EnvStatus(isRooted = false, zygiskActive = false)
        }

        val modCheck = runSu(
            "test -d $ZYGISK_MODULE_DIR && " +
                "! test -f $ZYGISK_MODULE_DIR/disable && " +
                "! test -f $ZYGISK_MODULE_DIR/remove && " +
                "echo ACTIVE",
            timeoutSec = 2,
        )
        val zygiskActive = modCheck.first == 0 && modCheck.second.contains("ACTIVE")
        return EnvStatus(
            isRooted = true,
            zygiskActive = zygiskActive,
            suSummary = idResult.second.trim().lineSequence().firstOrNull().orEmpty(),
        )
    }

    fun stageForZygisk(
        context: Context,
        packageName: String,
        manifestFile: File,
        enabledMods: List<ImportedMod>,
    ): Result<Unit> = runCatching {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val srcLib = File(nativeLibDir, "libxxmi_vk.so")
        require(srcLib.exists()) { "libxxmi_vk.so not found in $nativeLibDir" }
        require(manifestFile.exists()) { "active_manifest.json not found at ${manifestFile.absolutePath}" }

        val stageGameDir = "$STAGING_ROOT/games/$packageName"
        val stageLibDir = "$STAGING_ROOT/lib/arm64-v8a"
        val cmds = buildString {
            append("mkdir -p '$stageLibDir' '$stageGameDir/mods' && ")
            append("cp -f '${srcLib.absolutePath}' '$stageLibDir/libxxmi_vk.so' && ")
            append("chmod 0755 '$STAGING_ROOT' '$STAGING_ROOT/lib' '$stageLibDir' '$stageLibDir/libxxmi_vk.so' '$STAGING_ROOT/games' '$stageGameDir' '$stageGameDir/mods' && ")
            for (mod in enabledMods.filter { it.enabled }) {
                val modDir = "$stageGameDir/mods/${mod.modId}"
                append("mkdir -p '$modDir' && ")
                append("cp -f '${mod.bundleFile.absolutePath}' '$modDir/bundle.xxmivk' && ")
                append("chmod 0755 '$modDir' && chmod 0644 '$modDir/bundle.xxmivk' && ")
            }
            append("cp -f '${manifestFile.absolutePath}' '$stageGameDir/active_manifest.json' && ")
            append("chmod 0644 '$stageGameDir/active_manifest.json'")
        }
        val (code, out) = runSu(cmds, timeoutSec = 20)
        require(code == 0) { "su staging failed (exit=$code): $out" }
        Log.i(TAG, "Staged ${enabledMods.count { it.enabled }} mods + libxxmi_vk.so to $stageGameDir")
    }

    fun exportZygiskModule(context: Context, destUri: Uri): Int {
        context.assets.open(ZYGISK_ASSET_NAME).use { input ->
            val bytes = input.readBytes()
            context.contentResolver.openOutputStream(destUri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: error("Unable to open SAF output stream for $destUri")
            return bytes.size
        }
    }

    private fun runSu(command: String, timeoutSec: Long): Pair<Int, String> {
        return runCatching {
            val proc = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@runCatching -1 to "su timed out after ${timeoutSec}s"
            }
            val output = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }
            proc.exitValue() to output
        }.getOrElse { err ->
            -1 to (err.message ?: "su unavailable")
        }
    }
}
