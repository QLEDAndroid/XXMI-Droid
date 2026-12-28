package com.xxmidroid.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import org.json.JSONObject
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import top.niunaijun.blackbox.BlackBoxCore
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader

sealed class SwapOutcome {
    data class Swapped(val fileCount: Long, val totalKb: Long) : SwapOutcome()
    data class SkippedEmpty(val reason: String) : SwapOutcome()
    data class Conflict(val message: String) : SwapOutcome()
    data class Error(val message: String) : SwapOutcome()
}

object GameDataVault {
    private const val TAG = "XXMI_VAULT"
    private const val JOURNAL_REL_PATH = "xxmi/swap_journal.json"

    const val STATE_IDLE = "IDLE"
    const val STATE_MOVING_TO_CONTAINER = "MOVING_TO_CONTAINER"
    const val STATE_IN_CONTAINER = "IN_CONTAINER"
    const val STATE_REVERTING_TO_HOST = "REVERTING_TO_HOST"

    fun hostDataPath(pkg: String): String =
        "/storage/emulated/0/Android/data/$pkg/files"

    fun containerDataPath(context: Context, pkg: String): String =
        "/storage/emulated/0/Android/data/${context.packageName}/files/blackbox/storage/emulated/0/Android/data/$pkg/files"

    fun journalFile(context: Context): File =
        File(context.filesDir, JOURNAL_REL_PATH).apply { parentFile?.mkdirs() }

    fun isShizukuAvailable(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasShizukuPermission(): Boolean =
        isShizukuAvailable() &&
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
                .getOrDefault(false)

    fun readJournal(context: Context): JSONObject? {
        val file = journalFile(context)
        if (!file.exists()) return null
        return runCatching { JSONObject(file.readText()) }.getOrNull()
    }

    fun hasPendingJournal(context: Context): Boolean {
        val j = readJournal(context) ?: return false
        val state = j.optString("state", STATE_IDLE)
        return state != STATE_IDLE
    }

    @Synchronized
    fun prepareAndSwapToContainer(context: Context, pkg: String): SwapOutcome {
        if (!hasShizukuPermission()) {
            return SwapOutcome.Error("Shizuku permission not granted")
        }

        // 1. Pre-flight: ensure host app is NOT running
        val pidCheck = runShizukuShell("pidof '$pkg' 2>/dev/null || true")
        if (pidCheck.first == 0 && pidCheck.second.trim().isNotEmpty()) {
            return SwapOutcome.Conflict(
                "Host $pkg is running (pid=${pidCheck.second.trim()}). Close it before launching.",
            )
        }

        val hostPath = hostDataPath(pkg)
        val contPath = containerDataPath(context, pkg)

        // 2. Check host files/ existence and stats
        val expectedCount = when (val hostCheck = statDir(hostPath)) {
            is DirCheck.Failed -> return SwapOutcome.Error(hostCheck.reason)
            is DirCheck.AbsentOrEmpty -> return SwapOutcome.SkippedEmpty("Host Android/data/$pkg/files is empty or absent")
            is DirCheck.NonEmpty -> hostCheck.topEntryCount
        }
        val expectedKb = 0L

        // 3. Check container files/ does not already contain non-empty data
        when (val contCheck = statDir(contPath)) {
            is DirCheck.Failed -> return SwapOutcome.Error(contCheck.reason)
            is DirCheck.NonEmpty -> return SwapOutcome.Conflict(
                "Container data already exists and is non-empty ($contPath: ${contCheck.topEntryCount} entries). Refusing to overwrite.",
            )
            is DirCheck.AbsentOrEmpty -> Unit
        }

        // 4. Write-ahead journal: MOVING_TO_CONTAINER
        writeJournalAtomic(
            context = context,
            state = STATE_MOVING_TO_CONTAINER,
            pkg = pkg,
            hostPath = hostPath,
            containerPath = contPath,
            expectedFileCount = expectedCount,
            expectedTotalKb = expectedKb,
        )

        // 5. Ensure parent dir exists, remove empty stub if present (rmdir only, NEVER rm -rf), then atomic mv
        val contParent = File(contPath).parent ?: return SwapOutcome.Error("Invalid container path")
        val moveCmd =
            "mkdir -p '$contParent' && " +
                "([ ! -d '$contPath' ] || rmdir '$contPath') && " +
                "mv '$hostPath' '$contPath'"
        val (mvCode, mvOut) = runShizukuShell(moveCmd, timeoutSec = 30)
        if (mvCode != 0) {
            attemptRollback(hostPath, contPath)
            clearJournal(context)
            return SwapOutcome.Error("Atomic mv failed (exit=$mvCode): $mvOut")
        }

        // 6. Verify post-move integrity (fast top-level entry count + anti-nesting guard)
        val verifyCmd =
            "([ -e '$hostPath' ] && echo 'HOST_EXISTS' || echo 'HOST_GONE') && " +
                "([ -d '$contPath/files' ] && echo 'NESTED' || echo 'NO_NEST')"
        val (vCode, vOut) = runShizukuShell(verifyCmd, timeoutSec = 10)
        val hostStillExists = vCode != 0 || vOut.contains("HOST_EXISTS")
        val nestedFilesDir = vCode != 0 || vOut.contains("NESTED")
        val postCheck = statDir(contPath)
        val postOk = postCheck is DirCheck.NonEmpty && postCheck.topEntryCount == expectedCount
        if (hostStillExists || nestedFilesDir || !postOk) {
            Log.e(
                TAG,
                "Post-move verification failed: vCode=$vCode hostExists=$hostStillExists " +
                    "nested=$nestedFilesDir expected=$expectedCount actual=$postCheck",
            )
            attemptRollback(hostPath, contPath)
            clearJournal(context)
            return SwapOutcome.Error("Post-move verification failed; rolled back to host")
        }

        // 7. Commit journal to IN_CONTAINER
        writeJournalAtomic(
            context = context,
            state = STATE_IN_CONTAINER,
            pkg = pkg,
            hostPath = hostPath,
            containerPath = contPath,
            expectedFileCount = expectedCount,
            expectedTotalKb = expectedKb,
        )
        Log.i(TAG, "Swapped $pkg data to container ($expectedCount entries)")
        return SwapOutcome.Swapped(expectedCount, expectedKb)
    }

    @Synchronized
    fun revertToHost(context: Context): Result<String> = runCatching {
        val journal = readJournal(context) ?: return@runCatching "No journal present"
        val state = journal.optString("state", STATE_IDLE)
        if (state == STATE_IDLE) return@runCatching "Journal already IDLE"

        val pkg = journal.optString("pkg", "")
        val hostPath = journal.optString("host_path", "")
        val contPath = journal.optString("container_path", "")
        val expectedCount = journal.optLong("expected_file_count", 0L)
        val expectedKb = journal.optLong("expected_total_kb", 0L)

        require(hasShizukuPermission()) { "Shizuku permission unavailable for revert of $pkg" }

        writeJournalAtomic(
            context = context,
            state = STATE_REVERTING_TO_HOST,
            pkg = pkg,
            hostPath = hostPath,
            containerPath = contPath,
            expectedFileCount = expectedCount,
            expectedTotalKb = expectedKb,
        )

        val contExists = runShizukuShell("[ -d '$contPath' ] && echo YES || true").second.contains("YES")
        if (!contExists) {
            val hostCheck = statDir(hostPath)
            if (hostCheck is DirCheck.NonEmpty) {
                clearJournal(context)
                return@runCatching "Host data already present for $pkg (${hostCheck.topEntryCount} entries); cleared journal"
            }
            error("Container path missing during revert: $contPath")
        }

        // Remove hostPath ONLY if it is an empty stub directory (NEVER delete non-empty data)
        val hostCheck = statDir(hostPath)
        if (hostCheck is DirCheck.Failed) {
            error(hostCheck.reason)
        }
        if (hostCheck is DirCheck.NonEmpty) {
            error("Host path $hostPath is non-empty (${hostCheck.topEntryCount} entries); refusing to overwrite during revert")
        }

        val hostParent = File(hostPath).parent ?: error("Invalid host path")
        val revertCmd =
            "mkdir -p '$hostParent' && " +
                "([ ! -d '$hostPath' ] || rmdir '$hostPath') && " +
                "mv '$contPath' '$hostPath'"
        val (code, out) = runShizukuShell(revertCmd, timeoutSec = 30)
        require(code == 0) { "Revert mv failed (exit=$code): $out" }

        val postHost = statDir(hostPath)
        require(postHost is DirCheck.NonEmpty && (postHost.topEntryCount >= expectedCount || postHost.topEntryCount > 0L)) {
            "Post-revert verification failed for $hostPath (got=$postHost, expectedCount=$expectedCount)"
        }

        clearJournal(context)
        Log.i(TAG, "Reverted $pkg data to host (${postHost.topEntryCount} entries)")
        "Reverted $pkg (${postHost.topEntryCount} entries)"
    }

    fun recoverIfNeeded(context: Context): String? {
        val journal = readJournal(context) ?: return null
        val state = journal.optString("state", STATE_IDLE)
        if (state == STATE_IDLE) return null
        val pkg = journal.optString("pkg", "")
        val running = runCatching { BlackBoxCore.isRunningApplication(pkg, 0) }.getOrDefault(false)
        if (running) return null

        return revertToHost(context).fold(
            onSuccess = { msg -> "Vault recovery: $msg" },
            onFailure = { err -> "Vault recovery deferred: ${err.message}" },
        )
    }

    private fun attemptRollback(hostPath: String, contPath: String) {
        runShizukuShell(
            "if [ -d '$contPath' ] && [ ! -e '$hostPath' ]; then mv '$contPath' '$hostPath'; fi",
            timeoutSec = 20,
        )
    }

    private sealed class DirCheck {
        data object AbsentOrEmpty : DirCheck()
        data class NonEmpty(val topEntryCount: Long) : DirCheck()
        data class Failed(val reason: String) : DirCheck()
    }

    private fun statDir(path: String): DirCheck {
        val cmd =
            "if [ ! -d '$path' ]; then " +
                "echo 'ABSENT|0'; " +
                "else " +
                "CNT=\$(ls -A '$path' 2>/dev/null | wc -l); " +
                "echo \"OK|\$CNT\"; " +
                "fi"
        val (code, out) = runShizukuShell(cmd, timeoutSec = 10)
        if (code != 0) {
            return DirCheck.Failed("statDir($path) shell failed (exit=$code): ${out.trim()}")
        }
        val line = out.trim().lineSequence().lastOrNull { it.contains("|") }
            ?: return DirCheck.Failed("statDir($path) unexpected output: ${out.trim()}")
        val parts = line.split("|")
        if (parts.size != 2) {
            return DirCheck.Failed("statDir($path) malformed output: $line")
        }
        if (parts[0] == "ABSENT") return DirCheck.AbsentOrEmpty
        val count = parts[1].trim().toLongOrNull()
            ?: return DirCheck.Failed("statDir($path) invalid count: ${parts[1]}")
        return if (count == 0L) DirCheck.AbsentOrEmpty else DirCheck.NonEmpty(count)
    }

    private fun writeJournalAtomic(
        context: Context,
        state: String,
        pkg: String,
        hostPath: String,
        containerPath: String,
        expectedFileCount: Long,
        expectedTotalKb: Long,
    ) {
        val target = journalFile(context)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        val json = JSONObject()
            .put("state", state)
            .put("pkg", pkg)
            .put("host_path", hostPath)
            .put("container_path", containerPath)
            .put("expected_file_count", expectedFileCount)
            .put("expected_total_kb", expectedTotalKb)
            .put("timestamp", System.currentTimeMillis())

        FileOutputStream(tmp).use { fos ->
            fos.write(json.toString(2).toByteArray(Charsets.UTF_8))
            fos.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun clearJournal(context: Context) {
        writeJournalAtomic(
            context = context,
            state = STATE_IDLE,
            pkg = "",
            hostPath = "",
            containerPath = "",
            expectedFileCount = 0L,
            expectedTotalKb = 0L,
        )
    }

    private fun runShizukuShell(command: String, timeoutSec: Long = 10): Pair<Int, String> {
        return runCatching {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            ).apply { isAccessible = true }

            val proc = method.invoke(
                null,
                arrayOf("sh", "-c", "($command) 2>&1"),
                null,
                null,
            ) as ShizukuRemoteProcess

            val outputBuilder = StringBuffer()
            val readerThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            outputBuilder.append(line).append('\n')
                            line = reader.readLine()
                        }
                    }
                }
            }.apply {
                name = "xxmi-shizuku-drain"
                isDaemon = true
                start()
            }

            val errDrainThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.errorStream)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            outputBuilder.append(line).append('\n')
                            line = reader.readLine()
                        }
                    }
                }
            }.apply {
                name = "xxmi-shizuku-err-drain"
                isDaemon = true
                start()
            }

            var exitCode = -1
            var waitError: Throwable? = null
            val waitThread = Thread {
                runCatching {
                    exitCode = proc.waitFor()
                }.onFailure { err ->
                    waitError = err
                }
            }.apply {
                name = "xxmi-shizuku-wait"
                isDaemon = true
                start()
            }

            waitThread.join(timeoutSec * 1000L)
            if (waitThread.isAlive) {
                runCatching { proc.destroy() }
                readerThread.join(500)
                errDrainThread.join(500)
                return@runCatching -1 to "Shizuku command timed out after ${timeoutSec}s"
            }
            readerThread.join(1000)
            errDrainThread.join(500)
            waitError?.let { throw it }
            exitCode to outputBuilder.toString()
        }.getOrElse { err ->
            -1 to (err.message ?: "Shizuku shell failed")
        }
    }
}
