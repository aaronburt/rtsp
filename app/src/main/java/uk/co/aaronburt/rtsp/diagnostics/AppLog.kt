package uk.co.aaronburt.rtsp.diagnostics

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

enum class LogLevel(val letter: Char) { Debug('D'), Info('I'), Warn('W'), Error('E') }

/**
 * The app's own log: what the app saw and did, kept on the device so it can be viewed and shared from
 * Settings. Everything is passed through [LogRedactor] first. Lines are kept in memory (the most recent
 * [maxLines]) and appended to a file that rolls over at [maxFileBytes], so the log of the previous run
 * survives a crash or a restart.
 *
 * Plain Kotlin with no Android dependency, so it works in unit tests; [mirror] forwards each line to
 * logcat in the app.
 */
class LogBuffer(
    private val maxLines: Int = 3_000,
    private val maxFileBytes: Long = 512 * 1024,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val lines = ArrayDeque<String>()
    private var file: File? = null
    private var writer: java.util.concurrent.ExecutorService? = null

    /** Called with each redacted line's level, tag and text, for example to write to logcat. */
    @Volatile var mirror: ((LogLevel, String, String) -> Unit)? = null

    /** Keeps the log in [directory] and loads what the previous run left there. */
    fun attach(directory: File) {
        directory.mkdirs()
        val current = File(directory, FILE_NAME)
        val previous = File(directory, "$FILE_NAME.1")
        synchronized(lock) {
            file = current
            writer = Executors.newSingleThreadExecutor { Thread(it, "app-log").apply { isDaemon = true } }
            val old = (previous.readLinesOrEmpty() + current.readLinesOrEmpty()).takeLast(maxLines)
            lines.clear()
            lines.addAll(old)
        }
        log(LogLevel.Info, "App", "---- app started ----")
    }

    fun log(level: LogLevel, tag: String, message: String, error: Throwable? = null) {
        val text = StringBuilder(message)
        if (error != null) text.append(" | ").append(describe(error))
        val safe = LogRedactor.redact(text.toString())
        val line = "${TIME.format(Instant.ofEpochMilli(clock()))} ${level.letter}/$tag: ${safe.replace("\n", "\n    ")}"
        synchronized(lock) {
            lines.addLast(line)
            while (lines.size > maxLines) lines.removeFirst()
            writer?.execute { append(line) }
        }
        mirror?.invoke(level, tag, safe)
    }

    /** Every line kept, oldest first. */
    fun snapshot(): List<String> = synchronized(lock) { lines.toList() }

    fun text(): String = snapshot().joinToString("\n")

    fun clear() {
        synchronized(lock) {
            lines.clear()
            writer?.execute {
                file?.writeText("")
                File(file?.parentFile, "$FILE_NAME.1").delete()
            }
        }
    }

    /** Waits for queued writes, so the files on disk match [snapshot]. For tests and sharing. */
    fun flush() {
        val executor = synchronized(lock) { writer } ?: return
        executor.submit { }.get()
    }

    private fun append(line: String) {
        val target = file ?: return
        runCatching {
            if (target.length() > maxFileBytes) {
                val rolled = File(target.parentFile, "$FILE_NAME.1")
                rolled.delete()
                target.renameTo(rolled)
            }
            target.appendText(line + "\n")
        }
    }

    private fun File.readLinesOrEmpty(): List<String> = runCatching { if (exists()) readLines() else emptyList() }.getOrDefault(emptyList())

    companion object {
        const val FILE_NAME = "app.log"
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

        /** An exception and its causes with the first few stack frames, short enough for a log line. */
        fun describe(error: Throwable): String {
            val out = StringBuilder()
            var cause: Throwable? = error
            var depth = 0
            while (cause != null && depth < 4) {
                if (depth > 0) out.append(" <- ")
                out.append(cause.javaClass.simpleName).append(": ").append(cause.message)
                if (depth == 0) cause.stackTrace.take(6).forEach { out.append("\n  at ").append(it) }
                cause = cause.cause?.takeIf { it !== cause }
                depth++
            }
            return out.toString()
        }
    }
}

/** The one log of the app. Call from anywhere; it is safe from any thread. */
object AppLog {
    val buffer = LogBuffer()

    fun d(tag: String, message: String) = buffer.log(LogLevel.Debug, tag, message)
    fun i(tag: String, message: String) = buffer.log(LogLevel.Info, tag, message)
    fun w(tag: String, message: String, error: Throwable? = null) = buffer.log(LogLevel.Warn, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = buffer.log(LogLevel.Error, tag, message, error)
}
