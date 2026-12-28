package com.xxmidroid.launcher

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class CatalogStatus(
    val entryCount: Int,
    val updatedAtMs: Long,
    val sha256Short: String,
    val updateAvailable: Boolean,
    val sourceLabel: String,
    val catalogUrl: String,
)

data class CatalogUpdateResult(
    val status: CatalogStatus,
    val updated: Boolean,
    val message: String,
)

object CatalogUpdater {
    const val DEFAULT_ZZZ_CATALOG_URL =
        "https://raw.githubusercontent.com/QLEDAndroid/XXMI-Droid/main/config/hash_maps/zzz_catalog.tsv"

    private const val PREFS_NAME = "xxmi_catalog_prefs"
    private const val KEY_URL_PREFIX = "catalog_url_"
    private const val CATALOG_FILE = "catalog.tsv"
    private const val META_FILE = "catalog_meta.json"
    private val REQUIRED_COLUMNS = listOf("hash", "asset_path", "bundle_id", "asset_type", "character_slot")

    fun getCatalogUrl(context: Context, packageName: String): String {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("$KEY_URL_PREFIX$packageName", null)
        return saved?.takeIf { it.startsWith("https://") } ?: DEFAULT_ZZZ_CATALOG_URL
    }

    fun setCatalogUrl(context: Context, packageName: String, url: String) {
        val trimmed = url.trim()
        require(trimmed.startsWith("https://")) { "Catalog URL must use HTTPS" }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("$KEY_URL_PREFIX$packageName", trimmed)
            .apply()
    }

    fun catalogFile(context: Context, packageName: String): File =
        File(ModStorage.gameDir(context, packageName), CATALOG_FILE)

    private fun metaFile(context: Context, packageName: String): File =
        File(ModStorage.gameDir(context, packageName), META_FILE)

    fun getStatus(context: Context, packageName: String): CatalogStatus {
        val file = catalogFile(context, packageName)
        val meta = runCatching {
            val mf = metaFile(context, packageName)
            if (mf.exists()) JSONObject(mf.readText()) else null
        }.getOrNull()

        val entryCount = if (file.exists()) {
            runCatching { countEntries(file.readText()) }.getOrDefault(0)
        } else {
            meta?.optInt("entry_count", 0) ?: 0
        }

        val shaShort = meta?.optString("sha256_short", "")?.takeIf { it.isNotBlank() }
            ?: if (file.exists()) sha256Hex(file.readBytes()).take(8) else "bundled"

        return CatalogStatus(
            entryCount = entryCount,
            updatedAtMs = meta?.optLong("updated_at_ms", 0L) ?: 0L,
            sha256Short = shaShort,
            updateAvailable = meta?.optBoolean("update_available", false) ?: false,
            sourceLabel = if (file.exists()) "OTA Catalog" else "Bundled Default",
            catalogUrl = getCatalogUrl(context, packageName),
        )
    }

    suspend fun checkAndUpdate(
        context: Context,
        packageName: String,
        applyUpdate: Boolean = true,
    ): Result<CatalogUpdateResult> = withContext(Dispatchers.IO) {
        runCatching {
            val urlStr = getCatalogUrl(context, packageName)
            require(urlStr.startsWith("https://")) { "Refusing non-HTTPS catalog URL" }

            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "text/tab-separated-values, text/plain")
                setRequestProperty("User-Agent", "XXMI-Droid/${BuildConfig.VERSION_NAME}")
            }

            val bytes = try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    error("Server returned HTTP $code")
                }
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }

            if (bytes.size > 4 * 1024 * 1024) {
                error("Catalog file too large (${bytes.size} bytes)")
            }

            val text = bytes.toString(Charsets.UTF_8)
            val parsedCount = validateTsvAndCount(text)
            val remoteSha = sha256Hex(bytes)

            val localFile = catalogFile(context, packageName)
            val localSha = if (localFile.exists()) {
                sha256Hex(localFile.readBytes())
            } else {
                ""
            }

            val hasChanged = remoteSha != localSha
            val nowMs = System.currentTimeMillis()

            if (hasChanged && applyUpdate) {
                val gDir = ModStorage.gameDir(context, packageName)
                val tmpFile = File(gDir, "$CATALOG_FILE.tmp")
                FileOutputStream(tmpFile).use { fos ->
                    fos.write(bytes)
                    fos.fd.sync()
                }
                if (!tmpFile.renameTo(localFile)) {
                    tmpFile.copyTo(localFile, overwrite = true)
                    tmpFile.delete()
                }
                writeMetaAtomic(
                    context = context,
                    packageName = packageName,
                    entryCount = parsedCount,
                    sha256 = remoteSha,
                    updatedAtMs = nowMs,
                    updateAvailable = false,
                )
                val status = getStatus(context, packageName)
                CatalogUpdateResult(
                    status = status,
                    updated = true,
                    message = "Catalog updated ($parsedCount entries)",
                )
            } else if (hasChanged) {
                val existingMeta = runCatching {
                    val mf = metaFile(context, packageName)
                    if (mf.exists()) JSONObject(mf.readText()) else null
                }.getOrNull()
                writeMetaAtomic(
                    context = context,
                    packageName = packageName,
                    entryCount = existingMeta?.optInt("entry_count", parsedCount) ?: parsedCount,
                    sha256 = localSha.ifBlank { remoteSha },
                    updatedAtMs = existingMeta?.optLong("updated_at_ms", 0L) ?: 0L,
                    updateAvailable = true,
                )
                val status = getStatus(context, packageName)
                CatalogUpdateResult(
                    status = status,
                    updated = false,
                    message = "New catalog available ($parsedCount entries)",
                )
            } else {
                writeMetaAtomic(
                    context = context,
                    packageName = packageName,
                    entryCount = parsedCount,
                    sha256 = remoteSha,
                    updatedAtMs = nowMs,
                    updateAvailable = false,
                )
                val status = getStatus(context, packageName)
                CatalogUpdateResult(
                    status = status,
                    updated = false,
                    message = "Catalog is up to date ($parsedCount entries)",
                )
            }
        }
    }

    private fun validateTsvAndCount(text: String): Int {
        val lines = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()
        if (lines.isEmpty()) {
            error("Empty catalog TSV")
        }
        val headerCols = lines.first().split('\t').map { it.trim().lowercase() }
        val missing = REQUIRED_COLUMNS.filter { it !in headerCols }
        if (missing.isNotEmpty()) {
            error("Invalid catalog header (missing: ${missing.joinToString(", ")})")
        }
        return (lines.size - 1).coerceAtLeast(0)
    }

    private fun countEntries(text: String): Int =
        runCatching { validateTsvAndCount(text) }.getOrDefault(0)

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun writeMetaAtomic(
        context: Context,
        packageName: String,
        entryCount: Int,
        sha256: String,
        updatedAtMs: Long,
        updateAvailable: Boolean,
    ) {
        val gDir = ModStorage.gameDir(context, packageName)
        val tmpFile = File(gDir, "$META_FILE.tmp")
        val finalFile = metaFile(context, packageName)
        val json = JSONObject()
            .put("entry_count", entryCount)
            .put("sha256", sha256)
            .put("sha256_short", sha256.take(8))
            .put("updated_at_ms", updatedAtMs)
            .put("update_available", updateAvailable)
        FileOutputStream(tmpFile).use { fos ->
            fos.write(json.toString(2).toByteArray(Charsets.UTF_8))
            fos.fd.sync()
        }
        if (!tmpFile.renameTo(finalFile)) {
            tmpFile.copyTo(finalFile, overwrite = true)
            tmpFile.delete()
        }
    }
}
