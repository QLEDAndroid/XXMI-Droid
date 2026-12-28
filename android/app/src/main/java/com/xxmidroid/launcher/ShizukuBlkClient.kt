package com.xxmidroid.launcher

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.min

sealed class ShizukuServiceState {
    data object Offline : ShizukuServiceState()
    data object PermissionNeeded : ShizukuServiceState()
    data object Binding : ShizukuServiceState()
    data class Connected(val uid: Int) : ShizukuServiceState()
}

object ShizukuBlkClient {
    private const val CHUNK_BYTES = 256 * 1024

    private val bindMutex = Mutex()

    @Volatile
    private var service: IBlkFileService? = null

    @Volatile
    private var pendingBind: CompletableDeferred<IBlkFileService?>? = null

    @Volatile
    private var linkedBinder: IBinder? = null

    @Volatile
    private var deathRecipient: IBinder.DeathRecipient? = null

    private val _state = MutableStateFlow(computeBaseState())
    val state: StateFlow<ShizukuServiceState> = _state.asStateFlow()

    init {
        runCatching {
            Shizuku.addBinderReceivedListenerSticky {
                if (!isConnected()) {
                    _state.value = computeBaseState()
                }
            }
        }
        runCatching {
            Shizuku.addBinderDeadListener {
                clearServiceLocked()
                _state.value = ShizukuServiceState.Offline
            }
        }
    }

    private fun computeBaseState(): ShizukuServiceState {
        if (!isShizukuAvailable()) return ShizukuServiceState.Offline
        if (!hasShizukuPermission()) return ShizukuServiceState.PermissionNeeded
        val svc = service?.takeIf { it.asBinder().isBinderAlive }
        if (svc != null) {
            val uid = runCatching { svc.uid }.getOrDefault(-1)
            if (uid >= 0) return ShizukuServiceState.Connected(uid)
        }
        return ShizukuServiceState.Offline
    }

    fun refreshState() {
        val svc = service?.takeIf { it.asBinder().isBinderAlive }
        if (svc != null) {
            val uid = runCatching { svc.uid }.getOrDefault(-1)
            if (uid >= 0) {
                _state.value = ShizukuServiceState.Connected(uid)
                return
            }
        }
        _state.value = computeBaseState()
    }

    private fun clearServiceLocked() {
        val prevBinder = linkedBinder
        val prevDeath = deathRecipient
        if (prevBinder != null && prevDeath != null) {
            runCatching { prevBinder.unlinkToDeath(prevDeath, 0) }
        }
        linkedBinder = null
        deathRecipient = null
        service = null
    }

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
            clearServiceLocked()
            val svc = binder?.let { IBlkFileService.Stub.asInterface(it) }
            if (binder != null && svc != null) {
                val recipient = IBinder.DeathRecipient {
                    clearServiceLocked()
                    pendingBind?.complete(null)
                    pendingBind = null
                    _state.value = computeBaseState()
                }
                runCatching { binder.linkToDeath(recipient, 0) }
                linkedBinder = binder
                deathRecipient = recipient
                service = svc
                val uid = runCatching { svc.uid }.getOrDefault(-1)
                _state.value = ShizukuServiceState.Connected(uid)
            } else {
                service = null
                _state.value = computeBaseState()
            }
            pendingBind?.complete(svc)
            pendingBind = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            clearServiceLocked()
            _state.value = computeBaseState()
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
        service?.takeIf { it.asBinder().isBinderAlive }?.let { svc ->
            if (_state.value !is ShizukuServiceState.Connected) {
                val uid = runCatching { svc.uid }.getOrDefault(-1)
                _state.value = ShizukuServiceState.Connected(uid)
            }
            return svc
        }
        if (!hasShizukuPermission()) {
            _state.value = computeBaseState()
            return null
        }

        val deferred = bindMutex.withLock {
            service?.takeIf { it.asBinder().isBinderAlive }?.let { svc ->
                val uid = runCatching { svc.uid }.getOrDefault(-1)
                _state.value = ShizukuServiceState.Connected(uid)
                return svc
            }
            val existing = pendingBind
            if (existing != null && !existing.isCompleted) {
                existing
            } else {
                val fresh = CompletableDeferred<IBlkFileService?>()
                pendingBind = fresh
                _state.value = ShizukuServiceState.Binding
                val bound = runCatching {
                    Shizuku.bindUserService(buildArgs(), connection)
                    true
                }.getOrElse {
                    pendingBind = null
                    _state.value = computeBaseState()
                    false
                }
                if (!bound) return null
                fresh
            }
        }

        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (result == null) {
            bindMutex.withLock {
                if (pendingBind === deferred && !deferred.isCompleted) {
                    pendingBind = null
                }
            }
            if (!isConnected()) {
                _state.value = computeBaseState()
            }
        }
        return result
    }

    fun unbind() {
        runCatching { Shizuku.unbindUserService(buildArgs(), connection, true) }
        clearServiceLocked()
        pendingBind = null
        _state.value = computeBaseState()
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
