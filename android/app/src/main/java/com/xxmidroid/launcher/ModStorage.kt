package com.xxmidroid.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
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
    val uiLabel: String = shortName,
)

data class ModLoadout(
    val id: String,
    val name: String,
    val enabledModIds: List<String>,
    val selectedPresetsByModId: Map<String, String>,
    val updatedAtMs: Long,
    val isBuiltIn: Boolean = false,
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
    val warnings: List<String> = emptyList(),
    val previewFile: File? = null,
    val staticEnabled: Boolean = false,
    val selectedVariant: String = "Default",
    val targetBundleTags: List<String> = emptyList(),
    val availableVariants: List<String> = emptyList(),
)

object ModStorage {
    private const val PREFS_NAME = "xxmi_prefs"
    private const val KEY_LOW_RAM_ASTC = "low_ram_4gb_astc"
    const val CLEAN_STOCK_LOADOUT_ID = "__clean_stock__"

    val supportedGames = listOf(
        GameTarget("ZZMI", "Zenless Zone Zero", "com.HoYoverse.Nap", uiLabel = "ZZZ"),
        GameTarget("GIMI", "Genshin Impact", "com.miHoYo.GenshinImpact", uiLabel = "GI"),
        GameTarget("SRMI", "Honkai: Star Rail", "com.HoYoverse.hkrpgoversea", uiLabel = "HSR"),
        GameTarget("WWMI", "Wuthering Waves", "com.kurogame.wutheringwaves.global", uiLabel = "WuWa"),
        GameTarget("Test APK", "XXMI Vulkan Test", "com.xxmidroid.vktest", uiLabel = "Test"),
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
            val preview = listOf("thumb.webp", "preview.png", "preview.jpg", "preview.jpeg", "preview.webp")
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
            val warnArr = meta?.optJSONArray("warnings")
            val warningsList = if (warnArr != null) {
                (0 until warnArr.length()).mapNotNull { idx ->
                    warnArr.optString(idx, "").takeIf { it.isNotBlank() }
                }
            } else emptyList()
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
                warningCount = meta?.optInt("warnings_count", 0) ?: warningsList.size,
                warnings = warningsList,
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

    fun setModsEnabled(context: Context, packageName: String, modIds: Set<String>, enabled: Boolean) {
        modIds.forEach { modId ->
            setModEnabled(context, packageName, modId, enabled)
        }
    }

    fun saveCustomPreviewThumbnail(
        context: Context,
        packageName: String,
        modId: String,
        imageUri: Uri,
    ): File {
        val modDir = File(modsDir(context, packageName), modId).apply { mkdirs() }
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(imageUri)?.use { input ->
            BitmapFactory.decodeStream(input, null, boundsOpts)
        } ?: error("Unable to read selected image")

        val maxDim = 384
        var sampleSize = 1
        val rawW = boundsOpts.outWidth.coerceAtLeast(1)
        val rawH = boundsOpts.outHeight.coerceAtLeast(1)
        while ((rawW / sampleSize) > maxDim * 2 || (rawH / sampleSize) > maxDim * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = context.contentResolver.openInputStream(imageUri)?.use { input ->
            BitmapFactory.decodeStream(input, null, decodeOpts)
        } ?: error("Unable to decode selected image")

        val scale = minOf(
            1f,
            maxDim.toFloat() / decoded.width.coerceAtLeast(1),
            maxDim.toFloat() / decoded.height.coerceAtLeast(1),
        )
        val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
        val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        val tmpFile = File(modDir, "thumb.webp.tmp")
        val finalFile = File(modDir, "thumb.webp")
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        try {
            FileOutputStream(tmpFile).use { fos ->
                if (!scaled.compress(format, 85, fos)) {
                    error("Failed to compress thumbnail as WebP")
                }
                fos.fd.sync()
            }
            if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }
        } finally {
            if (!scaled.isRecycled) scaled.recycle()
        }
        return finalFile
    }

    fun extractModFilterTags(mod: ImportedMod): List<String> {
        val tags = linkedSetOf<String>()
        mod.targetBundleTags.forEach { raw ->
            val cleaned = raw.trim()
            if (cleaned.isNotEmpty()) {
                val parts = cleaned.split("/", ":", "|").map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.isNotEmpty()) {
                    tags.add(parts.first())
                }
                if (parts.size > 1) {
                    tags.add(cleaned)
                }
            }
        }
        return tags.toList()
    }

    private fun loadoutsFile(context: Context, packageName: String): File =
        File(gameDir(context, packageName), "loadouts.json")

    fun cleanStockLoadout(): ModLoadout = ModLoadout(
        id = CLEAN_STOCK_LOADOUT_ID,
        name = "Clean Stock (All Off)",
        enabledModIds = emptyList(),
        selectedPresetsByModId = emptyMap(),
        updatedAtMs = 0L,
        isBuiltIn = true,
    )

    fun listLoadouts(context: Context, packageName: String): List<ModLoadout> {
        val file = loadoutsFile(context, packageName)
        val saved = if (!file.exists()) {
            emptyList()
        } else {
            runCatching {
                val root = JSONObject(file.readText())
                val arr = root.optJSONArray("loadouts") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i)
                        if (obj != null) {
                            val id = obj.optString("id", "")
                            val name = obj.optString("name", "")
                            if (id.isNotBlank() && name.isNotBlank()) {
                                val enabledArr = obj.optJSONArray("enabledModIds") ?: JSONArray()
                                val enabledIds = (0 until enabledArr.length()).mapNotNull { idx ->
                                    enabledArr.optString(idx, "").takeIf { it.isNotBlank() }
                                }
                                val presetsObj = obj.optJSONObject("selectedPresetsByModId") ?: JSONObject()
                                val presetsMap = buildMap {
                                    val keys = presetsObj.keys()
                                    while (keys.hasNext()) {
                                        val k = keys.next()
                                        val v = presetsObj.optString(k, "")
                                        if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                                    }
                                }
                                add(
                                    ModLoadout(
                                        id = id,
                                        name = name,
                                        enabledModIds = enabledIds,
                                        selectedPresetsByModId = presetsMap,
                                        updatedAtMs = obj.optLong("updatedAtMs", 0L),
                                        isBuiltIn = false,
                                    ),
                                )
                            }
                        }
                    }
                }
            }.getOrElse { emptyList() }
        }
        return listOf(cleanStockLoadout()) + saved.sortedByDescending { it.updatedAtMs }
    }

    fun saveLoadout(
        context: Context,
        packageName: String,
        name: String,
        mods: List<ImportedMod>,
        existingId: String? = null,
    ): ModLoadout {
        val cleanName = name.trim().ifBlank { "Custom Loadout" }
        val current = listLoadouts(context, packageName).filter { !it.isBuiltIn }.toMutableList()
        val id = existingId?.takeIf { it != CLEAN_STOCK_LOADOUT_ID }
            ?: "loadout_${UUID.randomUUID().toString().take(8)}"
        val entry = ModLoadout(
            id = id,
            name = cleanName,
            enabledModIds = mods.filter { it.enabled }.map { it.modId },
            selectedPresetsByModId = mods.associate { it.modId to it.selectedVariant },
            updatedAtMs = System.currentTimeMillis(),
            isBuiltIn = false,
        )
        current.removeAll { it.id == id }
        current.add(0, entry)
        writeLoadoutsAtomic(context, packageName, current)
        return entry
    }

    fun renameLoadout(
        context: Context,
        packageName: String,
        loadoutId: String,
        newName: String,
    ): Boolean {
        if (loadoutId == CLEAN_STOCK_LOADOUT_ID) return false
        val cleanName = newName.trim()
        if (cleanName.isBlank()) return false
        val current = listLoadouts(context, packageName).filter { !it.isBuiltIn }.toMutableList()
        val idx = current.indexOfFirst { it.id == loadoutId }
        if (idx < 0) return false
        current[idx] = current[idx].copy(
            name = cleanName,
            updatedAtMs = System.currentTimeMillis(),
        )
        writeLoadoutsAtomic(context, packageName, current)
        return true
    }

    fun deleteLoadout(
        context: Context,
        packageName: String,
        loadoutId: String,
    ): Boolean {
        if (loadoutId == CLEAN_STOCK_LOADOUT_ID) return false
        val current = listLoadouts(context, packageName).filter { !it.isBuiltIn }.toMutableList()
        val removed = current.removeAll { it.id == loadoutId }
        if (removed) {
            writeLoadoutsAtomic(context, packageName, current)
        }
        return removed
    }

    fun applyLoadout(
        context: Context,
        packageName: String,
        loadout: ModLoadout,
    ): List<ImportedMod> {
        val allMods = listMods(context, packageName)
        val enabledSet = loadout.enabledModIds.toSet()
        allMods.forEach { mod ->
            val shouldEnable = mod.modId in enabledSet
            val preset = loadout.selectedPresetsByModId[mod.modId]
            setModEnabled(context, packageName, mod.modId, shouldEnable)
            if (!preset.isNullOrBlank()) {
                setStaticModMetadata(context, packageName, mod.modId, selectedVariant = preset)
            }
        }
        return listMods(context, packageName)
    }

    private fun writeLoadoutsAtomic(
        context: Context,
        packageName: String,
        loadouts: List<ModLoadout>,
    ) {
        val gDir = gameDir(context, packageName)
        val tmpFile = File(gDir, "loadouts.json.tmp")
        val finalFile = loadoutsFile(context, packageName)
        val arr = JSONArray()
        loadouts.forEach { l ->
            val enabledArr = JSONArray()
            l.enabledModIds.forEach { enabledArr.put(it) }
            val presetsObj = JSONObject()
            l.selectedPresetsByModId.forEach { (k, v) -> presetsObj.put(k, v) }
            arr.put(
                JSONObject()
                    .put("id", l.id)
                    .put("name", l.name)
                    .put("enabledModIds", enabledArr)
                    .put("selectedPresetsByModId", presetsObj)
                    .put("updatedAtMs", l.updatedAtMs),
            )
        }
        val root = JSONObject()
            .put("schema_version", 1)
            .put("loadouts", arr)
        FileOutputStream(tmpFile).use { fos ->
            fos.write(root.toString(2).toByteArray(Charsets.UTF_8))
            fos.fd.sync()
        }
        if (!tmpFile.renameTo(finalFile)) {
            tmpFile.copyTo(finalFile, overwrite = true)
            tmpFile.delete()
        }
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
