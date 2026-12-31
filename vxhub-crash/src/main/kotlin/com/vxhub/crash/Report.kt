package com.vxhub.crash

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** One entry of a stack: a method, or a place in a native library ([image] is an index into [Report.images]). */
internal data class Frame(
    val className: String? = null,
    val method: String? = null,
    val file: String? = null,
    val line: Int? = null,
    val image: Int? = null,
    val offset: Long? = null,
    val symbol: String? = null,
)

internal class Stack(val name: String?, val crashed: Boolean, val frames: List<Frame>, val fault: Boolean = false)

internal data class Image(val name: String, val id: String)

/** Version 1 of what VxHub takes: `src/crash-reporting/crash-report.ts` in the backend. */
internal class Report(
    val kind: String,
    val type: String,
    val message: String?,
    val at: Long,
    val stacks: List<Stack>,
    val images: List<Image> = emptyList(),
    val map: String? = null,
    val id: String = UUID.randomUUID().toString(),
) {
    fun toJson(install: String, run: RunFile.Content, device: Device): String {
        val all = json(install, run, device, stacks).toString()
        if (all.length <= MOST) return all
        return json(install, run, device, stacks.filter { it.crashed }).toString()
    }

    private fun json(install: String, run: RunFile.Content, device: Device, stacks: List<Stack>) = JSONObject()
        .put("v", 1).put("id", id).put("install", install).put("vid", run.about.vid).put("platform", "android")
        .put("kind", kind).put("type", type).put("message", message).put("at", time(at))
        .put("version", run.about.version).put("build", run.about.build)
        .put("os", device.os).put("device", device.model).put("locale", Locale.getDefault().toLanguageTag())
        .put("memoryFree", device.memoryFree).put("diskFree", device.diskFree).put("simulator", device.simulator)
        .put("map", map ?: run.about.map)
        .put("threads", JSONArray(stacks.map(::json)))
        .put("images", JSONArray(images.map { JSONObject().put("name", it.name).put("id", it.id) }))
        .put("steps", JSONArray(run.steps.map { JSONObject().put("at", time(it.at)).put("text", Private.mask(it.text)) }))
        .put("keys", JSONObject(run.keys.mapValues { Private.mask(it.value) }))

    private fun json(stack: Stack): JSONObject {
        // The top says where it happened, the bottom who began: a recursion needs no more.
        val (top, bottom) = if (stack.crashed) 100 to 50 else 40 to 10
        val frames = stack.frames.let { if (it.size <= top + bottom) it else it.take(top) + it.takeLast(bottom) }
        return JSONObject().put("name", stack.name).put("crashed", stack.crashed).put("fault", stack.fault)
            .put("frames", JSONArray(frames.map(::json)))
    }

    private fun json(frame: Frame) = JSONObject()
        .put("class", frame.className).put("method", frame.method).put("file", frame.file).put("line", frame.line)
        .put("image", frame.image).put("offset", frame.offset).put("symbol", frame.symbol)

    companion object {
        private const val MOST = 900_000

        fun time(at: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(at))

        /** The innermost cause says what went wrong: "Unable to start activity" does not. */
        fun of(error: Throwable, kind: String, thread: Thread, others: Map<Thread, Array<StackTraceElement>>): Report {
            var cause = error
            val seen = hashSetOf(cause)
            while (true) cause = cause.cause?.takeIf(seen::add) ?: break
            val stacks = listOf(Stack(thread.name, true, frames(cause.stackTrace))) +
                others.filterKeys { it !== thread }.map { (other, stack) -> Stack(other.name, false, frames(stack)) }
            return Report(
                kind, cause.javaClass.name, Private.known(cause.message), System.currentTimeMillis(), stacks,
                map = Build.mapOf(cause.stackTrace),
            )
        }

        fun frames(stack: Array<StackTraceElement>): List<Frame> = stack.map {
            Frame(it.className, it.methodName, it.fileName?.takeUnless(Build::isMap), it.lineNumber.takeIf { line -> line > 0 })
        }
    }
}

/** R8 writes the id of its mapping into every frame, in the place of the file: `r8-map-id-<id>`. */
internal object Build {
    private const val MARK = "r8-map-id-"

    fun isMap(file: String): Boolean = file.startsWith(MARK)

    fun mapOf(file: String?): String? = file?.takeIf(::isMap)?.removePrefix(MARK)

    fun mapOf(stack: Array<StackTraceElement>): String? = stack.firstNotNullOfOrNull { mapOf(it.fileName) }
}

/** What may leave the device. */
internal object Private {
    /** Texts of the system, by what they hold. Everything else may quote what a person typed. */
    private val texts = listOf(
        "on a null object reference", "Parameter specified as non-null is null", "has not been initialized",
        "out of bounds for length", "Collection contains no element", "List is empty", "Attempt to get length of null array",
        "Can not perform this action after onSaveInstanceState", "Only the original thread that created a view hierarchy",
        "Can't toast on a thread that has not called Looper.prepare", "Failed to allocate a", "pthread_create", "was already used",
        "Vertically scrollable component was measured with an infinity maximum height", "startForegroundService() did not then call",
        "Unable to add window", "is your activity running", "Permission Denial", "No Activity found to handle Intent",
        "Cannot access database on the main thread", "database disk image is malformed", "database or disk is full",
        "divide by zero", "cannot be cast to", "Reply already submitted", "BadParcelableException", "TransactionTooLargeException",
    )
    private val mail = Regex("""[^\s@"'<>,;]+@[^\s@"'<>,;]+\.[^\s@"'<>,;]+""")
    private val number = Regex("""[0-9](?:[ -]?[0-9]){6,}""")

    fun known(message: String?): String? = message?.let { found -> texts.firstOrNull { it in found } }

    fun mask(text: String): String = text.replace(mail, "[e-mail]").replace(number, "[number]")
}
