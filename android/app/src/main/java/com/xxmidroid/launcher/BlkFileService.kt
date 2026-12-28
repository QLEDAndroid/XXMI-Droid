package com.xxmidroid.launcher

import android.os.Process
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.min
import kotlin.system.exitProcess

class BlkFileService : IBlkFileService.Stub() {

    override fun readBlockSlice(path: String, offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0 || length > MAX_SLICE_BYTES) return null
        var fd: FileDescriptor? = null
        return try {
            fd = Os.open(path, OsConstants.O_RDONLY, 0)
            val buf = ByteArray(length)
            var totalRead = 0
            while (totalRead < length) {
                val n = Os.pread(fd, buf, totalRead, length - totalRead, offset + totalRead)
                if (n <= 0) break
                totalRead += n
            }
            if (totalRead == length) buf else buf.copyOf(totalRead)
        } catch (_: Throwable) {
            null
        } finally {
            if (fd != null) {
                runCatching { Os.close(fd) }
            }
        }
    }

    override fun statFile(path: String): String {
        return runCatching {
            val f = File(path)
            if (!f.exists()) {
                return JSONObject().put("exists", false).put("path", path).toString()
            }
            val st = Os.stat(path)
            JSONObject()
                .put("exists", true)
                .put("path", path)
                .put("size", st.st_size)
                .put("mtime", st.st_mtime)
                .put("is_file", OsConstants.S_ISREG(st.st_mode))
                .put("readable", f.canRead())
                .put("writable", f.canWrite())
                .toString()
        }.getOrElse { err ->
            JSONObject()
                .put("exists", false)
                .put("path", path)
                .put("error", err.message ?: "stat_failed")
                .toString()
        }
    }

    override fun sha256File(path: String): String? {
        return computeSha256(File(path))
    }

    override fun writeFileAtomic(targetPath: String, stagedPath: String, expectedSha256: String): String {
        val stagedFile = File(stagedPath)
        if (!stagedFile.exists() || !stagedFile.isFile) {
            return "ERR:staged_missing"
        }
        val stagedHash = computeSha256(stagedFile) ?: return "ERR:staged_hash_failed"
        if (!stagedHash.equals(expectedSha256, ignoreCase = true)) {
            return "ERR:staged_sha256_mismatch:actual=$stagedHash"
        }

        val targetFile = File(targetPath)
        val parent = targetFile.parentFile ?: return "ERR:invalid_target_parent"
        if (!parent.exists() && !parent.mkdirs()) {
            return "ERR:mkdir_failed"
        }

        val tmpFile = File(parent, "${targetFile.name}.xxmi_tmp")
        return try {
            FileInputStream(stagedFile).use { input ->
                FileOutputStream(tmpFile, false).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            Os.rename(tmpFile.absolutePath, targetFile.absolutePath)
            val readbackHash = computeSha256(targetFile) ?: return "ERR:readback_hash_failed"
            if (!readbackHash.equals(expectedSha256, ignoreCase = true)) {
                return "ERR:readback_sha256_mismatch:actual=$readbackHash"
            }
            "OK:$readbackHash"
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            "ERR:${t.message ?: "write_atomic_failed"}"
        }
    }

    override fun deleteFile(path: String): Boolean {
        return runCatching {
            val f = File(path)
            !f.exists() || f.delete()
        }.getOrDefault(false)
    }

    override fun getUid(): Int = Process.myUid()

    override fun destroy() {
        exitProcess(0)
    }

    private fun computeSha256(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    companion object {
        private const val MAX_SLICE_BYTES = 512 * 1024
    }
}
