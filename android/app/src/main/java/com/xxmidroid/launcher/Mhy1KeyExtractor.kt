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
import kotlin.math.abs

data class Mhy1KeySet(
    val shiftRow: ByteArray,
    val key: ByteArray,
    val mul: ByteArray,
    val sbox: ByteArray,
    val streamKey: ByteArray,
    val source: String = "elf_auto",
    val verifiedBlk: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", 2)
        .put("source", source)
        .put("verified_blk", verifiedBlk)
        .put("shift_row_hex", shiftRow.toHex())
        .put("key_hex", key.toHex())
        .put("mul_hex", mul.toHex())
        .put("sbox_hex", sbox.toHex())
        .put("stream_key_hex", streamKey.toHex())

    companion object {
        fun fromJson(json: JSONObject): Mhy1KeySet? {
            val shiftRow = parseBytes(json.opt("shift_row_hex") ?: json.opt("shift_row"), 48) ?: return null
            val key = parseBytes(json.opt("key_hex") ?: json.opt("key"), 8) ?: return null
            val mul = parseBytes(json.opt("mul_hex") ?: json.opt("mul"), 8) ?: return null
            val sbox = parseBytes(json.opt("sbox_hex") ?: json.opt("sbox"), 1024) ?: return null
            val streamKey = parseBytes(json.opt("stream_key_hex") ?: json.opt("stream_key"), 256) ?: return null
            return Mhy1KeySet(
                shiftRow = shiftRow,
                key = key,
                mul = mul,
                sbox = sbox,
                streamKey = streamKey,
                source = json.optString("source", "manual_import"),
                verifiedBlk = json.optBoolean("verified_blk", false),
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
    private const val TABLE_BLOCK_SIZE = 1584
    private const val ADRP_WINDOW_BYTES = 128L

    private val AES_RCON_8 = byteArrayOf(
        0x01.toByte(), 0x02.toByte(), 0x04.toByte(), 0x08.toByte(),
        0x10.toByte(), 0x20.toByte(), 0x40.toByte(), 0x80.toByte(),
    )
    private val MHYNEWEC_MAGIC = "mhynewec".toByteArray(Charsets.US_ASCII)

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
            ?: error("Invalid mhy1_keys.json (expected shift_row_hex[48], key_hex[8], mul_hex[8], sbox_hex[1024], stream_key_hex[256])")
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

    private data class RodataTableBlock(
        val offset: Int,
        val expVa: Long,
        val logVa: Long,
        val sboxVa: Long,
        val srVa: Long,
        val sbox: ByteArray,
        val shiftRow: ByteArray,
    )

    private data class SboxXref(
        val pc: Long,
        val block: RodataTableBlock,
    )

    private data class Arm64Xref(
        val pc: Long,
        val target: Long,
        val isAdd: Boolean,
    )

    private fun generateGf256Tables(): Pair<ByteArray, ByteArray> {
        val exp = ByteArray(256)
        val log = ByteArray(256)
        var x = 1
        for (i in 0 until 255) {
            exp[i] = x.toByte()
            log[x] = i.toByte()
            val x2 = (x shl 1) xor (if ((x and 0x80) != 0) 0x11B else 0)
            x = (x2 xor x) and 0xFF
        }
        return exp to log
    }

    private fun is256Bijection(buf: ByteArray, offset: Int, seen: IntArray, stamp: Int): Boolean {
        for (j in 0 until 256) {
            val b = buf[offset + j].toInt() and 0xFF
            if (seen[b] == stamp) return false
            seen[b] = stamp
        }
        return true
    }

    private fun is16Permutation(buf: ByteArray, offset: Int): Boolean {
        var mask = 0
        for (j in 0 until 16) {
            val b = buf[offset + j].toInt() and 0xFF
            if (b >= 16 || (mask and (1 shl b)) != 0) return false
            mask = mask or (1 shl b)
        }
        return mask == 0xFFFF
    }

    private fun findContiguousRodataBlocks(
        rodata: ByteArray,
        rva: Long,
        exp: ByteArray,
        log: ByteArray,
    ): Pair<Int, List<RodataTableBlock>> {
        val blocks = mutableListOf<RodataTableBlock>()
        var expMatches = 0
        val seen = IntArray(256)
        var stamp = 1

        var p = 0
        val limit = rodata.size - TABLE_BLOCK_SIZE
        while (p <= limit) {
            if (rodata[p] == exp[0] &&
                rodata[p + 1] == exp[1] &&
                rodata[p + 2] == exp[2] &&
                rodata[p + 3] == exp[3]
            ) {
                var expOk = true
                for (i in 4 until 255) {
                    if (rodata[p + i] != exp[i]) {
                        expOk = false
                        break
                    }
                }
                if (expOk) {
                    expMatches++
                    var logOk = true
                    for (i in 1 until 256) {
                        if (rodata[p + 256 + i] != log[i]) {
                            logOk = false
                            break
                        }
                    }
                    if (logOk) {
                        var sboxOk = true
                        for (k in 0 until 4) {
                            if (!is256Bijection(rodata, p + 512 + k * 256, seen, stamp++)) {
                                sboxOk = false
                                break
                            }
                        }
                        if (sboxOk) {
                            var srOk = true
                            for (r in 0 until 3) {
                                if (!is16Permutation(rodata, p + 1536 + r * 16)) {
                                    srOk = false
                                    break
                                }
                            }
                            if (srOk) {
                                blocks.add(
                                    RodataTableBlock(
                                        offset = p,
                                        expVa = rva + p,
                                        logVa = rva + p + 256L,
                                        sboxVa = rva + p + 512L,
                                        srVa = rva + p + 1536L,
                                        sbox = rodata.copyOfRange(p + 512, p + 1536),
                                        shiftRow = rodata.copyOfRange(p + 1536, p + 1584),
                                    ),
                                )
                                p += TABLE_BLOCK_SIZE
                                continue
                            }
                        }
                    }
                }
            }
            p++
        }
        return expMatches to blocks
    }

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

            val rodataLen = rodataSec.size.coerceAtMost(64L * 1024 * 1024).toInt()
            val rodata = ByteArray(rodataLen)
            raf.seek(rodataSec.offset)
            raf.readFully(rodata)

            val (exp, log) = generateGf256Tables()
            val rva = rodataSec.addr
            val (expMatches, blocks) = findContiguousRodataBlocks(rodata, rva, exp, log)

            if (blocks.isEmpty()) {
                return ExtractionResult(
                    keys = null,
                    sboxCandidates = 0,
                    shiftRowCandidates = 0,
                    gf256ExpCandidates = expMatches,
                    xrefCount = 0,
                    headerVerified = false,
                    message = "No contiguous 1584B mhy1 .rodata block found (exp_matches=$expMatches)",
                )
            }

            // Pass 1: Filter ADRP target pages strictly to {sbox_va & ~4095} and collect exact xrefs to sbox_va
            val sboxXrefs = pass1FindSboxXrefs(raf, textSec, blocks)
            if (sboxXrefs.isEmpty()) {
                return ExtractionResult(
                    keys = null,
                    sboxCandidates = blocks.size,
                    shiftRowCandidates = blocks.size,
                    gf256ExpCandidates = expMatches,
                    xrefCount = 0,
                    headerVerified = false,
                    message = "Found ${blocks.size} 1584B .rodata block(s) but 0 ARM64 .text xrefs to sbox_va",
                )
            }

            val roStart = rva
            val roEnd = rva + rodataLen
            val hasLiveMhy1 = headerSample != null && headerSample.size >= 28 &&
                headerSample[0] == 'm'.code.toByte() &&
                headerSample[1] == 'h'.code.toByte() &&
                headerSample[2] == 'y'.code.toByte() &&
                headerSample[3] == '1'.code.toByte()

            var unverifiedCandidate: Mhy1KeySet? = null
            var totalClusterXrefs = 0

            // Pass 2: Resolve key/mul in [pc - 256 .. pc + 256] and RCON/stream_key in [pc .. pc + 12288]
            for (xref in sboxXrefs) {
                val block = xref.block
                val skipSet = setOf(block.expVa, block.logVa, block.sboxVa, block.srVa)

                val nearXrefs = scanTextWindowXrefs(
                    raf = raf,
                    textSec = textSec,
                    windowStartPc = xref.pc - 256L,
                    windowEndPc = xref.pc + 256L,
                    roStart = roStart,
                    roEnd = roEnd,
                )
                totalClusterXrefs += nearXrefs.size

                val extraAddrs = nearXrefs
                    .map { it.target }
                    .filter { it !in skipSet && (it - roStart).toInt() + 8 <= rodata.size }
                    .distinct()

                if (extraAddrs.size < 2) continue

                val forwardXrefs = scanTextWindowXrefs(
                    raf = raf,
                    textSec = textSec,
                    windowStartPc = xref.pc,
                    windowEndPc = xref.pc + 12288L,
                    roStart = roStart,
                    roEnd = roEnd,
                )
                totalClusterXrefs += forwardXrefs.size

                var rconPc = -1L
                val streamCandidates = mutableListOf<Pair<Long, Long>>() // (pc, target)
                for (fx in forwardXrefs) {
                    val off = (fx.target - roStart).toInt()
                    if (rconPc == -1L && off >= 0 && off + 8 <= rodata.size && matchesBytes(rodata, off, AES_RCON_8)) {
                        rconPc = fx.pc
                    }
                    if (fx.isAdd && off >= 0 && off + 256 <= rodata.size) {
                        if (countDistinctBytes(rodata, off, 256) >= 120) {
                            streamCandidates.add(fx.pc to fx.target)
                        }
                    }
                }

                val streamTarget = if (streamCandidates.isNotEmpty()) {
                    if (rconPc != -1L) {
                        streamCandidates.minByOrNull { abs(it.first - rconPc) }!!.second
                    } else {
                        streamCandidates.first().second
                    }
                } else {
                    continue
                }
                val streamOff = (streamTarget - roStart).toInt()
                val streamKeyBytes = rodata.copyOfRange(streamOff, streamOff + 256)

                if (hasLiveMhy1) {
                    val blkChunk = headerSample!!.copyOfRange(12, 28)
                    val extraSlices = extraAddrs.map { va ->
                        val off = (va - roStart).toInt()
                        rodata.copyOfRange(off, off + 8)
                    }
                    for (i in extraSlices.indices) {
                        for (j in extraSlices.indices) {
                            if (i == j) continue
                            val candKey = extraSlices[i]
                            val candMul = extraSlices[j]
                            if (verifyMhynewecChunk(blkChunk, block.shiftRow, candKey, candMul, block.sbox, exp, log)) {
                                val verified = Mhy1KeySet(
                                    shiftRow = block.shiftRow,
                                    key = candKey,
                                    mul = candMul,
                                    sbox = block.sbox,
                                    streamKey = streamKeyBytes,
                                    source = "elf_auto",
                                    verifiedBlk = true,
                                )
                                return ExtractionResult(
                                    keys = verified,
                                    sboxCandidates = blocks.size,
                                    shiftRowCandidates = blocks.size,
                                    gf256ExpCandidates = expMatches,
                                    xrefCount = sboxXrefs.size + totalClusterXrefs,
                                    headerVerified = true,
                                    message = "Extracted & verified mhy1 keys (mhynewec match)",
                                )
                            }
                        }
                    }
                } else if (unverifiedCandidate == null) {
                    val kOff = (extraAddrs[0] - roStart).toInt()
                    val mOff = (extraAddrs[1] - roStart).toInt()
                    unverifiedCandidate = Mhy1KeySet(
                        shiftRow = block.shiftRow,
                        key = rodata.copyOfRange(kOff, kOff + 8),
                        mul = rodata.copyOfRange(mOff, mOff + 8),
                        sbox = block.sbox,
                        streamKey = streamKeyBytes,
                        source = "elf_auto",
                        verifiedBlk = false,
                    )
                }
            }

            return if (unverifiedCandidate != null && !hasLiveMhy1) {
                ExtractionResult(
                    keys = unverifiedCandidate,
                    sboxCandidates = blocks.size,
                    shiftRowCandidates = blocks.size,
                    gf256ExpCandidates = expMatches,
                    xrefCount = sboxXrefs.size + totalClusterXrefs,
                    headerVerified = false,
                    message = "Extracted candidate mhy1 keys (no live .blk header provided)",
                )
            } else {
                ExtractionResult(
                    keys = null,
                    sboxCandidates = blocks.size,
                    shiftRowCandidates = blocks.size,
                    gf256ExpCandidates = expMatches,
                    xrefCount = sboxXrefs.size + totalClusterXrefs,
                    headerVerified = false,
                    message = "Found ${blocks.size} block(s), ${sboxXrefs.size} sbox xref(s), but no pair decoded mhynewec",
                )
            }
        }
    }

    private fun pass1FindSboxXrefs(
        raf: RandomAccessFile,
        textSec: ElfSection,
        blocks: List<RodataTableBlock>,
    ): List<SboxXref> {
        val targetPages = blocks.map { it.sboxVa and -0x1000L }.toSet()
        val sboxByVa = blocks.associateBy { it.sboxVa }
        val result = mutableListOf<SboxXref>()

        val buf = ByteArray(256 * 1024)
        val pendingPage = LongArray(32) { -1L }
        val pendingPc = LongArray(32) { -1L }

        var offset = 0L
        while (offset < textSec.size) {
            val chunk = minOf(buf.size.toLong(), textSec.size - offset).toInt() and 0xFFFFFFFC.toInt()
            if (chunk <= 0) break
            raf.seek(textSec.offset + offset)
            raf.readFully(buf, 0, chunk)
            val bb = ByteBuffer.wrap(buf, 0, chunk).order(ByteOrder.LITTLE_ENDIAN)

            for (pos in 0 until chunk step 4) {
                val insn = bb.getInt(pos)
                val pc = textSec.addr + offset + pos
                if ((insn.toLong() and 0x9F000000L) == 0x90000000L) {
                    val rd = insn and 0x1F
                    val immlo = (insn ushr 29) and 0x3
                    val immhi = (insn ushr 5) and 0x7FFFF
                    var imm21 = ((immhi shl 2) or immlo).toLong()
                    if ((imm21 and 0x100000L) != 0L) imm21 = imm21 or -0x200000L
                    val page = (pc and -0x1000L) + (imm21 shl 12)
                    if (page in targetPages) {
                        pendingPage[rd] = page
                        pendingPc[rd] = pc
                    } else {
                        pendingPage[rd] = -1L
                    }
                } else {
                    val decoded = decodeAddOrLdr(insn)
                    if (decoded != null) {
                        val (_, rn, immOff, clearsRd) = decoded
                        if (pendingPage[rn] != -1L && (pc - pendingPc[rn]) in 0L..ADRP_WINDOW_BYTES) {
                            val target = pendingPage[rn] + immOff
                            val block = sboxByVa[target]
                            if (block != null) {
                                result.add(SboxXref(pc, block))
                            }
                        }
                        if (clearsRd) {
                            val rd = insn and 0x1F
                            if (rd != 31) pendingPage[rd] = -1L
                        }
                    }
                }
            }
            offset += chunk
        }
        return result
    }

    private fun scanTextWindowXrefs(
        raf: RandomAccessFile,
        textSec: ElfSection,
        windowStartPc: Long,
        windowEndPc: Long,
        roStart: Long,
        roEnd: Long,
    ): List<Arm64Xref> {
        val textEnd = textSec.addr + textSec.size
        val readStartPc = maxOf(textSec.addr, windowStartPc - ADRP_WINDOW_BYTES) and -4L
        val readEndPc = minOf(textEnd, windowEndPc + 4L) and -4L
        if (readEndPc <= readStartPc) return emptyList()

        val byteLen = (readEndPc - readStartPc).toInt()
        val buf = ByteArray(byteLen)
        raf.seek(textSec.offset + (readStartPc - textSec.addr))
        raf.readFully(buf)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        val pendingPage = LongArray(32) { -1L }
        val pendingPc = LongArray(32) { -1L }
        val out = mutableListOf<Arm64Xref>()

        for (pos in 0 until byteLen step 4) {
            val insn = bb.getInt(pos)
            val pc = readStartPc + pos
            if ((insn.toLong() and 0x9F000000L) == 0x90000000L) {
                val rd = insn and 0x1F
                val immlo = (insn ushr 29) and 0x3
                val immhi = (insn ushr 5) and 0x7FFFF
                var imm21 = ((immhi shl 2) or immlo).toLong()
                if ((imm21 and 0x100000L) != 0L) imm21 = imm21 or -0x200000L
                val page = (pc and -0x1000L) + (imm21 shl 12)
                pendingPage[rd] = page
                pendingPc[rd] = pc
            } else {
                val decoded = decodeAddOrLdr(insn)
                if (decoded != null) {
                    val (isAdd, rn, immOff, clearsRd) = decoded
                    if (pc in windowStartPc..windowEndPc &&
                        pendingPage[rn] != -1L &&
                        (pc - pendingPc[rn]) in 0L..ADRP_WINDOW_BYTES
                    ) {
                        val target = pendingPage[rn] + immOff
                        if (target in roStart until roEnd) {
                            out.add(Arm64Xref(pc, target, isAdd))
                        }
                    }
                    if (clearsRd) {
                        val rd = insn and 0x1F
                        if (rd != 31) pendingPage[rd] = -1L
                    }
                }
            }
        }
        return out
    }

    private data class AddLdrDecode(
        val isAdd: Boolean,
        val rn: Int,
        val immOff: Long,
        val clearsGpRd: Boolean,
    )

    private fun decodeAddOrLdr(insn: Int): AddLdrDecode? {
        val op = insn.toLong() and 0xFFC00000L
        val rn = (insn ushr 5) and 0x1F
        val imm12 = ((insn ushr 10) and 0xFFF).toLong()
        return when (op) {
            0x91000000L -> AddLdrDecode(isAdd = true, rn = rn, immOff = imm12, clearsGpRd = true)       // ADD Xd, Xn, #imm12
            0x3DC00000L -> AddLdrDecode(isAdd = false, rn = rn, immOff = imm12 shl 4, clearsGpRd = false) // LDR Qt, [Xn, #imm12*16]
            0xF9400000L -> AddLdrDecode(isAdd = false, rn = rn, immOff = imm12 shl 3, clearsGpRd = true)  // LDR Xt, [Xn, #imm12*8]
            0xFD400000L -> AddLdrDecode(isAdd = false, rn = rn, immOff = imm12 shl 3, clearsGpRd = false) // LDR Dt, [Xn, #imm12*8]
            0xB9400000L -> AddLdrDecode(isAdd = false, rn = rn, immOff = imm12 shl 2, clearsGpRd = true)  // LDR Wt, [Xn, #imm12*4]
            else -> null
        }
    }

    private fun matchesBytes(buf: ByteArray, offset: Int, pattern: ByteArray): Boolean {
        for (i in pattern.indices) {
            if (buf[offset + i] != pattern[i]) return false
        }
        return true
    }

    private fun countDistinctBytes(buf: ByteArray, offset: Int, length: Int): Int {
        val seen = BooleanArray(256)
        var count = 0
        for (i in 0 until length) {
            val b = buf[offset + i].toInt() and 0xFF
            if (!seen[b]) {
                seen[b] = true
                count++
            }
        }
        return count
    }

    private fun gfMul(a: Int, b: Int, exp: ByteArray, log: ByteArray): Int {
        if (a == 0 || b == 0) return 0
        val la = log[a and 0xFF].toInt() and 0xFF
        val lb = log[b and 0xFF].toInt() and 0xFF
        return exp[(la + lb) % 255].toInt() and 0xFF
    }

    private fun verifyMhynewecChunk(
        encryptedChunk: ByteArray,
        shiftRow: ByteArray,
        key: ByteArray,
        mul: ByteArray,
        sbox: ByteArray,
        exp: ByteArray,
        log: ByteArray,
    ): Boolean {
        val block = encryptedChunk.copyOf()
        val tmp = ByteArray(16)
        for (row in 2 downTo 0) {
            val srOff = row * 16
            for (j in 0 until 16) {
                val x = block[shiftRow[srOff + j].toInt() and 0xFF].toInt() and 0xFF
                val s = sbox[(j and 3) * 256 + x].toInt() and 0xFF
                val m = mul[j and 7].toInt() and 0xFF
                val kv = key[j and 7].toInt() and 0xFF
                tmp[j] = (gfMul(s, m, exp, log) xor kv).toByte()
            }
            System.arraycopy(tmp, 0, block, 0, 16)
        }
        return matchesBytes(block, 0, MHYNEWEC_MAGIC)
    }
}
