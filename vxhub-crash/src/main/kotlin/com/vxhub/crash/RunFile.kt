package com.vxhub.crash

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import org.json.JSONObject

/**
 * What is known of one run of the app, in a file that is mapped into memory: a write is a copy of a few bytes, and what was
 * written is on disk even if the process dies in the next instruction. The same layout as on iOS.
 */
internal class RunFile(folder: File, about: About) {
    data class About(
        val id: String,
        val started: Long,
        val version: String,
        val build: String,
        /** What R8 calls this build; names its frames. */
        val map: String? = null,
        val vid: String? = null,
        /** It ran for more than five seconds. */
        val lived: Boolean = false,
        /** An exception ended it. */
        val crashed: Boolean = false,
    )

    data class Step(val at: Long, val text: String)

    class Content(val about: About, val steps: List<Step>, val keys: Map<String, String>)

    private val memory: MappedByteBuffer
    private var nextStep = 0
    private val keyNames = arrayOfNulls<String>(KEYS)

    var about: About = about
        private set

    init {
        RandomAccessFile(File(folder, about.id), "rw").use { file ->
            // Really allocated: writing to a hole of a full disk would kill the app.
            file.write(ByteArray(SIZE))
            memory = file.channel.map(FileChannel.MapMode.READ_WRITE, 0, SIZE.toLong())
        }
        change { it }
    }

    @Synchronized
    fun change(change: (About) -> About) {
        about = change(about)
        put(0, about.toJson().toString())
    }

    @Synchronized
    fun addStep(text: String) {
        put(1 + nextStep % STEPS, text)
        nextStep++
    }

    @Synchronized
    fun setKey(name: String, value: String?) {
        val key = name.take(50)
        var place = keyNames.indexOf(key)
        if (place < 0 && value != null) place = keyNames.indexOf(null)
        if (place < 0) return
        keyNames[place] = if (value == null) null else key
        put(1 + STEPS + place, if (value == null) "" else "$key\u0000$value")
    }

    @Synchronized
    fun content(): Content {
        val copy = ByteArray(SIZE)
        memory.duplicate().apply { position(0) }.get(copy)
        return checkNotNull(read(copy))
    }

    private fun put(slot: Int, text: String) {
        val start = slot * SLOT
        val bytes = text.take(SLOT).toByteArray()
        val length = minOf(bytes.size, SLOT - HEAD)
        memory.putInt(start, 0)
        memory.putLong(start + 4, System.currentTimeMillis())
        for (i in 0 until length) memory.put(start + HEAD + i, bytes[i])
        memory.putInt(start, length)
    }

    companion object {
        const val STEPS = 50
        const val KEYS = 20

        // Every slot: length (4), time (8), text. A length of 0 is an empty slot, and is written last.
        private const val SLOT = 512
        private const val HEAD = 12
        private const val SIZE = (1 + STEPS + KEYS) * SLOT

        fun read(file: File): Content? = try {
            read(file.readBytes())
        } catch (_: Exception) {
            null
        }

        private fun read(bytes: ByteArray): Content? {
            if (bytes.size != SIZE) return null
            val all = ByteBuffer.wrap(bytes)
            fun slot(index: Int): Step? {
                val start = index * SLOT
                val length = all.getInt(start)
                if (length !in 1..(SLOT - HEAD)) return null
                return Step(all.getLong(start + 4), String(bytes, start + HEAD, length))
            }
            val about = slot(0)?.let { About(JSONObject(it.text)) } ?: return null
            val keys = (0 until KEYS).mapNotNull { slot(1 + STEPS + it)?.text?.split('\u0000', limit = 2) }
                .filter { it.size == 2 }
                .associate { it[0] to it[1] }
            return Content(about, (1..STEPS).mapNotNull(::slot).sortedBy { it.at }, keys)
        }

        private fun About(json: JSONObject) = About(
            json.getString("id"), json.getLong("started"), json.getString("version"), json.getString("build"),
            json.text("map"), json.text("vid"), json.optBoolean("lived"), json.optBoolean("crashed"),
        )
    }
}

private fun RunFile.About.toJson() = JSONObject()
    .put("id", id).put("started", started).put("version", version).put("build", build)
    .put("map", map).put("vid", vid).put("lived", lived).put("crashed", crashed)

internal fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name).ifEmpty { null }
