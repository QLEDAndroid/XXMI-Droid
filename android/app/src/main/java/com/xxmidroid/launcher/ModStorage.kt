package com.xxmidroid.launcher

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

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
    val assetCount: Int = 0,
    val ruleCount: Int = 0,
    val varCount: Int = 0,
    val texturesDecoded: Int = 0,
    val warningCount: Int = 0,
    val previewFile: File? = null,
    val staticEnabled: Boolean = false,
    val selectedVariant: String = "Default",
    val targetBundleTags: List<String> = emptyList(),
    val availableVariants: List<String> = emptyList(),
)

object ModStorage {
    private const val PREFS_NAME = "xxmi_prefs"
    private const val KEY_LOW_RAM_ASTC = "low_ram_4gb_astc"

    val supportedGames = listOf(
        GameTarget("ZZMI", "Zenless Zone Zero", "com.HoYoverse.Nap"),
        GameTarget("GIMI", "Genshin Impact", "com.miHoYo.GenshinImpact"),
        GameTarget("SRMI", "Honkai: Star Rail", "com.HoYoverse.hkrpgoversea"),
        GameTarget("Test APK", "XXMI Vulkan Test", "com.xxmidroid.vktest"),
    )

    fun isLowRamAstcEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOW_RAM_ASTC, false)

    fun setLowRamAstcEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LOW_RAM_ASTC, enabled)
            .apply()
    }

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
            val preview = listOf("preview.png", "preview.jpg", "preview.jpeg", "preview.webp")
                .map { File(modDir, it) }
                .firstOrNull { it.exists() && it.isFile }
            val tagsArr = meta?.optJSONArray("target_bundle_tags")
            val tags = if (tagsArr != null) {
                (0 until tagsArr.length()).mapNotNull { idx ->
                    tagsArr.optString(idx, "").takeIf { it.isNotBlank() }
                }
            } else emptyList()
            val varsCount = meta?.optInt("vars", 0) ?: 0
            val presetsFile = File(modDir, "presets.json")
            val variants = buildList {
                if (presetsFile.exists()) {
                    val pJson = runCatching { JSONObject(presetsFile.readText()) }.getOrNull()
                    val pArr = pJson?.optJSONArray("presets")
                    if (pArr != null) {
                        for (i in 0 until pArr.length()) {
                            val lbl = pArr.optJSONObject(i)?.optString("label", "").orEmpty()
                            if (lbl.isNotBlank()) add(lbl)
                        }
                    }
                }
                if (isEmpty()) {
                    val vArr = meta?.optJSONArray("available_variants")
                    if (vArr != null) {
                        for (i in 0 until vArr.length()) {
                            val v = vArr.optString(i, "")
                            if (v.isNotBlank()) add(v)
                        }
                    }
                }
                if (isEmpty()) {
                    add("Default")
                    if (varsCount > 0) {
                        add("Variant 1")
                        add("Variant 2")
                    }
                }
            }
            ImportedMod(
                modId = modDir.name,
                displayName = meta?.optString("display_name", modDir.name) ?: modDir.name,
                fileSizeBytes = bundle.length(),
                sha256Short = meta?.optString("sha256_short", "--------") ?: "--------",
                enabled = meta?.optBoolean("enabled", true) ?: true,
                bundleFile = bundle,
                assetCount = meta?.optInt("assets", 0) ?: 0,
                ruleCount = meta?.optInt("rules", 0) ?: 0,
                varCount = varsCount,
                texturesDecoded = meta?.optInt("textures_decoded", 0) ?: 0,
                warningCount = meta?.optInt("warnings_count", 0) ?: 0,
                previewFile = preview,
                staticEnabled = meta?.optBoolean("static_enabled", false) ?: false,
                selectedVariant = meta?.optString("selected_variant", "Default") ?: "Default",
                targetBundleTags = tags,
                availableVariants = variants,
            )
        }.sortedBy { it.displayName.lowercase() }
    }

    fun importUri(
        context: Context,
        packageName: String,
        gameShortName: String,
        uri: Uri,
        onProgress: (String) -> Unit = {},
    ): ImportedMod {
        val rawName = resolveDisplayName(context, uri)
        val mime = context.contentResolver.getType(uri)?.lowercase().orEmpty()
        val isZip = rawName.lowercase().endsWith(".zip") ||
            mime == "application/zip" ||
            mime == "application/x-zip-compressed"

        return if (isZip) {
            importZipMod(context, packageName, gameShortName, uri, rawName, onProgress)
        } else {
            onProgress("Importing $rawName...")
            importBundle(context, packageName, uri, rawName)
        }
    }

    fun importBundle(
        context: Context,
        packageName: String,
        uri: Uri,
        rawDisplayName: String? = null,
    ): ImportedMod {
        val displayName = (rawDisplayName ?: resolveDisplayName(context, uri))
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
            .put("source_type", "xxmivk")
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

    private fun importZipMod(
        context: Context,
        packageName: String,
        gameShortName: String,
        uri: Uri,
        rawName: String,
        onProgress: (String) -> Unit,
    ): ImportedMod {
        val displayName = rawName
            .removeSuffix(".zip")
            .removeSuffix(".ZIP")
            .ifBlank { "pc_mod" }
        val tmpDir = File(context.cacheDir, "xxmi_import_tmp/${UUID.randomUUID()}").apply { mkdirs() }

        try {
            onProgress("Extracting $rawName...")
            val canonicalRoot = tmpDir.canonicalFile
            context.contentResolver.openInputStream(uri)?.use { rawIn ->
                ZipInputStream(BufferedInputStream(rawIn)).use { zis ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val outFile = File(canonicalRoot, entry.name)
                        val canonicalOut = outFile.canonicalFile
                        val rootPrefix = canonicalRoot.path + File.separator
                        if (canonicalOut.path != canonicalRoot.path && !canonicalOut.path.startsWith(rootPrefix)) {
                            throw SecurityException("Blocked Zip Slip entry: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            canonicalOut.mkdirs()
                        } else {
                            canonicalOut.parentFile?.mkdirs()
                            FileOutputStream(canonicalOut).use { fos ->
                                while (true) {
                                    val r = zis.read(buf)
                                    if (r <= 0) break
                                    fos.write(buf, 0, r)
                                }
                            }
                        }
                        zis.closeEntry()
                    }
                }
            } ?: error("Unable to open ZIP URI: $uri")

            val previewSrc = findPreviewImage(tmpDir)

            onProgress("Converting $displayName to .xxmivk...")
            val modId = "${displayName.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(24)}_${
                UUID.randomUUID().toString().take(6)
            }"
            val modDir = File(modsDir(context, packageName), modId).apply { mkdirs() }
            val destFile = File(modDir, "bundle.xxmivk")

            val targetGame = gameShortName.lowercase().replace(" ", "_")
            val lowRamMode = isLowRamAstcEnabled(context)
            val resRaw = XxmiNativeBridge.nativeConvertModDir(
                tmpDir.absolutePath,
                destFile.absolutePath,
                targetGame,
                lowRamMode,
                if (lowRamMode) 1024 else 0,
            )
            val resJson = JSONObject(resRaw)
            if (!resJson.optBoolean("ok", false)) {
                modDir.deleteRecursively()
                val errMsg = resJson.optString("error_message", "Native conversion failed")
                error(errMsg)
            }

            var copiedPreview: File? = null
            if (previewSrc != null) {
                val ext = previewSrc.extension.lowercase().ifBlank { "png" }
                val previewDst = File(modDir, "preview.$ext")
                runCatching {
                    previewSrc.copyTo(previewDst, overwrite = true)
                    copiedPreview = previewDst
                }
            }

            val shaShort = sha256ShortOfFile(destFile)
            val assetsCount = resJson.optInt("assets", 0)
            val rulesCount = resJson.optInt("rules", 0)
            val varsCount = resJson.optInt("vars", 0)
            val texDecoded = resJson.optInt("textures_decoded", 0)
            val warningsArr = resJson.optJSONArray("warnings") ?: JSONArray()

            val meta = JSONObject()
                .put("display_name", displayName)
                .put("sha256_short", shaShort)
                .put("enabled", true)
                .put("source_type", "zip")
                .put("assets", assetsCount)
                .put("rules", rulesCount)
                .put("vars", varsCount)
                .put("textures_decoded", texDecoded)
                .put("warnings_count", warningsArr.length())
                .put("warnings", warningsArr)
            File(modDir, "meta.json").writeText(meta.toString(2))

            return ImportedMod(
                modId = modId,
                displayName = displayName,
                fileSizeBytes = destFile.length(),
                sha256Short = shaShort,
                enabled = true,
                bundleFile = destFile,
                assetCount = assetsCount,
                ruleCount = rulesCount,
                varCount = varsCount,
                texturesDecoded = texDecoded,
                warningCount = warningsArr.length(),
                previewFile = copiedPreview,
            )
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun findPreviewImage(root: File): File? {
        val imageExts = setOf("png", "jpg", "jpeg", "webp")
        val candidates = root.walkTopDown()
            .maxDepth(4)
            .filter { it.isFile && it.extension.lowercase() in imageExts }
            .filter { f -> !f.name.lowercase().startsWith("disabled") }
            .toList()
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull { f ->
            val n = f.nameWithoutExtension.lowercase()
            n.contains("preview") || n.contains("thumb") || n.contains("icon") || n.contains("cover")
        } ?: candidates.first()
    }

    private fun sha256ShortOfFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val r = fis.read(buf)
                if (r <= 0) break
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().take(4).joinToString("") { "%02x".format(it) }
    }

    fun setModEnabled(context: Context, packageName: String, modId: String, enabled: Boolean) {
        val metaFile = File(modsDir(context, packageName), "$modId/meta.json")
        val meta = if (metaFile.exists()) {
            runCatching { JSONObject(metaFile.readText()) }.getOrElse { JSONObject() }
        } else JSONObject()
        meta.put("enabled", enabled)
        metaFile.writeText(meta.toString(2))
    }

    fun setStaticModMetadata(
        context: Context,
        packageName: String,
        modId: String,
        staticEnabled: Boolean? = null,
        selectedVariant: String? = null,
        targetBundleTags: List<String>? = null,
    ) {
        val metaFile = File(modsDir(context, packageName), "$modId/meta.json")
        val meta = if (metaFile.exists()) {
            runCatching { JSONObject(metaFile.readText()) }.getOrElse { JSONObject() }
        } else JSONObject()
        if (staticEnabled != null) meta.put("static_enabled", staticEnabled)
        if (selectedVariant != null) meta.put("selected_variant", selectedVariant)
        if (targetBundleTags != null) {
            val arr = JSONArray()
            targetBundleTags.forEach { arr.put(it) }
            meta.put("target_bundle_tags", arr)
        }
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
            val tagsArr = JSONArray()
            mod.targetBundleTags.forEach { tagsArr.put(it) }
            enabledArr.put(
                JSONObject()
                    .put("mod_id", mod.modId)
                    .put("path", "mods/${mod.modId}/bundle.xxmivk")
                    .put("priority", idx)
                    .put("static_enabled", mod.staticEnabled)
                    .put("selected_variant", mod.selectedVariant)
                    .put("target_bundle_tags", tagsArr),
            )
        }

        val manifest = JSONObject()
            .put("schema_version", 1)
            .put("package_name", packageName)
            .put("enabled", enabledArr.length() > 0)
            .put("low_ram_astc", isLowRamAstcEnabled(context))
            .put("launcher_uid", android.os.Process.myUid())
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
