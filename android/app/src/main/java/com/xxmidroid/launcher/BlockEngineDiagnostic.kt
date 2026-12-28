package com.xxmidroid.launcher

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BlockDiagnosticResult(
    val summaryLine: String,
    val jsonReport: JSONObject,
    val textReport: String,
)

object BlockEngineDiagnostic {

    suspend fun runAll(context: Context, packageName: String): BlockDiagnosticResult {
        val root = JSONObject()
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())
        root.put("timestamp", timestamp)
        root.put("device", "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        root.put("android_sdk", Build.VERSION.SDK_INT)
        root.put("package_name", packageName)

        // 1) Shizuku UID 2000 connection + Blocks/2837526243.blk stat/readback
        val svc = ShizukuBlkClient.getService(timeoutMs = 5000L)
        val svcUid = svc?.let { runCatching { it.uid }.getOrDefault(-1) } ?: -1
        val indexPath = StockBlkGuard.remoteIndexPath(packageName)
        val statJson = svc?.let {
            runCatching { JSONObject(it.statFile(indexPath)) }.getOrNull()
        }
        val headerSlice = svc?.let {
            runCatching { it.readBlockSlice(indexPath, 0L, 64) }.getOrNull()
        }
        val hasMhy1Magic = headerSlice != null && headerSlice.size >= 4 &&
            headerSlice[0] == 'm'.code.toByte() &&
            headerSlice[1] == 'h'.code.toByte() &&
            headerSlice[2] == 'y'.code.toByte() &&
            headerSlice[3] == '1'.code.toByte()

        val check1 = JSONObject()
            .put("shizuku_connected", svc != null)
            .put("service_uid", svcUid)
            .put("index_path", indexPath)
            .put("index_stat", statJson ?: JSONObject().put("exists", false))
            .put("header_readback_bytes", headerSlice?.size ?: 0)
            .put("mhy1_magic", hasMhy1Magic)
        root.put("check_1_shizuku_blk", check1)

        // 2) libunity.so mhy1 key auto-extraction + header verification
        val extractRes = runCatching {
            Mhy1KeyExtractor.extractFromInstalledGame(context, packageName, headerSlice)
        }.getOrElse { err ->
            ExtractionResult(null, 0, 0, 0, 0, false, "Exception: ${err.message}")
        }
        val savedKeys = Mhy1KeyExtractor.loadKeys(context, packageName)
        val activeKeys = extractRes.keys?.also {
            Mhy1KeyExtractor.saveKeys(context, packageName, it)
        } ?: savedKeys

        val check2 = JSONObject()
            .put("auto_extracted", extractRes.keys != null)
            .put("saved_keys_present", savedKeys != null)
            .put("sbox_candidates", extractRes.sboxCandidates)
            .put("shift_row_candidates", extractRes.shiftRowCandidates)
            .put("gf256_exp_candidates", extractRes.gf256ExpCandidates)
            .put("arm64_xrefs", extractRes.xrefCount)
            .put("header_verified", extractRes.headerVerified)
            .put("message", extractRes.message)
        root.put("check_2_mhy1_keys", check2)

        // 3) 2837526243.blk mhy1 + Kraken decode + schema-agnostic NapAssetBundleIndexAsset entry count
        val check3 = JSONObject()
        if (svc != null && activeKeys != null && statJson?.optBoolean("exists", false) == true) {
            val blkBytes = ShizukuBlkClient.readFileChunked(svc, indexPath, maxBytes = 64L * 1024 * 1024)
            if (blkBytes != null) {
                val decrypted = XxmiBlkBridge.nativeMhy1DecryptFrame(
                    blkBytes,
                    activeKeys.shiftRow,
                    activeKeys.key,
                    activeKeys.mul,
                    activeKeys.sbox,
                    activeKeys.streamKey,
                )
                val probeSource = decrypted ?: blkBytes
                val probeJson = JSONObject(XxmiBlkBridge.nativeProbeBundleIndex(probeSource))
                check3.put("blk_bytes", blkBytes.size)
                    .put("mhy1_decrypted", decrypted != null)
                    .put("bundle_index_probe", probeJson)
            } else {
                check3.put("error", "Failed to read $indexPath")
            }
        } else {
            check3.put("skipped", true)
                .put("reason", "Requires Shizuku connection, $indexPath, and mhy1 keys")
        }
        root.put("check_3_bundle_index", check3)

        // 4) Offline literal-Oodle round-trip check (<= 256 KiB per frame)
        val testPayloadSize = 300 * 1024 + 77 // > 256 KiB -> tests multi-frame chunking
        val testRaw = ByteArray(testPayloadSize) { i -> ((i * 37 + (i ushr 7)) and 0xFF).toByte() }
        val rawXxh64 = XxmiBlkBridge.nativeXxh64(testRaw, 0L)
        val literalFramed = XxmiBlkBridge.nativeOodleWriteLiteralFrames(testRaw)
        val decoded = literalFramed?.let { XxmiBlkBridge.nativeOodleDecode(it, testPayloadSize) }
        val decodedXxh64 = decoded?.let { XxmiBlkBridge.nativeXxh64(it, 0L) } ?: 0L
        val roundTripOk = decoded != null && decoded.size == testRaw.size && rawXxh64 == decodedXxh64

        val check4 = JSONObject()
            .put("raw_bytes", testPayloadSize)
            .put("literal_framed_bytes", literalFramed?.size ?: -1)
            .put("max_chunk_bytes", 262144)
            .put("decoded_bytes", decoded?.size ?: -1)
            .put("xxh64_match", rawXxh64 == decodedXxh64)
            .put("pass", roundTripOk)
        root.put("check_4_oodle_literal_roundtrip", check4)

        // 5) Stock backup status & res_version_persist snapshot
        val guardStatus = StockBlkGuard.inspectGuardState(context, svc, packageName)
        val check5 = JSONObject()
            .put("state", guardStatus.state.name)
            .put("has_backup", guardStatus.hasBackup)
            .put("stock_sha256", guardStatus.stockSha256)
            .put("live_sha256", guardStatus.liveSha256)
            .put("custom_4294967281_exists", guardStatus.customBlkExists)
            .put("res_version_persist", guardStatus.resVersionPersist)
            .put("res_version_remote", guardStatus.resVersionRemote)
            .put("message", guardStatus.message)
        root.put("check_5_stock_guard", check5)

        val summary = "Diag: Shizuku=${if (svc != null) "uid=$svcUid" else "off"} | " +
            "Keys=${activeKeys != null} | OodleRT=${if (roundTripOk) "PASS" else "FAIL"} | " +
            "Guard=${guardStatus.state.name}"

        val text = buildString {
            appendLine("=== XXMI-Droid Block Engine Diagnostic Report (${BuildConfig.VERSION_NAME}) ===")
            appendLine("timestamp: $timestamp")
            appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("package: $packageName")
            appendLine()
            appendLine(root.toString(2))
        }

        return BlockDiagnosticResult(
            summaryLine = summary,
            jsonReport = root,
            textReport = text,
        )
    }
}
