package com.xxmidroid.launcher

import android.content.Context
import org.json.JSONObject
import java.io.File

enum class StockState {
    NO_BACKUP,
    CLEAN_STOCK,
    MODDED_ACTIVE,
    HALF_WIPED,
    GAME_UPDATED,
}

data class StockGuardStatus(
    val state: StockState,
    val hasBackup: Boolean,
    val stockSha256: String,
    val liveSha256: String,
    val customBlkExists: Boolean,
    val resVersionPersist: String,
    val resVersionRemote: String,
    val message: String,
)

object StockBlkGuard {
    private const val INDEX_BLK = "2837526243.blk"
    private const val CUSTOM_BLK = "4294967281.blk"
    private const val BACKUP_FILE = "stock_2837526243.blk"
    private const val STATE_FILE = "guard_state.json"

    fun remoteFilesDir(packageName: String): String =
        "/storage/emulated/0/Android/data/$packageName/files"

    fun remoteIndexPath(packageName: String): String =
        "${remoteFilesDir(packageName)}/Blocks/$INDEX_BLK"

    fun remoteCustomBlkPath(packageName: String): String =
        "${remoteFilesDir(packageName)}/Blocks/$CUSTOM_BLK"

    fun guardDir(context: Context, packageName: String): File =
        File(ModStorage.gameDir(context, packageName), "stock_guard").apply { mkdirs() }

    fun backupFile(context: Context, packageName: String): File =
        File(guardDir(context, packageName), BACKUP_FILE)

    private fun stateFile(context: Context, packageName: String): File =
        File(guardDir(context, packageName), STATE_FILE)

    fun ensureCleanStockBackup(
        context: Context,
        svc: IBlkFileService,
        packageName: String,
        forceRecapture: Boolean = false,
    ): Result<StockGuardStatus> = runCatching {
        val localBackup = backupFile(context, packageName)
        val livePath = remoteIndexPath(packageName)
        val customPath = remoteCustomBlkPath(packageName)

        if (!localBackup.exists() || forceRecapture) {
            val customStat = JSONObject(svc.statFile(customPath))
            if (customStat.optBoolean("exists", false)) {
                error("Cannot capture clean backup: $CUSTOM_BLK already exists in Blocks/. Restore stock game files first.")
            }

            val headerSlice = svc.readBlockSlice(livePath, 0L, 64)
                ?: error("Failed to read header of $livePath via Shizuku")
            if (headerSlice.size < 16 ||
                headerSlice[0] != 'm'.code.toByte() ||
                headerSlice[1] != 'h'.code.toByte() ||
                headerSlice[2] != 'y'.code.toByte() ||
                headerSlice[3] != '1'.code.toByte()
            ) {
                error("Rejected backup: $INDEX_BLK lacks valid mhy1 magic")
            }

            val tmpBackup = File(guardDir(context, packageName), "$BACKUP_FILE.tmp")
            try {
                if (!ShizukuBlkClient.copyRemoteToLocalFile(svc, livePath, tmpBackup)) {
                    error("Failed to copy $livePath to local backup")
                }
                val bytes = tmpBackup.readBytes()
                val markerAscii = "4294967281".toByteArray(Charsets.US_ASCII)
                if (containsSubarray(bytes, markerAscii)) {
                    error("Rejected backup: $INDEX_BLK already references custom block 4294967281")
                }
                val sha = ShizukuBlkClient.sha256Bytes(bytes)
                if (!tmpBackup.renameTo(localBackup)) {
                    tmpBackup.copyTo(localBackup, overwrite = true)
                    tmpBackup.delete()
                }
                val persistSha = svc.sha256File("${remoteFilesDir(packageName)}/res_version_persist").orEmpty()
                val remoteSha = svc.sha256File("${remoteFilesDir(packageName)}/res_version_remote").orEmpty()
                val stateJson = JSONObject()
                    .put("stock_sha256", sha)
                    .put("stock_size", bytes.size)
                    .put("res_version_persist_sha256", persistSha)
                    .put("res_version_remote_sha256", remoteSha)
                    .put("captured_at_ms", System.currentTimeMillis())
                stateFile(context, packageName).writeText(stateJson.toString(2))
            } finally {
                runCatching { tmpBackup.delete() }
            }
        }

        inspectGuardState(context, svc, packageName)
    }

    fun inspectGuardState(
        context: Context,
        svc: IBlkFileService?,
        packageName: String,
    ): StockGuardStatus {
        val localBackup = backupFile(context, packageName)
        val savedState = if (stateFile(context, packageName).exists()) {
            runCatching { JSONObject(stateFile(context, packageName).readText()) }.getOrNull()
        } else null

        val stockSha = savedState?.optString("stock_sha256", "").orEmpty()
            .ifBlank { ShizukuBlkClient.sha256File(localBackup).orEmpty() }
        val savedPersistSha = savedState?.optString("res_version_persist_sha256", "").orEmpty()
        val savedRemoteSha = savedState?.optString("res_version_remote_sha256", "").orEmpty()

        if (svc == null) {
            return StockGuardStatus(
                state = if (localBackup.exists()) StockState.CLEAN_STOCK else StockState.NO_BACKUP,
                hasBackup = localBackup.exists(),
                stockSha256 = stockSha,
                liveSha256 = "",
                customBlkExists = false,
                resVersionPersist = savedPersistSha,
                resVersionRemote = savedRemoteSha,
                message = if (localBackup.exists()) "Backup ready (Shizuku offline)" else "No stock backup yet (connect Shizuku)",
            )
        }

        val livePath = remoteIndexPath(packageName)
        val customPath = remoteCustomBlkPath(packageName)
        val liveSha = svc.sha256File(livePath).orEmpty()
        val customExists = runCatching {
            JSONObject(svc.statFile(customPath)).optBoolean("exists", false)
        }.getOrDefault(false)
        val livePersistSha = svc.sha256File("${remoteFilesDir(packageName)}/res_version_persist").orEmpty()
        val liveRemoteSha = svc.sha256File("${remoteFilesDir(packageName)}/res_version_remote").orEmpty()

        if (!localBackup.exists() || stockSha.isBlank()) {
            return StockGuardStatus(
                state = StockState.NO_BACKUP,
                hasBackup = false,
                stockSha256 = "",
                liveSha256 = liveSha,
                customBlkExists = customExists,
                resVersionPersist = livePersistSha,
                resVersionRemote = liveRemoteSha,
                message = if (liveSha.isBlank()) "Blocks/$INDEX_BLK not found" else "No stock backup captured yet",
            )
        }

        val persistChanged = savedPersistSha.isNotBlank() && livePersistSha.isNotBlank() && savedPersistSha != livePersistSha
        val remoteChanged = savedRemoteSha.isNotBlank() && liveRemoteSha.isNotBlank() && savedRemoteSha != liveRemoteSha
        val versionChanged = persistChanged || remoteChanged

        val state = when {
            versionChanged -> StockState.GAME_UPDATED
            liveSha.isNotBlank() && liveSha != stockSha && !customExists -> StockState.HALF_WIPED
            liveSha.isNotBlank() && liveSha != stockSha && customExists -> StockState.MODDED_ACTIVE
            else -> StockState.CLEAN_STOCK
        }

        val msg = when (state) {
            StockState.CLEAN_STOCK -> "Clean stock verified (${stockSha.take(12)}…)"
            StockState.MODDED_ACTIVE -> "Modded index active + $CUSTOM_BLK present"
            StockState.HALF_WIPED -> "HALF-WIPED: $INDEX_BLK is modded while $CUSTOM_BLK was deleted by hotfix!"
            StockState.GAME_UPDATED -> "ZZZ version changed (persist=${livePersistSha.take(8)}…); recapture stock backup"
            StockState.NO_BACKUP -> "No stock backup"
        }

        return StockGuardStatus(
            state = state,
            hasBackup = true,
            stockSha256 = stockSha,
            liveSha256 = liveSha,
            customBlkExists = customExists,
            resVersionPersist = livePersistSha.ifBlank { savedPersistSha },
            resVersionRemote = liveRemoteSha.ifBlank { savedRemoteSha },
            message = msg,
        )
    }

    fun restoreCleanStock(
        context: Context,
        svc: IBlkFileService,
        packageName: String,
    ): Result<String> = runCatching {
        val localBackup = backupFile(context, packageName)
        require(localBackup.exists()) { "No stock backup found at ${localBackup.absolutePath}" }
        val expectedSha = ShizukuBlkClient.sha256File(localBackup)
            ?: error("Failed to hash stock backup")

        val extStageDir = File(context.getExternalFilesDir(null), "xxmi_stage").apply { mkdirs() }
        val stagedFile = File(extStageDir, BACKUP_FILE)
        try {
            localBackup.copyTo(stagedFile, overwrite = true)
            val writeRes = svc.writeFileAtomic(
                remoteIndexPath(packageName),
                stagedFile.absolutePath,
                expectedSha,
            )
            require(writeRes.startsWith("OK:")) { "Atomic restore failed: $writeRes" }
            val deletedCustom = svc.deleteFile(remoteCustomBlkPath(packageName))
            "Restored clean stock $INDEX_BLK (sha256=${expectedSha.take(12)}…, customDeleted=$deletedCustom)"
        } finally {
            runCatching { stagedFile.delete() }
        }
    }

    private fun containsSubarray(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}
