package com.xxmidroid.launcher

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class IpcVarEntry(
    val bundleIdx: Int,
    val varId: Int,
    val name: String,
    val value: Float,
    val min: Float,
    val max: Float,
    val step: Float,
)

class XxmiIpcClient(
    private val targetUid: Int = Process.myUid(),
) : Closeable {
    companion object {
        private const val MAGIC = 0x494D5858
        private const val VERSION: Short = 1
        private const val MSG_HELLO: Short = 0x0001
        private const val MSG_HELLO_ACK: Short = 0x0002
        private const val MSG_SET_VAR: Short = 0x0010
        private const val MSG_GET_VARS: Short = 0x0011
        private const val MSG_VARS_SNAPSHOT: Short = 0x0012
    }

    private var socket: LocalSocket? = null

    @Synchronized
    fun connect(): Boolean {
        if (socket?.isConnected == true) return true
        return runCatching {
            val s = LocalSocket(LocalSocket.SOCKET_STREAM)
            val name = "xxmi_droid_ipc_$targetUid"
            s.connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT))
            s.soTimeout = 1500
            socket = s
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun hello(): JSONObject? {
        if (!connect()) return null
        val payload = """{"client":"ui","proto":1}""".toByteArray(Charsets.UTF_8)
        if (!sendPacket(MSG_HELLO, payload)) return null
        val (type, body) = readPacket() ?: return null
        if (type != MSG_HELLO_ACK) return null
        return runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrNull()
    }

    @Synchronized
    fun getVars(): List<IpcVarEntry> {
        if (!connect()) return emptyList()
        if (!sendPacket(MSG_GET_VARS, ByteArray(0))) return emptyList()
        val (type, body) = readPacket() ?: return emptyList()
        if (type != MSG_VARS_SNAPSHOT) return emptyList()
        val json = runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrNull()
            ?: return emptyList()
        val arr = json.optJSONArray("vars") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    IpcVarEntry(
                        bundleIdx = o.optInt("b", 0),
                        varId = o.optInt("id", 0),
                        name = o.optString("name", "var_$i"),
                        value = o.optDouble("val", 0.0).toFloat(),
                        min = o.optDouble("min", 0.0).toFloat(),
                        max = o.optDouble("max", 1.0).toFloat(),
                        step = o.optDouble("step", 1.0).toFloat(),
                    ),
                )
            }
        }
    }

    @Synchronized
    fun setVar(bundleIdx: Int, varId: Int, value: Float): Boolean {
        if (!connect()) return false
        val payload = ByteBuffer.allocate(8)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putShort(bundleIdx.toShort())
            .putShort(varId.toShort())
            .putFloat(value)
            .array()
        return sendPacket(MSG_SET_VAR, payload)
    }

    private fun sendPacket(msgType: Short, payload: ByteArray): Boolean {
        val s = socket ?: return false
        return runCatching {
            val frame = ByteBuffer.allocate(12 + payload.size)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(MAGIC)
                .putShort(VERSION)
                .putShort(msgType)
                .putInt(payload.size)
                .put(payload)
                .array()
            s.outputStream.write(frame)
            s.outputStream.flush()
            true
        }.getOrElse {
            close()
            false
        }
    }

    private fun readPacket(): Pair<Short, ByteArray>? {
        val s = socket ?: return null
        return runCatching {
            val dis = DataInputStream(s.inputStream)
            val hdrBytes = ByteArray(12)
            dis.readFully(hdrBytes)
            val hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = hdr.int
            val version = hdr.short
            val msgType = hdr.short
            val len = hdr.int
            if (magic != MAGIC || version != VERSION || len < 0 || len > 65536) {
                return null
            }
            val body = ByteArray(len)
            if (len > 0) dis.readFully(body)
            msgType to body
        }.getOrElse {
            close()
            null
        }
    }

    @Synchronized
    override fun close() {
        runCatching { socket?.close() }
        socket = null
    }
}
