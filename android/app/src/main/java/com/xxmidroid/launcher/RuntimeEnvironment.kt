package com.xxmidroid.launcher

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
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
    private const val TRIGGER_ROOT = "/data/local/tmp/xxmi"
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
        val srcLib = File(context.applicationInfo.nativeLibraryDir, "libxxmi_vk.so")
        require(srcLib.exists()) { "libxxmi_vk.so not found at ${srcLib.absolutePath}" }
        require(manifestFile.exists()) { "active_manifest.json not found at ${manifestFile.absolutePath}" }

        val gameUid = context.packageManager.getApplicationInfo(packageName, 0).uid
        val libVkPath = srcLib.absolutePath
        val gameCacheXxmi = "/data/user/0/$packageName/cache/xxmi"
        val gameManifestPath = "$gameCacheXxmi/active_manifest.json"
        val triggerDir = "$TRIGGER_ROOT/games/$packageName"
        val triggerPath = "$triggerDir/trigger.json"

        // Rewrite manifest with absolute paths inside /data/user/0/<pkg>/cache/xxmi/mods/
        val manifestJson = JSONObject(manifestFile.readText())
        val activeEnabled = enabledMods.filter { it.enabled }
        val rewrittenBundles = JSONArray()
        activeEnabled.forEachIndexed { idx, mod ->
            rewrittenBundles.put(
                JSONObject()
                    .put("mod_id", mod.modId)
                    .put("path", "$gameCacheXxmi/mods/${mod.modId}/bundle.xxmivk")
                    .put("priority", idx),
            )
        }
        manifestJson.put("enabled", activeEnabled.isNotEmpty())
        manifestJson.put("lib_path", libVkPath)
        manifestJson.put("enabled_bundles", rewrittenBundles)

        val triggerJson = JSONObject()
            .put("enabled", activeEnabled.isNotEmpty())
            .put("manifest_path", gameManifestPath)
            .put("lib_path", libVkPath)

        val tmpManifest = File(context.cacheDir, "staged_manifest_${packageName}.json")
        val tmpTrigger = File(context.cacheDir, "staged_trigger_${packageName}.json")
        try {
            tmpManifest.writeText(manifestJson.toString(2))
            tmpTrigger.writeText(triggerJson.toString(2))

            val cmds = buildString {
                append("mkdir -p '$gameCacheXxmi/mods' '$triggerDir' && ")
                for (mod in activeEnabled) {
                    val modDir = "$gameCacheXxmi/mods/${mod.modId}"
                    append("mkdir -p '$modDir' && ")
                    append("cp -f '${mod.bundleFile.absolutePath}' '$modDir/bundle.xxmivk' && ")
                }
                append("cp -f '${tmpManifest.absolutePath}' '$gameManifestPath' && ")
                append("chown -R $gameUid:$gameUid '$gameCacheXxmi' && ")
                append("chmod -R 0755 '$gameCacheXxmi' && ")
                append("chcon -R --reference='/data/user/0/$packageName/cache' '$gameCacheXxmi' && ")
                append("cp -f '${tmpTrigger.absolutePath}' '$triggerPath' && ")
                append("chmod 0755 '$TRIGGER_ROOT' '$TRIGGER_ROOT/games' '$triggerDir' && ")
                append("chmod 0644 '$triggerPath'")
            }
            val (code, out) = runSu(cmds, timeoutSec = 20)
            require(code == 0) { "su SELinux staging failed (exit=$code): $out" }
            Log.i(TAG, "Staged ${activeEnabled.size} mods to $gameCacheXxmi (uid=$gameUid, lib=$libVkPath)")
        } finally {
            tmpManifest.delete()
            tmpTrigger.delete()
        }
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
