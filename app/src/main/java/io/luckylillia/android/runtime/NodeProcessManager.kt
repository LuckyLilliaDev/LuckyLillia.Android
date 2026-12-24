package io.luckylillia.android.runtime

import android.content.Context
import android.system.Os
import android.system.OsConstants
import io.luckylillia.android.data.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class NodeProcessManager(
    context: Context,
    private val settings: AppSettings,
    private val log: LogBuffer,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()

    private val _state = MutableStateFlow(
        RuntimeSnapshot(
            host = settings.current.bindHost,
            port = settings.current.webuiPort,
            bundle = AssetExtractor.readManifest(appContext),
        )
    )
    val state: StateFlow<RuntimeSnapshot> = _state.asStateFlow()

    @Volatile
    private var currentProcess: Process? = null

    @Volatile
    private var currentPid: Int? = null

    private val stopRequested = AtomicBoolean(false)
    private var stdoutJob: Job? = null
    private var stderrJob: Job? = null
    private var probeJob: Job? = null
    private var waitJob: Job? = null

    suspend fun start() = lifecycleMutex.withLock {
        startInternal()
    }

    suspend fun stop() = lifecycleMutex.withLock {
        stopInternal()
    }

    suspend fun restart() = lifecycleMutex.withLock {
        stopInternal()
        delay(250)
        startInternal()
    }

    private suspend fun startInternal() {
        val current = _state.value
        if (current.isActive && currentProcess?.isAlive == true) {
            return
        }

        stopRequested.set(false)
        val cfg = settings.current
        val nativeDir = File(appContext.applicationInfo.nativeLibraryDir)
        val nodeExec = File(nativeDir, "libnode_exec.so")

        if (!nodeExec.isFile) {
            val msg = "未找到 Node.js 运行时二进制 (${nodeExec.absolutePath})，请确认设备为 ARM64 架构"
            log.system(msg)
            _state.value = _state.value.copy(
                status = BotStatus.ERROR,
                pid = null,
                startedAtMillis = null,
                statusMessage = "运行时缺失",
                errorMessage = msg,
            )
            return
        }

        // Sweep any orphan llbot Node processes left from a prior abrupt kill
        reapOrphanNodeProcesses(graceful = false)

        _state.value = _state.value.copy(
            status = BotStatus.EXTRACTING,
            pid = null,
            host = cfg.bindHost,
            port = cfg.webuiPort,
            startedAtMillis = null,
            statusMessage = "正在准备运行环境…",
            errorMessage = null,
        )

        val manifest = try {
            AssetExtractor.ensureExtracted(appContext, log)
        } catch (t: Throwable) {
            val msg = "解压运行环境失败: ${t.message ?: t.javaClass.simpleName}"
            log.system(msg)
            _state.value = _state.value.copy(
                status = BotStatus.ERROR,
                statusMessage = "准备失败",
                errorMessage = msg,
            )
            return
        }

        val runtimeDir = File(appContext.filesDir, "runtime")
        val distDir = File(runtimeDir, "dist")
        val entryScript = File(distDir, "llbot.js")
        val dataDir = File(appContext.filesDir, "data").apply { mkdirs() }
        val logDir = File(dataDir, "logs").apply { mkdirs() }
        val stateDir = File(dataDir, "state").apply { mkdirs() }
        val tmpDir = File(appContext.cacheDir, "llbot-tmp").apply { mkdirs() }
        val certFile = File(runtimeDir, "tls/cert.pem")

        if (!entryScript.isFile) {
            val msg = "未找到入口脚本 ${entryScript.absolutePath}"
            log.system(msg)
            _state.value = _state.value.copy(
                status = BotStatus.ERROR,
                bundle = manifest,
                statusMessage = "启动失败",
                errorMessage = msg,
            )
            return
        }

        val cmd = listOf(
            nodeExec.absolutePath,
            entryScript.absolutePath,
            "--webui-port=${cfg.webuiPort}",
            "--parent-pid=${android.os.Process.myPid()}",
        )

        val pb = ProcessBuilder(cmd)
            .directory(runtimeDir)
            .redirectErrorStream(false)

        val env = pb.environment()
        env["LLBOT_DATA_DIR"] = dataDir.absolutePath
        env["LLBOT_TEMP_DIR"] = tmpDir.absolutePath
        env["LLBOT_LOG_DIR"] = logDir.absolutePath
        env["LLBOT_STATE_DIR"] = stateDir.absolutePath
        env["LLBOT_WEBUI_HOST"] = cfg.bindHost
        env["LLBOT_WEBUI_PORT"] = cfg.webuiPort.toString()
        env["TMPDIR"] = tmpDir.absolutePath
        env["TEMP"] = tmpDir.absolutePath
        env["TMP"] = tmpDir.absolutePath
        env["HOME"] = appContext.filesDir.absolutePath
        env["SSL_CERT_FILE"] = certFile.absolutePath
        env["NODE_EXTRA_CA_CERTS"] = certFile.absolutePath
        env["NODE_ENV"] = "production"
        env["NO_COLOR"] = "1"
        env["FORCE_COLOR"] = "0"
        // Keep Android x86_64 ndk_translation (Berberis) on tier-1 lite JIT; its tier-2 HeavyOptimizeRegion
        // asserts on VMProtect ARM64 regions. Ignored on native ARM64 devices.
        env["BERBERIS_MODE"] = "lite-translate-or-interpret"

        log.system("启动 LLBot: ${cfg.bindHost}:${cfg.webuiPort} (Node ${manifest.nodeVersion})")

        val proc = try {
            pb.start()
        } catch (t: Throwable) {
            val msg = "无法启动 Node.js 进程: ${t.message ?: t.javaClass.simpleName}"
            log.system(msg)
            _state.value = _state.value.copy(
                status = BotStatus.ERROR,
                bundle = manifest,
                statusMessage = "启动失败",
                errorMessage = msg,
            )
            return
        }

        val pid = extractPid(proc)
        currentProcess = proc
        currentPid = pid

        _state.value = RuntimeSnapshot(
            status = BotStatus.STARTING,
            pid = pid,
            host = cfg.bindHost,
            port = cfg.webuiPort,
            startedAtMillis = System.currentTimeMillis(),
            statusMessage = "正在启动 LLBot…",
            errorMessage = null,
            bundle = manifest,
        )

        attachStreamsAndWatchers(proc, pid)
    }

    private suspend fun stopInternal() {
        stopRequested.set(true)
        probeJob?.cancel()
        probeJob = null

        val proc = currentProcess
        val pid = currentPid

        if (proc == null || !proc.isAlive) {
            reapOrphanNodeProcesses(graceful = false)
            currentProcess = null
            currentPid = null
            _state.value = _state.value.copy(
                status = BotStatus.STOPPED,
                pid = null,
                startedAtMillis = null,
                statusMessage = "已停止",
                errorMessage = null,
            )
            return
        }

        log.system("正在停止 LLBot (PID=${pid ?: "?"})…")
        _state.value = _state.value.copy(
            status = BotStatus.STOPPING,
            statusMessage = "正在停止…",
        )

        // 1. Send graceful SIGTERM so supervisor -> manager -> instances flush SQLite & release locks
        if (pid != null) {
            runCatching { Os.kill(pid, OsConstants.SIGTERM) }
        }
        runCatching { proc.destroy() }

        val exitedGracefully = runCatching {
            proc.waitFor(GRACEFUL_STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)

        if (!exitedGracefully && proc.isAlive) {
            log.system("优雅停止超时，强制终止进程树")
            runCatching { proc.destroyForcibly() }
            if (pid != null) {
                runCatching { Os.kill(pid, OsConstants.SIGKILL) }
            }
            runCatching { proc.waitFor(2_000L, TimeUnit.MILLISECONDS) }
        }

        // Ensure detached child processes (llbot-manager.js / llbot-core.js) are completely cleaned up
        reapOrphanNodeProcesses(graceful = true)

        waitJob?.cancel()
        stdoutJob?.cancel()
        stderrJob?.cancel()
        currentProcess = null
        currentPid = null

        _state.value = _state.value.copy(
            status = BotStatus.STOPPED,
            pid = null,
            startedAtMillis = null,
            statusMessage = "已停止",
            errorMessage = null,
        )
        log.system("LLBot 已停止")
    }

    private fun attachStreamsAndWatchers(proc: Process, pid: Int?) {
        stdoutJob?.cancel()
        stderrJob?.cancel()
        probeJob?.cancel()
        waitJob?.cancel()

        stdoutJob = scope.launch {
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { reader ->
                    while (isActive) {
                        val line = reader.readLine() ?: break
                        log.append(LogSource.STDOUT, line)
                        observeStdoutLine(line)
                    }
                }
            }
        }

        stderrJob = scope.launch {
            runCatching {
                BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8)).use { reader ->
                    while (isActive) {
                        val line = reader.readLine() ?: break
                        log.append(LogSource.STDERR, line)
                    }
                }
            }
        }

        probeJob = scope.launch {
            pollWebUiReadiness(proc)
        }

        waitJob = scope.launch {
            val exitCode = runCatching { proc.waitFor() }.getOrElse { -1 }
            probeJob?.cancel()
            // Allow stream readers a brief moment to flush final lines
            delay(150)
            if (currentProcess === proc) {
                currentProcess = null
                currentPid = null
                val wasRequested = stopRequested.get()
                if (wasRequested) {
                    _state.value = _state.value.copy(
                        status = BotStatus.STOPPED,
                        pid = null,
                        startedAtMillis = null,
                        statusMessage = "已停止",
                        errorMessage = null,
                    )
                } else {
                    val msg = "LLBot 进程异常退出 (exitCode=$exitCode)"
                    log.system(msg)
                    _state.value = _state.value.copy(
                        status = BotStatus.ERROR,
                        pid = null,
                        startedAtMillis = null,
                        statusMessage = "异常退出 ($exitCode)",
                        errorMessage = msg,
                    )
                }
            }
        }
    }

    private fun observeStdoutLine(rawLine: String) {
        val clean = LogBuffer.stripAnsi(rawLine)
        val match = WEBUI_STARTED_REGEX.find(clean) ?: return
        val boundHost = match.groupValues[1]
        val boundPort = match.groupValues[2].toIntOrNull() ?: return
        val prev = _state.value
        if (prev.status == BotStatus.STARTING || prev.status == BotStatus.RUNNING) {
            _state.value = prev.copy(
                status = BotStatus.RUNNING,
                host = boundHost,
                port = boundPort,
                statusMessage = "运行中 · 127.0.0.1:$boundPort",
                errorMessage = null,
            )
        }
    }

    private suspend fun pollWebUiReadiness(proc: Process) {
        val deadline = System.currentTimeMillis() + STARTUP_PROBE_TIMEOUT_MS
        while (scope.isActive && proc.isAlive && System.currentTimeMillis() < deadline) {
            val snapshot = _state.value
            if (snapshot.status == BotStatus.RUNNING) {
                return
            }
            if (probeHttp("http://127.0.0.1:${snapshot.port}/")) {
                val latest = _state.value
                if (proc.isAlive && latest.status == BotStatus.STARTING) {
                    _state.value = latest.copy(
                        status = BotStatus.RUNNING,
                        statusMessage = "运行中 · 127.0.0.1:${latest.port}",
                        errorMessage = null,
                    )
                }
                return
            }
            delay(400)
        }
    }

    private fun probeHttp(urlString: String): Boolean = runCatching {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 900
            readTimeout = 900
            instanceFollowRedirects = false
        }
        try {
            val code = conn.responseCode
            code in 200..499
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    /**
     * Finds and terminates any leftover `libnode_exec.so` processes running our `llbot*.js` scripts
     * owned by this app's UID (visible in `/proc` under Android sandbox).
     */
    private fun reapOrphanNodeProcesses(graceful: Boolean) {
        val myPid = android.os.Process.myPid()
        val runtimeMarker = File(appContext.filesDir, "runtime").absolutePath
        val procRoot = File("/proc")
        val entries = procRoot.listFiles() ?: return

        val victims = mutableListOf<Int>()
        for (entry in entries) {
            val pid = entry.name.toIntOrNull() ?: continue
            if (pid == myPid) continue
            val cmdline = runCatching {
                File(entry, "cmdline").readBytes()
                    .toString(Charsets.UTF_8)
                    .replace('\u0000', ' ')
            }.getOrNull() ?: continue

            if (cmdline.contains("libnode_exec.so") &&
                (cmdline.contains(runtimeMarker) || cmdline.contains("llbot"))
            ) {
                victims += pid
            }
        }

        if (victims.isEmpty()) return

        if (graceful) {
            for (pid in victims) {
                runCatching { Os.kill(pid, OsConstants.SIGTERM) }
            }
            val waitUntil = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < waitUntil) {
                val stillAlive = victims.any { File("/proc/$it").exists() }
                if (!stillAlive) return
                Thread.sleep(100)
            }
        }

        for (pid in victims) {
            if (File("/proc/$pid").exists()) {
                runCatching { Os.kill(pid, OsConstants.SIGKILL) }
            }
        }
    }

    private fun extractPid(proc: Process): Int? {
        // 1. Java 9+ / Android API 34+ Process.pid()
        runCatching {
            val method = proc.javaClass.getMethod("pid")
            val result = method.invoke(proc) as? Long
            if (result != null && result > 0) return result.toInt()
        }
        // 2. Android UNIXProcess private field `pid`
        runCatching {
            val field = proc.javaClass.getDeclaredField("pid")
            field.isAccessible = true
            val result = field.getInt(proc)
            if (result > 0) return result
        }
        return null
    }

    companion object {
        private const val GRACEFUL_STOP_TIMEOUT_MS = 6_000L
        private const val STARTUP_PROBE_TIMEOUT_MS = 90_000L
        private val WEBUI_STARTED_REGEX = Regex("""Webui\s+服务器已(?:启动|重启)\s+(\S+):(\d+)""")
    }
}
