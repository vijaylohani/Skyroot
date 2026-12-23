package com.example.root

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import androidx.core.graphics.scale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import kotlin.system.measureTimeMillis

private const val TAG = "PersistentRootShell"

data class ShellResult(
    val success: Boolean,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val latencyMs: Long
)

data class RootCheckResult(
    val isRooted: Boolean,
    val persistentActive: Boolean,
    val latencyMs: Long?,
    val message: String
)

data class RootBootstrapResult(
    val accessibilityEnabled: Boolean,
    val overlayGranted: Boolean,
    val micGranted: Boolean,
    val log: String
)

/**
 * Maintains a single long-lived `su` shell process for ~10-30ms input injection,
 * root auto-privileges (enabling Accessibility + Overlay + Mic via su),
 * and a touch-intervention listener (/dev/input/event* via `getevent -lq`).
 */
object PersistentRootShell {
    private val mutex = Mutex()
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private var errReader: BufferedReader? = null

    private val touchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var touchMonitorProcess: Process? = null
    private var touchMonitorJob: Job? = null

    @Volatile
    private var lastSyntheticTouchMs: Long = 0L

    private fun isProcessAlive(proc: Process?): Boolean {
        if (proc == null) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            proc.isAlive
        } else {
            try {
                proc.exitValue()
                false
            } catch (_: IllegalThreadStateException) {
                true
            }
        }
    }

    private fun hasExecutableSuBinary(): Boolean {
        val fixedPaths = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/vendor/bin/su",
            "/system/sbin/su"
        )
        if (fixedPaths.any { path -> runCatching { File(path).canExecute() }.getOrDefault(false) }) {
            return true
        }
        val envPath = System.getenv("PATH").orEmpty()
        return envPath.split(':').any { dir ->
            dir.isNotBlank() && runCatching { File(dir, "su").canExecute() }.getOrDefault(false)
        }
    }

    val isAlive: Boolean
        get() = try {
            isProcessAlive(process)
        } catch (_: Throwable) {
            false
        }

    fun markSyntheticTouch() {
        lastSyntheticTouchMs = System.currentTimeMillis()
    }

    suspend fun connect(): RootCheckResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!hasExecutableSuBinary()) {
                closeLocked()
                Log.i(TAG, "Standard non-rooted device detected; running cleanly via Accessibility gestures")
                return@withLock RootCheckResult(
                    isRooted = false,
                    persistentActive = false,
                    latencyMs = null,
                    message = "Accessibility Mode (non-rooted device)"
                )
            }
            try {
                if (!isAlive) {
                    openShellLocked()
                }
                val res = executeLocked("id")
                val rooted = res.success && res.stdout.contains("uid=0")
                if (rooted) {
                    RootCheckResult(
                        isRooted = true,
                        persistentActive = isAlive,
                        latencyMs = res.latencyMs,
                        message = "Persistent su pipe active (${res.latencyMs}ms)"
                    )
                } else {
                    closeLocked()
                    RootCheckResult(
                        isRooted = false,
                        persistentActive = false,
                        latencyMs = null,
                        message = "Accessibility Mode (su declined)"
                    )
                }
            } catch (e: Exception) {
                Log.i(TAG, "Root su skipped (${e.message}); using Accessibility gestures")
                closeLocked()
                RootCheckResult(
                    isRooted = false,
                    persistentActive = false,
                    latencyMs = null,
                    message = "Accessibility Mode (non-rooted device)"
                )
            }
        }
    }

    /**
     * Root Privilege Auto-Bootstrap: enables SkyRootAccessibilityService, SYSTEM_ALERT_WINDOW,
     * and RECORD_AUDIO automatically without manual Settings hunting.
     */
    suspend fun autoEnablePrivileges(packageName: String, serviceClassName: String): RootBootstrapResult =
        withContext(Dispatchers.IO) {
            if (!isAlive) {
                val conn = connect()
                if (!conn.isRooted) {
                    return@withContext RootBootstrapResult(
                        accessibilityEnabled = false,
                        overlayGranted = false,
                        micGranted = false,
                        log = "Root unavailable: ${conn.message}"
                    )
                }
            }

            val component = "$packageName/$serviceClassName"
            val currentRes = execute("settings get secure enabled_accessibility_services")
            val current = currentRes.stdout.trim().let { if (it == "null") "" else it }
            val merged = if (component in current) {
                current
            } else if (current.isBlank()) {
                component
            } else {
                "$current:$component"
            }

            val a11yRes = execute(
                "settings put secure enabled_accessibility_services \"$merged\" && settings put secure accessibility_enabled 1"
            )
            val overlayRes = execute("appops set $packageName SYSTEM_ALERT_WINDOW allow")
            val micRes = execute("pm grant $packageName android.permission.RECORD_AUDIO")
            execute("dumpsys deviceidle whitelist +$packageName >/dev/null 2>&1")

            RootBootstrapResult(
                accessibilityEnabled = a11yRes.success,
                overlayGranted = overlayRes.success,
                micGranted = micRes.success,
                log = "a11y=${a11yRes.success}, overlay=${overlayRes.success}, mic=${micRes.success}"
            )
        }

    fun startTouchInterveneMonitor(onHumanTouch: () -> Unit) {
        stopTouchInterveneMonitor()
        if (!isAlive) return
        touchMonitorJob = touchScope.launch {
            try {
                val proc = ProcessBuilder("su", "-c", "getevent -lq").start()
                touchMonitorProcess = proc
                val br = BufferedReader(InputStreamReader(proc.inputStream))
                while (isActive && isProcessAlive(proc)) {
                    val line = br.readLine() ?: break
                    if (line.contains("BTN_TOUCH") && line.contains("DOWN")) {
                        val elapsedSinceInject = System.currentTimeMillis() - lastSyntheticTouchMs
                        if (elapsedSinceInject > 450L) {
                            onHumanTouch()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Touch intervene monitor ended: ${e.message}")
            }
        }
    }

    fun stopTouchInterveneMonitor() {
        touchMonitorJob?.cancel()
        touchMonitorJob = null
        try {
            touchMonitorProcess?.destroy()
        } catch (_: Exception) {
        }
        touchMonitorProcess = null
    }

    suspend fun execute(command: String): ShellResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!isAlive) {
                try {
                    openShellLocked()
                } catch (e: Exception) {
                    return@withLock ShellResult(
                        success = false,
                        exitCode = -1,
                        stdout = "",
                        stderr = e.message ?: "Failed to open su shell",
                        latencyMs = 0L
                    )
                }
            }
            executeLocked(command)
        }
    }

    suspend fun tap(x: Int, y: Int): ShellResult {
        markSyntheticTouch()
        return execute("input tap $x $y")
    }

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 280): ShellResult {
        markSyntheticTouch()
        return execute("input swipe $x1 $y1 $x2 $y2 $durationMs")
    }

    suspend fun longPress(x: Int, y: Int, durationMs: Int = 650): ShellResult {
        markSyntheticTouch()
        return execute("input swipe $x $y $x $y $durationMs")
    }

    suspend fun inputText(rawText: String): ShellResult {
        val escaped = rawText
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("'", "\\'")
            .replace(" ", "%s")
            .replace("&", "\\&")
            .replace("|", "\\|")
            .replace(";", "\\;")
            .replace("(", "\\(")
            .replace(")", "\\)")
            .replace("<", "\\<")
            .replace(">", "\\>")
        return execute("input text \"$escaped\"")
    }

    suspend fun keyEvent(keyCode: Int): ShellResult = execute("input keyevent $keyCode")

    suspend fun launchPackage(packageName: String): ShellResult {
        val safePkg = packageName.replace(Regex("[^a-zA-Z0-9._]"), "")
        return execute("monkey -p $safePkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1")
    }

    suspend fun dumpUiXml(): String? {
        val dumpPath = "/data/local/tmp/skyroot_ui.xml"
        val res = execute("uiautomator dump $dumpPath >/dev/null 2>&1 && cat $dumpPath")
        return if (res.success && res.stdout.contains("<hierarchy")) res.stdout else null
    }

    suspend fun captureScreen540p(): Bitmap? = withContext(Dispatchers.IO) {
        val capPath = "/data/local/tmp/skyroot_cap.png"
        val res = execute("screencap -p $capPath && chmod 644 $capPath")
        if (!res.success) return@withContext null
        try {
            val raw = BitmapFactory.decodeFile(capPath) ?: return@withContext null
            downscaleBitmapTo540p(raw)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode root screencap", e)
            null
        }
    }

    fun downscaleBitmapTo540p(bitmap: Bitmap): Bitmap {
        val maxWidth = 540
        if (bitmap.width <= maxWidth) return bitmap
        val ratio = maxWidth.toFloat() / bitmap.width.toFloat()
        val targetHeight = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return bitmap.scale(maxWidth, targetHeight, true)
    }

    suspend fun close() = withContext(Dispatchers.IO) {
        stopTouchInterveneMonitor()
        mutex.withLock { closeLocked() }
    }

    private fun openShellLocked() {
        closeLocked()
        val proc = ProcessBuilder("su").start()
        process = proc
        writer = BufferedWriter(OutputStreamWriter(proc.outputStream))
        reader = BufferedReader(InputStreamReader(proc.inputStream))
        errReader = BufferedReader(InputStreamReader(proc.errorStream))
    }

    private fun executeLocked(command: String): ShellResult {
        val w = writer ?: return ShellResult(false, -1, "", "Shell writer closed", 0L)
        val r = reader ?: return ShellResult(false, -1, "", "Shell reader closed", 0L)
        val marker = "__SKYROOT_${UUID.randomUUID()}__"
        val stdoutBuilder = StringBuilder()
        var exitCode = -1

        val latency = measureTimeMillis {
            try {
                w.write(command)
                w.newLine()
                w.write("echo $marker:$?")
                w.newLine()
                w.flush()

                while (true) {
                    val line = r.readLine() ?: break
                    if (line.startsWith(marker)) {
                        exitCode = line.substringAfter(":", "0").trim().toIntOrNull() ?: 0
                        break
                    }
                    if (stdoutBuilder.isNotEmpty()) stdoutBuilder.append('\n')
                    stdoutBuilder.append(line)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Persistent su pipe error on [$command]: ${e.message}")
                closeLocked()
                return ShellResult(false, -1, stdoutBuilder.toString(), e.message ?: "Pipe broken", 0L)
            }
        }

        val errBuf = StringBuilder()
        try {
            val err = errReader
            while (err != null && err.ready()) {
                val eLine = err.readLine() ?: break
                if (errBuf.isNotEmpty()) errBuf.append('\n')
                errBuf.append(eLine)
            }
        } catch (_: Exception) {
        }

        return ShellResult(
            success = exitCode == 0,
            exitCode = exitCode,
            stdout = stdoutBuilder.toString(),
            stderr = errBuf.toString(),
            latencyMs = latency
        )
    }

    private fun closeLocked() {
        try {
            writer?.apply {
                write("exit\n")
                flush()
                close()
            }
        } catch (_: Exception) {
        }
        try {
            reader?.close()
        } catch (_: Exception) {
        }
        try {
            errReader?.close()
        } catch (_: Exception) {
        }
        try {
            process?.destroy()
        } catch (_: Exception) {
        }
        writer = null
        reader = null
        errReader = null
        process = null
    }
}
