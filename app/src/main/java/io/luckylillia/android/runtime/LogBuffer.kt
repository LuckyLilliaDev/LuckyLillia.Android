package io.luckylillia.android.runtime

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class LogSource {
    SYSTEM,
    STDOUT,
    STDERR,
}

data class LogEntry(
    val id: Long,
    val timestamp: String,
    val source: LogSource,
    val text: String,
) {
    fun formatLine(): String {
        val tag = when (source) {
            LogSource.SYSTEM -> "[APP]"
            LogSource.STDOUT -> "[OUT]"
            LogSource.STDERR -> "[ERR]"
        }
        return "$timestamp $tag $text"
    }
}

class LogBuffer(context: Context, private val maxLines: Int = MAX_LINES) {

    private val appContext = context.applicationContext
    private val lock = Any()
    private val ring = ArrayDeque<LogEntry>(maxLines)
    private val nextId = AtomicLong(1L)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _lines = MutableStateFlow<List<LogEntry>>(emptyList())
    val lines: StateFlow<List<LogEntry>> = _lines.asStateFlow()

    private val logDir: File
        get() = File(appContext.filesDir, "data/logs").apply { mkdirs() }

    private val logFile: File
        get() = File(logDir, "android-wrapper.log")

    private val rotatedLogFile: File
        get() = File(logDir, "android-wrapper.log.1")

    fun append(source: LogSource, rawLine: String) {
        val cleaned = stripAnsi(rawLine).trimEnd('\r')
        if (cleaned.isEmpty()) return
        val entry = synchronized(lock) {
            val item = LogEntry(
                id = nextId.getAndIncrement(),
                timestamp = timeFormat.format(Date()),
                source = source,
                text = cleaned,
            )
            if (ring.size >= maxLines) {
                ring.removeFirst()
            }
            ring.addLast(item)
            _lines.value = ring.toList()
            item
        }
        writeToRollingFile(entry.formatLine())
    }

    fun system(message: String) = append(LogSource.SYSTEM, message)

    fun clear() {
        synchronized(lock) {
            ring.clear()
            _lines.value = emptyList()
        }
    }

    fun snapshotText(): String = synchronized(lock) {
        ring.joinToString("\n") { it.formatLine() }
    }

    fun exportToCacheFile(): File {
        val exportDir = File(appContext.cacheDir, "exported-logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val outFile = File(exportDir, "llbot-android-$stamp.log")
        val content = buildString {
            if (logFile.exists() && logFile.length() > 0L) {
                append(logFile.readText(Charsets.UTF_8))
            } else {
                append(snapshotText())
            }
        }
        outFile.writeText(content, Charsets.UTF_8)
        return outFile
    }

    private fun writeToRollingFile(formatted: String) {
        runCatching {
            val file = logFile
            if (file.exists() && file.length() >= MAX_FILE_BYTES) {
                if (rotatedLogFile.exists()) rotatedLogFile.delete()
                file.renameTo(rotatedLogFile)
            }
            FileOutputStream(file, true).use { out ->
                out.write((formatted + "\n").toByteArray(Charsets.UTF_8))
            }
        }
    }

    companion object {
        const val MAX_LINES = 2000
        private const val MAX_FILE_BYTES = 2L * 1024L * 1024L
        private val ANSI_REGEX = Regex("\u001B\\[[;\\d]*[ -/]*[@-~]")

        fun stripAnsi(input: String): String = ANSI_REGEX.replace(input, "")
    }
}
