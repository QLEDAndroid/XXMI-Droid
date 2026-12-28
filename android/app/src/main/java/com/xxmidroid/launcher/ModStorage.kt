package com.xxmidroid.launcher

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

data class GameTarget(
    val shortName: String,
    val displayName: String,
    val packageName: String,
)

data class ImportedMod(
    val modId: String,
    val displayName: String,
    val fileSizeBytes: Long,
    val sha256Short: String,
    val enabled: Boolean,
    val bundleFile: File,
)

object ModStorage {
    val supportedGames = listOf(
        GameTarget("ZZMI", "Zenless Zone Zero", "com.HoYoverse.Nap"),
        GameTarget("GIMI", "Genshin Impact", "com.miHoYo.GenshinImpact"),
        GameTarget("SRMI", "Honkai: Star Rail", "com.HoYoverse.hkrpgoversea"),
        GameTarget("Test APK", "XXMI Vulkan Test", "com.xxmidroid.vktest"),
    )

    fun gameDir(context: Context, packageName: String): File =
        File(context.filesDir, "xxmi/games/$packageName").apply { mkdirs() }

    fun modsDir(context: Context, packageName: String): File =
        File(gameDir(context, packageName), "mods").apply { mkdirs() }

    fun listMods(context: Context, packageName: String): List<ImportedMod> {
        val dir = modsDir(context, packageName)
        val entries = dir.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return entries.mapNotNull { modDir ->
            val bundle = File(modDir, "bundle.xxmivk")
            if (!bundle.exists()) return@mapNotNull null
            val metaFile = File(modDir, "meta.json")
            val meta = if (metaFile.exists()) {
                runCatching { JSONObject(metaFile.readText()) }.getOrNull()
            } else null
            ImportedMod(
                modId = modDir.name,
                displayName = meta?.optString("display_name", modDir.name) ?: modDir.name,
                fileSizeBytes = bundle.length(),
                sha256Short = meta?.optString("sha256_short", "--------") ?: "--------",
                enabled = meta?.optBoolean("enabled", true) ?: true,
                bundleFile = bundle,
            )
        }.sortedBy { it.displayName.lowercase() }
    }

    fun importBundle(context: Context, packageName: String, uri: Uri): ImportedMod {
        val displayName = resolveDisplayName(context, uri)
            .removeSuffix(".xxmivk")
            .ifBlank { "mod_bundle" }
        val modId = "${displayName.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(24)}_${
            UUID.randomUUID().toString().take(6)
        }"
        val modDir = File(modsDir(context, packageName), modId).apply { mkdirs() }
        val destFile = File(modDir, "bundle.xxmivk")

        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    digest.update(buf, 0, read)
                    output.write(buf, 0, read)
                }
                output.fd.sync()
            }
        } ?: error("Unable to open SAF URI: $uri")

        val shaShort = digest.digest().take(4).joinToString("") { "%02x".format(it) }
        val meta = JSONObject()
            .put("display_name", displayName)
            .put("sha256_short", shaShort)
            .put("enabled", true)
        File(modDir, "meta.json").writeText(meta.toString(2))

        return ImportedMod(
            modId = modId,
            displayName = displayName,
            fileSizeBytes = destFile.length(),
            sha256Short = shaShort,
            enabled = true,
            bundleFile = destFile,
        )
    }

    fun setModEnabled(context: Context, packageName: String, modId: String, enabled: Boolean) {
        val metaFile = File(modsDir(context, packageName), "$modId/meta.json")
        val meta = if (metaFile.exists()) {
            runCatching { JSONObject(metaFile.readText()) }.getOrElse { JSONObject() }
        } else JSONObject()
        meta.put("enabled", enabled)
        metaFile.writeText(meta.toString(2))
    }

    fun writeActiveManifestAtomic(
        context: Context,
        packageName: String,
        mods: List<ImportedMod>,
    ): File {
        val gDir = gameDir(context, packageName)
        val tmpFile = File(gDir, "active_manifest.json.tmp")
        val finalFile = File(gDir, "active_manifest.json")

        val enabledArr = JSONArray()
        mods.filter { it.enabled }.forEachIndexed { idx, mod ->
            enabledArr.put(
                JSONObject()
                    .put("mod_id", mod.modId)
                    .put("path", "mods/${mod.modId}/bundle.xxmivk")
                    .put("priority", idx),
            )
        }

        val manifest = JSONObject()
            .put("schema_version", 1)
            .put("package_name", packageName)
            .put("hash_map_path", "hash_map.json")
            .put("enabled_bundles", enabledArr)

        FileOutputStream(tmpFile).use { fos ->
            fos.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            fos.fd.sync()
        }
        if (!tmpFile.renameTo(finalFile)) {
            tmpFile.copyTo(finalFile, overwrite = true)
            tmpFile.delete()
        }
        return finalFile
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx) ?: "bundle.xxmivk"
                }
            }
        return uri.lastPathSegment ?: "bundle.xxmivk"
    }
}
