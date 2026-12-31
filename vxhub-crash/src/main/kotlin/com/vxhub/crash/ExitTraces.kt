package com.vxhub.crash

/** The text that Android writes when an app does not respond: every thread with its stack. */
internal object AnrTrace {
    private val head = Regex("""^"(.*)" .*\btid=(\d+)\b.*""")
    private val method = Regex("""^\s*at (.+)\.([^.(]+)\((.*?)(?::(\d+))?\)$""")

    class Found(val stacks: List<Stack>, val map: String?)

    fun parse(lines: Sequence<String>): Found? {
        val stacks = mutableListOf<Stack>()
        var map: String? = null
        var name: String? = null
        var main = false
        var frames = mutableListOf<Frame>()
        fun close() {
            name?.let { if (frames.isNotEmpty()) stacks += Stack(it, main, frames) }
            name = null
            frames = mutableListOf()
        }
        for (line in lines) {
            val start = head.find(line)
            if (start != null) {
                close()
                name = start.groupValues[1]
                main = start.groupValues[2] == "1"
            } else if (line.isBlank()) {
                close()
            } else if (name != null && frames.size < 512) {
                val (type, function, file, number) = method.find(line)?.destructured ?: continue
                if (map == null) map = Build.mapOf(file)
                val source = file.takeUnless { Build.isMap(it) || it == "Native method" || it == "Unknown Source" || it == "SourceFile" }
                frames += Frame(type, function, source, number.toIntOrNull()?.takeIf { it > 0 })
            }
        }
        close()
        return if (stacks.any { it.crashed }) Found(stacks, map) else null
    }
}

/** The protocol buffer that Android 12 keeps of a native crash: `system/core/debuggerd/proto/tombstone.proto`. */
internal object Tombstone {
    class Found(val signal: String, val stacks: List<Stack>, val images: List<Image>)

    fun parse(bytes: ByteArray): Found? {
        var crashed = 0L
        var signal = "Native crash"
        val threads = mutableListOf<ByteArray>()
        Fields(bytes).forEach { field, number, data ->
            when (field) {
                6 -> crashed = number
                10 -> Fields(data).forEach { f, _, value -> if (f == 2) signal = String(value) }
                16 -> Fields(data).forEach { f, _, value -> if (f == 2) threads += value }
            }
        }
        val images = LinkedHashMap<String, Image>()
        val stacks = threads.map { thread ->
            var id = 0L
            var name: String? = null
            val frames = mutableListOf<Frame>()
            Fields(thread).forEach { field, number, data ->
                when (field) {
                    1 -> id = number
                    2 -> name = String(data)
                    4 -> if (frames.size < 512) frames += frame(data, images)
                }
            }
            Stack(name, id == crashed, frames, fault = id == crashed)
        }
        return if (stacks.any { it.crashed }) Found(signal, stacks, images.values.toList()) else null
    }

    private fun frame(bytes: ByteArray, images: LinkedHashMap<String, Image>): Frame {
        var offset = 0L
        var function: String? = null
        var file = "?"
        var build = ""
        Fields(bytes).forEach { field, number, data ->
            when (field) {
                1 -> offset = number
                4 -> function = String(data).ifEmpty { null }
                6 -> file = String(data)
                8 -> build = String(data)
            }
        }
        images.getOrPut(file) { Image(file.substringAfterLast('/'), build) }
        return Frame(image = images.keys.indexOf(file), offset = offset, symbol = function)
    }

    /** Field number, value of a number, bytes of anything longer. Stops at what it does not understand. */
    private class Fields(private val bytes: ByteArray) {
        private var at = 0

        private fun number(): Long {
            var value = 0L
            var shift = 0
            while (at < bytes.size && shift < 64) {
                val byte = bytes[at++].toInt()
                value = value or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return value
                shift += 7
            }
            at = bytes.size
            return value
        }

        inline fun forEach(action: (field: Int, number: Long, data: ByteArray) -> Unit) {
            while (at < bytes.size) {
                val tag = number()
                val field = (tag ushr 3).toInt()
                when ((tag and 7).toInt()) {
                    0 -> action(field, number(), empty)
                    1 -> at += 8
                    2 -> {
                        val length = number()
                        if (length < 0 || length > bytes.size - at) return
                        val data = bytes.copyOfRange(at, at + length.toInt())
                        at += length.toInt()
                        action(field, 0, data)
                    }
                    5 -> at += 4
                    else -> return
                }
            }
        }

        private companion object {
            val empty = ByteArray(0)
        }
    }
}
