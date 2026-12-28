package com.xxmidroid.launcher

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.min

object ShizukuBlkClient {
    private const val CHUNK_BYTES = 256 * 1024

    @Volatile
    private var service: IBlkFileService? = null

    @Volatile
    private var pendingBind: CompletableDeferred<IBlkFileService?>? = null

    private fun buildArgs(): Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, BlkFileService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("blk_svc")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = binder?.let { IBlkFileService.Stub.asInterface(it) }
            service = svc
            pendingBind?.complete(svc)
            pendingBind = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    fun isShizukuAvailable(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasShizukuPermission(): Boolean =
        isShizukuAvailable() &&
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
                .getOrDefault(false)

    fun isConnected(): Boolean = service?.asBinder()?.isBinderAlive == true

    suspend fun getService(timeoutMs: Long = 5000L): IBlkFileService? {
        service?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        if (!hasShizukuPermission()) return null

        val deferred = CompletableDeferred<IBlkFileService?>()
        pendingBind = deferred
        runCatching {
            Shizuku.bindUserService(buildArgs(), connection)
        }.onFailure {
            pendingBind = null
            return null
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    fun unbind() {
        runCatching { Shizuku.unbindUserService(buildArgs(), connection, true) }
        service = null
    }

    fun readFileChunked(svc: IBlkFileService, path: String, maxBytes: Long = Long.MAX_VALUE): ByteArray? {
        val statJson = runCatching { JSONObject(svc.statFile(path)) }.getOrNull() ?: return null
        if (!statJson.optBoolean("exists", false)) return null
        val size = min(statJson.optLong("size", 0L), maxBytes)
        if (size <= 0L) return ByteArray(0)

        val out = ByteArrayOutputStream(size.toInt().coerceAtMost(16 * 1024 * 1024))
        var offset = 0L
        while (offset < size) {
            val toRead = min(CHUNK_BYTES.toLong(), size - offset).toInt()
            val slice = svc.readBlockSlice(path, offset, toRead) ?: return null
            if (slice.isEmpty()) break
            out.write(slice)
            offset += slice.size
        }
        return out.toByteArray()
    }

    fun copyRemoteToLocalFile(svc: IBlkFileService, remotePath: String, localFile: File): Boolean {
        val statJson = runCatching { JSONObject(svc.statFile(remotePath)) }.getOrNull() ?: return false
        if (!statJson.optBoolean("exists", false)) return false
        val size = statJson.optLong("size", 0L)
        if (size <= 0L) return false

        localFile.parentFile?.mkdirs()
        val tmp = File(localFile.parentFile, "${localFile.name}.tmp")
        return runCatching {
            FileOutputStream(tmp, false).use { out ->
                var offset = 0L
                while (offset < size) {
                    val toRead = min(CHUNK_BYTES.toLong(), size - offset).toInt()
                    val slice = svc.readBlockSlice(remotePath, offset, toRead)
                        ?: error("readBlockSlice returned null at offset=$offset")
                    if (slice.isEmpty()) break
                    out.write(slice)
                    offset += slice.size
                }
                out.flush()
            }
            if (!tmp.renameTo(localFile)) {
                tmp.copyTo(localFile, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrElse {
            runCatching { tmp.delete() }
            false
        }
    }

    fun sha256Bytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun sha256File(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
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
}
