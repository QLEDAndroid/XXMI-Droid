package com.xxmidroid.launcher

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

data class Mhy1KeySet(
    val shiftRow: ByteArray,
    val key: ByteArray,
    val mul: ByteArray,
    val sbox: ByteArray,
    val streamKey: ByteArray,
    val source: String = "elf_auto",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("source", source)
        .put("shift_row", shiftRow.toHex())
        .put("key", key.toHex())
        .put("mul", mul.toHex())
        .put("sbox", sbox.toHex())
        .put("stream_key", streamKey.toHex())

    companion object {
        fun fromJson(json: JSONObject): Mhy1KeySet? {
            val shiftRow = parseBytes(json.opt("shift_row"), 16) ?: return null
            val key = parseBytes(json.opt("key"), 16) ?: return null
            val mul = parseBytes(json.opt("mul"), 16) ?: return null
            val sbox = parseBytes(json.opt("sbox"), 256) ?: return null
            val streamKey = parseBytes(json.opt("stream_key"), 16) ?: return null
            return Mhy1KeySet(
                shiftRow = shiftRow,
                key = key,
                mul = mul,
                sbox = sbox,
                streamKey = streamKey,
                source = json.optString("source", "manual_import"),
            )
        }

        private fun parseBytes(raw: Any?, expectedLen: Int): ByteArray? {
            return when (raw) {
                is String -> {
                    val clean = raw.trim().removePrefix("0x").replace(" ", "")
                    if (clean.length < expectedLen * 2 || clean.length % 2 != 0) return null
                    ByteArray(expectedLen) { i ->
                        clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                    }
                }
                is JSONArray -> {
                    if (raw.length() < expectedLen) return null
                    ByteArray(expectedLen) { i -> raw.getInt(i).toByte() }
                }
                else -> null
            }
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}

data class ExtractionResult(
    val keys: Mhy1KeySet?,
    val sboxCandidates: Int,
    val shiftRowCandidates: Int,
    val gf256ExpCandidates: Int,
    val xrefCount: Int,
    val headerVerified: Boolean,
    val message: String,
)

object Mhy1KeyExtractor {
    private const val KEYS_FILENAME = "mhy1_keys.json"
    private const val EM_AARCH64 = 183

    fun keysFile(context: Context, packageName: String): File =
        File(ModStorage.gameDir(context, packageName), KEYS_FILENAME)

    fun loadKeys(context: Context, packageName: String): Mhy1KeySet? {
        val file = keysFile(context, packageName)
        if (!file.exists()) return null
        return runCatching { Mhy1KeySet.fromJson(JSONObject(file.readText())) }.getOrNull()
    }

    fun saveKeys(context: Context, packageName: String, keys: Mhy1KeySet) {
        val file = keysFile(context, packageName)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "$KEYS_FILENAME.tmp")
        tmp.writeText(keys.toJson().toString(2))
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    fun importKeysJson(context: Context, packageName: String, jsonText: String): Mhy1KeySet {
        val parsed = Mhy1KeySet.fromJson(JSONObject(jsonText))
            ?: error("Invalid mhy1_keys.json (expected shift_row[16], key[16], mul[16], sbox[256], stream_key[16])")
        val withSource = parsed.copy(source = "manual_import")
        saveKeys(context, packageName, withSource)
        return withSource
    }

    fun extractFromInstalledGame(
        context: Context,
        packageName: String,
        headerSample: ByteArray? = null,
    ): ExtractionResult {
        val appInfo = context.packageManager.getApplicationInfo(
            packageName,
            PackageManager.ApplicationInfoFlags.of(0),
        )

        val directLib = appInfo.nativeLibraryDir?.let { File(it, "libunity.so") }
        if (directLib != null && directLib.exists() && directLib.canRead()) {
            return extractFromElf(directLib, headerSample)
        }

        val apkPaths = buildList {
            appInfo.sourceDir?.let { add(it) }
            appInfo.splitSourceDirs?.forEach { add(it) }
        }
        val tmpLib = File(context.cacheDir, "tmp_libunity_${packageName}.so")
        try {
            var extracted = false
            for (apkPath in apkPaths) {
                val apkFile = File(apkPath)
                if (!apkFile.exists() || !apkFile.canRead()) continue
                ZipFile(apkFile).use { zip ->
                    val entry = zip.getEntry("lib/arm64-v8a/libunity.so")
                        ?: zip.entries().asSequence().firstOrNull {
                            it.name.endsWith("/libunity.so") && it.name.contains("arm64")
                        }
                    if (entry != null) {
                        zip.getInputStream(entry).use { input ->
                            FileOutputStream(tmpLib).use { output ->
                                input.copyTo(output, bufferSize = 64 * 1024)
                            }
                        }
                        extracted = true
                    }
                }
                if (extracted) break
            }
            if (!extracted) {
                return ExtractionResult(
                    keys = null,
                    sboxCandidates = 0,
                    shiftRowCandidates = 0,
                    gf256ExpCandidates = 0,
                    xrefCount = 0,
                    headerVerified = false,
                    message = "libunity.so not found in ${apkPaths.size} APK(s)",
                )
            }
            return extractFromElf(tmpLib, headerSample)
        } finally {
            runCatching { tmpLib.delete() }
        }
    }

    private data class ElfSection(
        val name: String,
        val addr: Long,
        val offset: Long,
        val size: Long,
    )

    fun extractFromElf(elfFile: File, headerSample: ByteArray? = null): ExtractionResult {
        RandomAccessFile(elfFile, "r").use { raf ->
            val hdr = ByteArray(64)
            raf.readFully(hdr)
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            if (hdr[0] != 0x7F.toByte() || hdr[1] != 'E'.code.toByte() ||
                hdr[2] != 'L'.code.toByte() || hdr[3] != 'F'.code.toByte()
            ) {
                return ExtractionResult(null, 0, 0, 0, 0, false, "Not an ELF binary")
            }
            if (hdr[4].toInt() != 2 || hdr[5].toInt() != 1) {
                return ExtractionResult(null, 0, 0, 0, 0, false, "Not 64-bit little-endian ELF")
            }
            val machine = bb.getShort(18).toInt() and 0xFFFF
            if (machine != EM_AARCH64) {
                return ExtractionResult(null, 0, 0, 0, 0, false, "Unsupported ELF machine=$machine (expected AArch64)")
            }

            val shoff = bb.getLong(40)
            val shentsize = bb.getShort(58).toInt() and 0xFFFF
            val shnum = bb.getShort(60).toInt() and 0xFFFF
            val shstrndx = bb.getShort(62).toInt() and 0xFFFF
            if (shoff <= 0 || shnum <= 0 || shentsize < 64 || shstrndx >= shnum) {
                return ExtractionResult(null, 0, 0, 0, 0, false, "Invalid ELF section table")
            }

            fun readSectionHeader(idx: Int): ByteBuffer {
                val buf = ByteArray(shentsize)
                raf.seek(shoff + idx.toLong() * shentsize)
                raf.readFully(buf)
                return ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
            }

            val strHdr = readSectionHeader(shstrndx)
            val strOff = strHdr.getLong(24)
            val strSize = strHdr.getLong(32).toInt().coerceAtMost(1024 * 1024)
            val shstrtab = ByteArray(strSize)
            raf.seek(strOff)
            raf.readFully(shstrtab)

            fun readCString(offset: Int): String {
                if (offset < 0 || offset >= shstrtab.size) return ""
                var end = offset
                while (end < shstrtab.size && shstrtab[end] != 0.toByte()) end++
                return String(shstrtab, offset, end - offset, Charsets.US_ASCII)
            }

            var rodataSec: ElfSection? = null
            var textSec: ElfSection? = null
            for (i in 0 until shnum) {
                val sh = readSectionHeader(i)
                val name = readCString(sh.getInt(0))
                val addr = sh.getLong(16)
                val offset = sh.getLong(24)
                val size = sh.getLong(32)
                if (name == ".rodata") rodataSec = ElfSection(name, addr, offset, size)
                if (name == ".text") textSec = ElfSection(name, addr, offset, size)
            }

            if (rodataSec == null || textSec == null) {
                return ExtractionResult(null, 0, 0, 0, 0, false, "Missing .rodata or .text section")
            }

            // Bounded read for safety on mobile RAM
            val rodataLen = rodataSec.size.coerceAtMost(48L * 1024 * 1024).toInt()
            val rodata = ByteArray(rodataLen)
            raf.seek(rodataSec.offset)
            raf.readFully(rodata)

            val sboxOffsets = findSboxOffsets(rodata)
            val shiftOffsets = findShiftRowOffsets(rodata)
            val gfExpOffsets = findGf256ExpOffsets(rodata)

            if (sboxOffsets.isEmpty() || shiftOffsets.isEmpty()) {
                return ExtractionResult(
                    keys = null,
                    sboxCandidates = sboxOffsets.size,
                    shiftRowCandidates = shiftOffsets.size,
                    gf256ExpCandidates = gfExpOffsets.size,
                    xrefCount = 0,
                    headerVerified = false,
                    message = "No mhy1 SBOX/SHIFT_ROW invariants found (sbox=${sboxOffsets.size}, shift=${shiftOffsets.size})",
                )
            }

            // Scan .text for ADRP+ADD / ADRP+LDR xrefs targeting .rodata
            val roStart = rodataSec.addr
            val roEnd = rodataSec.addr + rodataLen
            val xrefsByBucket = scanArm64Xrefs(raf, textSec, roStart, roEnd)
            val totalXrefs = xrefsByBucket.values.sumOf { it.size }

            val sboxVas = sboxOffsets.map { roStart + it }.toSet()
            val shiftVas = shiftOffsets.map { roStart + it }.toSet()

            // Find function buckets referencing both an SBOX and a SHIFT_ROW
            var bestKeys: Mhy1KeySet? = null
            var headerVerified = false

            for ((_, targets) in xrefsByBucket) {
                val sboxVa = targets.firstOrNull { it in sboxVas } ?: continue
                val shiftVa = targets.firstOrNull { it in shiftVas } ?: continue
                val others = targets.filter { it != sboxVa && it != shiftVa }.distinct()
                if (others.size < 3) continue

                val sboxOff = (sboxVa - roStart).toInt()
                val shiftOff = (shiftVa - roStart).toInt()
                val sboxBytes = rodata.copyOfRange(sboxOff, sboxOff + 256)
                val shiftBytes = rodata.copyOfRange(shiftOff, shiftOff + 16)

                // Test permutations of 3 other 16-byte tables (key, mul, stream_key)
                val otherSlices = others.mapNotNull { va ->
                    val o = (va - roStart).toInt()
                    if (o >= 0 && o + 16 <= rodata.size) rodata.copyOfRange(o, o + 16) else null
                }
                if (otherSlices.size < 3) continue

                val candidate = Mhy1KeySet(
                    shiftRow = shiftBytes,
                    key = otherSlices[0],
                    mul = otherSlices[1],
                    sbox = sboxBytes,
                    streamKey = otherSlices[2],
                    source = "elf_auto",
                )

                if (headerSample != null && headerSample.size >= 16) {
                    val hasMhy1Magic = headerSample[0] == 'm'.code.toByte() &&
                        headerSample[1] == 'h'.code.toByte() &&
                        headerSample[2] == 'y'.code.toByte() &&
                        headerSample[3] == '1'.code.toByte()
                    if (hasMhy1Magic) {
                        val dec = XxmiBlkBridge.nativeMhy1DecryptFrame(
                            headerSample,
                            candidate.shiftRow,
                            candidate.key,
                            candidate.mul,
                            candidate.sbox,
                            candidate.streamKey,
                        )
                        if (dec != null) {
                            bestKeys = candidate
                            headerVerified = true
                            break
                        }
                    }
                }
                if (bestKeys == null) {
                    bestKeys = candidate
                }
            }

            // Fallback: if xrefs didn't co-locate all 5 in one bucket, return null unless matched
            return if (bestKeys != null) {
                ExtractionResult(
                    keys = bestKeys,
                    sboxCandidates = sboxOffsets.size,
                    shiftRowCandidates = shiftOffsets.size,
                    gf256ExpCandidates = gfExpOffsets.size,
                    xrefCount = totalXrefs,
                    headerVerified = headerVerified,
                    message = if (headerVerified) {
                        "Extracted & verified mhy1 keys via ELF invariants + ARM64 xrefs"
                    } else {
                        "Extracted candidate mhy1 keys via ELF invariants + ARM64 xrefs"
                    },
                )
            } else {
                ExtractionResult(
                    keys = null,
                    sboxCandidates = sboxOffsets.size,
                    shiftRowCandidates = shiftOffsets.size,
                    gf256ExpCandidates = gfExpOffsets.size,
                    xrefCount = totalXrefs,
                    headerVerified = false,
                    message = "Invariants found (sbox=${sboxOffsets.size}, shift=${shiftOffsets.size}) but no co-located xref cluster matched",
                )
            }
        }
    }

    private fun findSboxOffsets(rodata: ByteArray): List<Int> {
        val out = mutableListOf<Int>()
        val seen = IntArray(256)
        var stamp = 1
        var i = 0
        while (i + 256 <= rodata.size) {
            var ok = true
            var fixed = 0
            for (j in 0 until 256) {
                val b = rodata[i + j].toInt() and 0xFF
                if (seen[b] == stamp) {
                    ok = false
                    break
                }
                seen[b] = stamp
                if (b == j) fixed++
            }
            stamp++
            if (ok && fixed <= 16) {
                out.add(i)
                i += 256
            } else {
                i += 4
            }
        }
        return out
    }

    private fun findShiftRowOffsets(rodata: ByteArray): List<Int> {
        val out = mutableListOf<Int>()
        var i = 0
        while (i + 16 <= rodata.size) {
            var mask = 0
            var identity = true
            var ok = true
            for (j in 0 until 16) {
                val b = rodata[i + j].toInt() and 0xFF
                if (b >= 16 || (mask and (1 shl b)) != 0) {
                    ok = false
                    break
                }
                mask = mask or (1 shl b)
                if (b != j) identity = false
            }
            if (ok && mask == 0xFFFF && !identity) {
                out.add(i)
                i += 16
            } else {
                i += 4
            }
        }
        return out
    }

    private fun findGf256ExpOffsets(rodata: ByteArray): List<Int> {
        val out = mutableListOf<Int>()
        val seen = IntArray(256)
        var stamp = 1
        var i = 0
        while (i + 255 <= rodata.size) {
            if ((rodata[i].toInt() and 0xFF) == 1) {
                var ok = true
                for (j in 0 until 255) {
                    val b = rodata[i + j].toInt() and 0xFF
                    if (b == 0 || seen[b] == stamp) {
                        ok = false
                        break
                    }
                    seen[b] = stamp
                }
                stamp++
                if (ok) {
                    out.add(i)
                    i += 256
                    continue
                }
            }
            i += 4
        }
        return out
    }

    private fun scanArm64Xrefs(
        raf: RandomAccessFile,
        textSec: ElfSection,
        roStart: Long,
        roEnd: Long,
    ): Map<Long, List<Long>> {
        val result = linkedMapOf<Long, MutableList<Long>>()
        val textSize = textSec.size.coerceAtMost(64L * 1024 * 1024).toInt()
        val buf = ByteArray(256 * 1024)
        val pendingPage = LongArray(32) { -1L }
        val pendingIdx = IntArray(32) { -1 }

        var offset = 0
        var insnIdx = 0
        while (offset < textSize) {
            val chunk = minOf(buf.size, textSize - offset) and 0xFFFFFFFC.toInt()
            if (chunk <= 0) break
            raf.seek(textSec.offset + offset)
            raf.readFully(buf, 0, chunk)
            val bb = ByteBuffer.wrap(buf, 0, chunk).order(ByteOrder.LITTLE_ENDIAN)

            for (pos in 0 until chunk step 4) {
                val insn = bb.getInt(pos)
                val pc = textSec.addr + offset + pos
                // ADRP Xd, #imm: (insn & 0x9F000000) == 0x90000000
                if ((insn.toLong() and 0x9F000000L) == 0x90000000L) {
                    val rd = insn and 0x1F
                    val immlo = (insn ushr 29) and 0x3
                    val immhi = (insn ushr 5) and 0x7FFFF
                    var imm21 = ((immhi shl 2) or immlo).toLong()
                    if ((imm21 and 0x100000L) != 0L) imm21 = imm21 or -0x200000L
                    val page = (pc and -0x1000L) + (imm21 shl 12)
                    pendingPage[rd] = page
                    pendingIdx[rd] = insnIdx
                } else if ((insn.toLong() and 0xFF800000L) == 0x91000000L) {
                    // ADD Xd, Xn, #imm12 (shift=0)
                    val rn = (insn ushr 5) and 0x1F
                    if (pendingPage[rn] != -1L && insnIdx - pendingIdx[rn] <= 12) {
                        val imm12 = ((insn ushr 10) and 0xFFF).toLong()
                        val target = pendingPage[rn] + imm12
                        if (target in roStart until roEnd) {
                            val bucket = (pc - textSec.addr) / 2048L
                            result.getOrPut(bucket) { mutableListOf() }.add(target)
                        }
                    }
                } else if ((insn.toLong() and 0x3B000000L) == 0x39000000L) {
                    // LDR unsigned offset [Xn, #pimm]
                    val rn = (insn ushr 5) and 0x1F
                    if (pendingPage[rn] != -1L && insnIdx - pendingIdx[rn] <= 12) {
                        val scale = (insn ushr 30) and 0x3
                        val imm12 = ((insn ushr 10) and 0xFFF).toLong()
                        val target = pendingPage[rn] + (imm12 shl scale)
                        if (target in roStart until roEnd) {
                            val bucket = (pc - textSec.addr) / 2048L
                            result.getOrPut(bucket) { mutableListOf() }.add(target)
                        }
                    }
                }
                insnIdx++
            }
            offset += chunk
        }
        return result
    }
}
