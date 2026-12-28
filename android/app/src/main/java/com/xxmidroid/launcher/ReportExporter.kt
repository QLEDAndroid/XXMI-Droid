package com.xxmidroid.launcher

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object ReportExporter {
    fun buildReport(
        context: Context,
        initJson: String? = null,
        probeJson: String? = null,
    ): String {
        val pageSize = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(-1L)
        val pid = Process.myPid()
        val uid = Process.myUid()
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())

        val resolvedInit = initJson ?: runCatching {
            XxmiNativeBridge.nativeInitRuntime("", startIpc = false)
        }.getOrElse { """{"error":"${it.message}"}""" }

        val resolvedProbe = probeJson ?: runCatching {
            XxmiNativeBridge.nativeRunVulkanProbe()
        }.getOrElse { """{"error":"${it.message}"}""" }

        val ipcResult = runIpcSelfTest()
        val logTail = readOwnPidLogcat(pid, maxLines = 120)

        return buildString {
            appendLine("=== XXMI-Droid Device & Hook Diagnostic Report ===")
            appendLine("timestamp: $timestamp")
            appendLine("pid: $pid | uid: $uid")
            appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("abis: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
            appendLine("android_sdk: ${Build.VERSION.SDK_INT} (Android ${Build.VERSION.RELEASE})")
            appendLine("os_page_size_bytes: $pageSize")
            appendLine()
            appendLine("--- nativeInitRuntime() ---")
            appendLine(resolvedInit)
            appendLine()
            appendLine("--- nativeRunVulkanProbe() ---")
            appendLine(resolvedProbe)
            appendLine()
            appendLine("--- @xxmi_droid_ipc HELLO + SET_VAR Self-Test ---")
            appendLine(ipcResult)
            appendLine()
            appendLine("--- logcat -d --pid=$pid (last 120 lines) ---")
            appendLine(logTail)
        }
    }

    fun writeReportToUri(
        context: Context,
        uri: Uri,
        initJson: String? = null,
        probeJson: String? = null,
    ): Int {
        val report = buildReport(context, initJson, probeJson)
        val bytes = report.toByteArray(Charsets.UTF_8)
        context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: error("Unable to open SAF output stream for $uri")
        return bytes.size
    }

    private fun runIpcSelfTest(): String {
        return runCatching {
            XxmiIpcClient().use { client ->
                val ack = client.hello()
                if (ack == null) {
                    return@runCatching "FAIL: HELLO_ACK not received (socket unreachable or timeout)"
                }
                val setOk = client.setVar(0, 0, 1.0f)
                "PASS: HELLO_ACK=$ack | SET_VAR(0,0,1.0f)=$setOk"
            }
        }.getOrElse { err ->
            "FAIL: ${err.message}"
        }
    }

    private fun readOwnPidLogcat(pid: Int, maxLines: Int): String {
        return runCatching {
            val proc = ProcessBuilder("logcat", "-d", "-t", maxLines.toString(), "--pid=$pid")
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(2, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@runCatching "(logcat timed out after 2s for pid=$pid)"
            }
            val lines = BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                reader.readLines()
            }
            if (lines.isEmpty()) {
                "(no logcat lines for pid=$pid)"
            } else {
                lines.takeLast(maxLines).joinToString("\n")
            }
        }.getOrElse { err ->
            "(logcat unavailable: ${err.message})"
        }
    }
}
