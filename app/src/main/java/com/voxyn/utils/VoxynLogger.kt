package com.voxyn.utils

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Application logger with strict privacy and debug gating:
 * - Both the Downloads file sink (`voxyn_status.log`) and localhost HTTP sink (`127.0.0.1:19090`)
 *   are strictly **debug-only** AND **opt-in** (default OFF even in debug builds).
 * - In release builds (`isDebugBuild == false`), both external sinks are permanently disabled and
 *   spoken/typed transcripts are redacted before hitting Logcat.
 */
object VoxynLogger {
    private const val DEFAULT_TAG = "VOXYN"
    private const val SINK_URL = "http://127.0.0.1:19090/voxyn"
    private const val STATUS_FILE = "voxyn_status.log"
    private const val DEBUG_PREFS_NAME = "voxyn_debug_logger"
    private const val KEY_FILE_SINK_OPT_IN = "file_sink_opt_in"
    private const val KEY_HTTP_SINK_OPT_IN = "http_sink_opt_in"

    @Volatile private var debugBuild = false
    @Volatile private var fileSinkOptIn = false
    @Volatile private var httpSinkOptIn = false
    @Volatile private var appContext: Context? = null
    @Volatile private var fileSink: Uri? = null

    private val sinkLock = Any()
    @Volatile private var httpWorkerRunning = false
    private var executor: ExecutorService? = null
    private val queue = ArrayBlockingQueue<String>(512)

    private val TRANSCRIPT_ASSIGN_REGEX = Regex(
        """(?i)(\b(?:transcript|utterance|command|heard|spoken|speech|self-echo\s+transcript|ignored\s+utterance|general\s+query|processing|starting\s+pipeline\s+for|conversational\s+response|explicit\s+memory\s+saved)\b[^"\n]*)"[^"]*""""
    )
    private val NORM_REGEX = Regex("""\[NORM\]\s*"[^"]*"\s*→\s*"[^"]*"""")
    private val REQUEST_REGEX = Regex("""(\[REQUEST\]\s*)"[^"]*"""")
    private val AI_QUERY_REGEX = Regex("""(\[AI\]\s*General query:\s*)"[^"]*"""")
    private val INTENT_NO_MATCH_REGEX = Regex("""(?i)(No intent matched:\s*)'[^']*'""")
    private val LEARNED_SHORTCUT_REGEX = Regex("""(?i)(Matched learned shortcut\s+)'[^']*'""")
    private val INTENT_PARAMS_REGEX = Regex("""(?i)(\bparams=)\{[^}]*\}""")
    private val GROUP_MSG_REGEX = Regex("""(?i)(Group messaging requested[^:]*:\s*[^—\n]+—\s*)"[^"]*"""")
    private val CONTACT_ALIAS_REGEX = Regex("""(?i)(Saved contact alias:\s*)'[^']*'\s*->\s*'[^']*'""")
    private val RECOGNIZER_TRANSCRIPT_REGEX = Regex("""(?i)(ASR:\s*(?:Vosk\s+final|transcript\s*=|Parakeet[^:]*:)\s*)"[^"]*"""")

    /**
     * Initializes logger policy for the current process.
     * In release builds ([isDebugBuild] = false), external sinks are never enabled.
     * In debug builds, saved opt-in toggles are restored if the user enabled them previously.
     */
    fun configure(isDebugBuild: Boolean, context: Context? = null) {
        synchronized(sinkLock) {
            debugBuild = isDebugBuild
            val appCtx = context?.applicationContext
            if (appCtx != null) {
                appContext = appCtx
            }
            if (!isDebugBuild) {
                disableAllExternalSinksLocked()
                return
            }
            if (appCtx != null) {
                val prefs = runCatching {
                    appCtx.getSharedPreferences(DEBUG_PREFS_NAME, Context.MODE_PRIVATE)
                }.getOrNull()
                val wantFile = prefs?.getBoolean(KEY_FILE_SINK_OPT_IN, false) == true
                val wantHttp = prefs?.getBoolean(KEY_HTTP_SINK_OPT_IN, false) == true
                fileSinkOptIn = wantFile
                httpSinkOptIn = wantHttp
                if (wantFile) {
                    openFileSinkLocked(appCtx)
                } else {
                    fileSink = null
                }
                if (wantHttp) {
                    ensureHttpWorkerLocked()
                }
            } else {
                fileSinkOptIn = false
                httpSinkOptIn = false
                fileSink = null
            }
        }
    }

    /** Safe fallback initializer with external sinks disabled. */
    fun init() {
        configure(isDebugBuild = false, context = null)
    }

    /** Registers application context without enabling public Downloads logging unless opted in. */
    fun initFileSink(context: Context) {
        synchronized(sinkLock) {
            val appCtx = context.applicationContext
            appContext = appCtx
            if (debugBuild && fileSinkOptIn && fileSink == null) {
                openFileSinkLocked(appCtx)
            }
        }
    }

    fun isDebugMode(): Boolean = debugBuild

    fun isFileSinkEnabled(): Boolean = debugBuild && fileSinkOptIn

    fun isHttpSinkEnabled(): Boolean = debugBuild && httpSinkOptIn

    /** Enables or disables public Downloads `voxyn_status.log` writing (debug builds only). */
    fun setFileSinkEnabled(context: Context?, enabled: Boolean): Boolean {
        synchronized(sinkLock) {
            val appCtx = context?.applicationContext ?: appContext
            if (appCtx != null) appContext = appCtx
            if (!debugBuild) {
                fileSinkOptIn = false
                fileSink = null
                return false
            }
            fileSinkOptIn = enabled
            appCtx?.let { ctx ->
                runCatching {
                    ctx.getSharedPreferences(DEBUG_PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean(KEY_FILE_SINK_OPT_IN, enabled)
                        .apply()
                }
            }
            if (enabled && appCtx != null) {
                openFileSinkLocked(appCtx)
            } else {
                fileSink = null
            }
            return fileSinkOptIn
        }
    }

    /** Enables or disables localhost HTTP streaming to `127.0.0.1:19090` (debug builds only). */
    fun setHttpSinkEnabled(context: Context?, enabled: Boolean): Boolean {
        synchronized(sinkLock) {
            val appCtx = context?.applicationContext ?: appContext
            if (appCtx != null) appContext = appCtx
            if (!debugBuild) {
                httpSinkOptIn = false
                queue.clear()
                return false
            }
            httpSinkOptIn = enabled
            appCtx?.let { ctx ->
                runCatching {
                    ctx.getSharedPreferences(DEBUG_PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean(KEY_HTTP_SINK_OPT_IN, enabled)
                        .apply()
                }
            }
            if (enabled) {
                ensureHttpWorkerLocked()
            } else {
                queue.clear()
            }
            return httpSinkOptIn
        }
    }

    private fun disableAllExternalSinksLocked() {
        fileSinkOptIn = false
        httpSinkOptIn = false
        fileSink = null
        queue.clear()
    }

    private fun ensureHttpWorkerLocked() {
        if (httpWorkerRunning) return
        val pool = executor ?: Executors.newSingleThreadExecutor { r ->
            Thread(r, "voxyn-log-sink").apply { isDaemon = true }
        }.also { executor = it }
        httpWorkerRunning = true
        pool.execute {
            while (!Thread.currentThread().isInterrupted) {
                try {
                    val line = queue.poll(2, TimeUnit.SECONDS) ?: continue
                    if (debugBuild && httpSinkOptIn) {
                        post(line)
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun openFileSinkLocked(context: Context) {
        if (fileSink != null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val resolver = context.contentResolver
            var uri: Uri? = null
            resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME}=?",
                arrayOf(STATUS_FILE),
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    uri = ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        c.getLong(0)
                    )
                }
            }
            if (uri == null) {
                uri = resolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, STATUS_FILE)
                        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                )
            }
            fileSink = uri
        } catch (_: Exception) {
        }
    }

    internal fun formatForLogcat(message: String, isDebug: Boolean = debugBuild): String =
        if (isDebug) message else redactTranscripts(message)

    /** Redacts spoken/typed user transcripts and extracted command parameters for release logs. */
    internal fun redactTranscripts(message: String): String {
        if (message.isEmpty()) return message
        var out = message
        out = NORM_REGEX.replace(out, """[NORM] "[REDACTED]" → "[REDACTED]"""")
        out = REQUEST_REGEX.replace(out) { "${it.groupValues[1]}\"[REDACTED]\"" }
        out = AI_QUERY_REGEX.replace(out) { "${it.groupValues[1]}\"[REDACTED]\"" }
        out = TRANSCRIPT_ASSIGN_REGEX.replace(out) { "${it.groupValues[1]}\"[REDACTED]\"" }
        out = RECOGNIZER_TRANSCRIPT_REGEX.replace(out) { "${it.groupValues[1]}\"[REDACTED]\"" }
        out = INTENT_NO_MATCH_REGEX.replace(out) { "${it.groupValues[1]}'[REDACTED]'" }
        out = LEARNED_SHORTCUT_REGEX.replace(out) { "${it.groupValues[1]}'[REDACTED]'" }
        out = INTENT_PARAMS_REGEX.replace(out) { "${it.groupValues[1]}{[REDACTED]}" }
        out = GROUP_MSG_REGEX.replace(out) { "${it.groupValues[1]}\"[REDACTED]\"" }
        out = CONTACT_ALIAS_REGEX.replace(out) { "${it.groupValues[1]}'[REDACTED]' -> '[REDACTED]'" }
        return out
    }

    fun d(message: String, tag: String = DEFAULT_TAG): Int {
        val safe = formatForLogcat(message)
        return Log.d(tag, safe).also { sink("D", tag, safe) }
    }

    fun i(message: String, tag: String = DEFAULT_TAG): Int {
        val safe = formatForLogcat(message)
        return Log.i(tag, safe).also { sink("I", tag, safe) }
    }

    fun w(message: String, tag: String = DEFAULT_TAG): Int {
        val safe = formatForLogcat(message)
        return Log.w(tag, safe).also { sink("W", tag, safe) }
    }

    fun e(message: String, throwable: Throwable? = null, tag: String = DEFAULT_TAG): Int {
        val safe = formatForLogcat(message)
        return Log.e(tag, safe, throwable).also { sink("E", tag, safe) }
    }

    /** Logs fatal crash details; forwards to debug file/HTTP sinks only when opted in. */
    fun crash(message: String, throwable: Throwable? = null) {
        val safeMsg = formatForLogcat(message)
        val details = throwable?.let { error ->
            StringWriter().also { writer -> error.printStackTrace(PrintWriter(writer)) }.toString()
        }
        val completeMessage = if (details.isNullOrBlank()) safeMsg else "$safeMsg\n$details"
        Log.e("FATAL", completeMessage, throwable)
        if (debugBuild && fileSinkOptIn) {
            appendToFile("FATAL", "VOXYN", completeMessage)
        }
        if (debugBuild && httpSinkOptIn) {
            post("FATAL: $completeMessage")
        }
    }

    fun engine(message: String) = i(message, "VOXYN::ENGINE")
    fun phase(phase: String, message: String) = d(message, "VOXYN::$phase")

    private fun sink(level: String, tag: String, message: String) {
        if (!debugBuild) return
        if (fileSinkOptIn) {
            appendToFile(level, tag, message)
        }
        if (httpSinkOptIn) {
            val line = "$level $tag: $message"
            if (!queue.offer(line)) {
                queue.poll()
                queue.offer(line)
            }
        }
    }

    private fun appendToFile(level: String, tag: String, message: String) {
        val uri = fileSink ?: return
        val context = appContext ?: return
        try {
            context.contentResolver.openOutputStream(uri, "wa")?.use { out ->
                out.write("$level $tag: $message\n".toByteArray(Charsets.UTF_8))
            }
        } catch (_: Exception) {
        }
    }

    private fun post(line: String) {
        try {
            val conn = URL(SINK_URL).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 400
            conn.readTimeout = 400
            conn.setRequestProperty("Content-Type", "text/plain")
            val out: OutputStream = conn.outputStream
            try {
                out.write(line.toByteArray(Charsets.UTF_8))
            } finally {
                out.close()
            }
            conn.inputStream.close()
            conn.disconnect()
        } catch (_: Exception) {
        }
    }
}
