package com.vxhub.crash

import android.content.Context
import android.os.Build.VERSION
import android.os.Build.VERSION_CODES
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** One run of the app: records, and in the background tells VxHub about the runs before. */
internal class Session(private val context: Context, private val options: Options) {
    private val folder = File(context.noBackupFilesDir, "vxhub-crash")
    private val runs = File(folder, "runs").apply { mkdirs() }
    private val outbox = File(folder, "outbox").apply { mkdirs() }
    private val stateFile = File(folder, "state.json")
    private val device = Device(context, options.simulator)
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "vxhub-crash").apply { isDaemon = true } }

    /** Kept from run to run; after the start only the worker touches it. */
    private val state: JSONObject = attempt { JSONObject(stateFile.readText()) } ?: JSONObject()
    private val install: String

    /** VxHub can switch the module off (`vx_crash`); the next run obeys. */
    val recording: Boolean
    val run: RunFile

    init {
        if (state.text("install") == null) save { put("install", UUID.randomUUID().toString()) }
        install = state.getString("install")
        recording = state.optBoolean("enabled", true)
        val app = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val build = if (VERSION.SDK_INT >= VERSION_CODES.P) app.longVersionCode else app.versionCode.toLong()
        run = RunFile(
            runs,
            RunFile.About(
                UUID.randomUUID().toString(), System.currentTimeMillis(), app.versionName ?: "?", build.toString(),
                Build.mapOf(Throwable().stackTrace), state.text("vid"),
            ),
        )
    }

    fun begin(): Boolean {
        val earlier = runs.listFiles().orEmpty().filter { it.name != run.about.id }
        val last = earlier.mapNotNull(RunFile::read).maxByOrNull { it.about.started }?.about
        if (recording) {
            val next = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                died(thread, error)
                next?.uncaughtException(thread, error)
            }
            // Android gives it back with the reason why this process ended.
            if (VERSION.SDK_INT >= VERSION_CODES.R) attempt { Exits.mark(context, run.about.id) }
        }
        val done = CountDownLatch(1)
        worker.execute {
            try {
                val ends = if (recording) collect(earlier) else emptyMap()
                earlier.forEach { it.delete() }
                tell(last, ends[last?.id])
                sendAll()
            } catch (_: Throwable) {
                // The next start tries again.
            } finally {
                done.countDown()
            }
        }
        worker.schedule({ run.change { it.copy(lived = true) } }, 5, TimeUnit.SECONDS)
        // An app that dies at every start would never get to send: give it a moment, but no more.
        if (recording && last != null && last.crashed && !last.lived) done.await(2, TimeUnit.SECONDS)
        return recording
    }

    fun setDevice(vid: String) {
        run.change { it.copy(vid = vid) }
        worker.execute { if (state.text("vid") != vid) save { put("vid", vid) } }
    }

    fun record(error: Throwable) {
        if (!recording) return
        val report = Report.of(error, "error", Thread.currentThread(), emptyMap())
        val content = run.content()
        worker.execute { keep(report, content) }
    }

    /** In the thread that dies. The mark comes first: after an OutOfMemoryError the report may not be possible. */
    private fun died(thread: Thread, error: Throwable) {
        try {
            if (run.about.crashed) return
            run.change { it.copy(crashed = true) }
            val others = attempt { Thread.getAllStackTraces() }.orEmpty()
            keep(Report.of(error, "crash", thread, others), run.content())
        } catch (_: Throwable) {
            // The app's own handler comes next, whatever happened here.
        }
    }

    // MARK: What earlier runs left

    /** How each earlier run ended. ANRs and native crashes become reports here. */
    private fun collect(earlier: List<File>): Map<String, String> {
        val contents = earlier.mapNotNull(RunFile::read)
        val told = if (VERSION.SDK_INT >= VERSION_CODES.R) {
            attempt { Exits.read(context, contents) { report, content -> keep(report, content) } }.orEmpty()
        } else {
            emptyMap()
        }
        return contents.associate { it.about.id to if (it.about.crashed) "crash" else told[it.about.id] ?: "clean" }
    }

    // MARK: Sending, on the worker

    private fun save(change: JSONObject.() -> Unit) {
        state.change()
        writeWhole(stateFile, state.toString())
    }

    private fun writeWhole(file: File, text: String) {
        val half = File(folder, "${file.name}.half")
        half.writeText(text)
        half.renameTo(file)
    }

    private fun waiting() = outbox.listFiles().orEmpty().sortedBy { it.name }

    /** Ten at most, the oldest go first; the name begins with the time. */
    private fun keep(report: Report, content: RunFile.Content) {
        writeWhole(File(outbox, "${System.currentTimeMillis()}-${report.id}.json"), report.toJson(install, content, device))
        waiting().dropLast(10).forEach { it.delete() }
    }

    private fun tell(last: RunFile.About?, end: String?) {
        val launch = JSONObject().put("v", 1).put("install", install).put("vid", run.about.vid)
            .put("version", run.about.version).put("simulator", device.simulator)
        if (last != null && end != null) launch.put("last", JSONObject().put("version", last.version).put("end", end))
        // Saved first: the app may die before the answer comes, and people who are often offline would seem never to crash.
        var unsent = (state.optJSONArray("unsent") ?: JSONArray()).let { old -> (0 until old.length()).map(old::getJSONObject) }
        unsent = (unsent + launch).takeLast(50)
        save { put("unsent", JSONArray(unsent)) }
        while (unsent.isNotEmpty() && post("crash/launches", unsent.first().toString())) {
            unsent = unsent.drop(1)
            save { put("unsent", JSONArray(unsent)) }
        }
    }

    private fun sendAll() {
        for (file in waiting()) if (post("crash/reports", file.readText())) file.delete() else return
    }

    /** True: taken, or refused for good. No answer, too many and a fault of the server: the next start tries again. */
    private fun post(path: String, body: String): Boolean {
        val connection = attempt { URL("${options.server}/$path").openConnection() as HttpURLConnection } ?: return false
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("X-Hub-Id", options.hubId)
            connection.outputStream.use { it.write(body.toByteArray()) }
            val status = connection.responseCode
            if (status in 200..299) {
                val answer = attempt { JSONObject(connection.inputStream.bufferedReader().use { it.readText() }) }
                val enabled = answer?.optBoolean("enabled", true) ?: true
                if (enabled != state.optBoolean("enabled", true)) save { put("enabled", enabled) }
            }
            status in 200..499 && status != 429 && status != 408
        } catch (_: Exception) {
            false
        } finally {
            connection.disconnect()
        }
    }
}
