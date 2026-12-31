package com.vxhub.crash

import android.content.Context
import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 35])
class CrashTest {
    @get:Rule val temporary = TemporaryFolder()

    private val about = RunFile.About("r", 1, "1.2", "3")

    @Test
    fun `a run keeps its last fifty steps and its keys`() {
        val run = RunFile(temporary.root, about)
        (0 until 8).map { thread { repeat(50) { run.addStep("early") } } }.forEach { it.join() }
        repeat(50) { run.addStep("step $it") }
        run.addStep("ş".repeat(1000))
        run.addStep("")
        repeat(25) { run.setKey("k$it", "v") }
        run.setKey("k0", null)
        run.setKey("late", "in the free place")
        run.setKey("k1", "new")
        run.change { it.copy(vid = "vid", crashed = true) }
        // Read from the file while it is still mapped, as after a crash.
        val found = checkNotNull(RunFile.read(File(temporary.root, "r")))
        assertThat(found.about).isEqualTo(about.copy(vid = "vid", crashed = true))
        assertThat(found.steps.map { it.text }).contains("step 49")
        assertThat(found.steps.map { it.text }).doesNotContain("early")
        assertThat(found.steps).hasSize(49)
        assertThat(found.keys).hasSize(20)
        assertThat(found.keys).containsAtLeast("k1", "new", "late", "in the free place")
        assertThat(found.keys).doesNotContainKey("k0")
        assertThat(RunFile.read(File(temporary.root, "none"))).isNull()
        assertThat(RunFile.read(temporary.newFile("bad").apply { writeText("short") })).isNull()
    }

    @Test
    fun `the innermost cause is reported, and only known texts`() {
        val inner = IllegalStateException("For input: \"ada lovelace\"")
        inner.stackTrace = arrayOf(StackTraceElement("a.b", "c", "r8-map-id-00aabbcc", 7), StackTraceElement("java.lang.Thread", "run", "Thread.java", -2))
        val report = Report.of(RuntimeException("Unable to start activity", inner), "crash", Thread.currentThread(), emptyMap())
        assertThat(listOf(report.type, report.message, report.map)).containsExactly("java.lang.IllegalStateException", null, "00aabbcc").inOrder()
        assertThat(report.stacks.single().frames).containsExactly(Frame("a.b", "c", null, 7), Frame("java.lang.Thread", "run", "Thread.java", null)).inOrder()
        assertThat(Private.known("Attempt to invoke virtual method 'x' on a null object reference")).isEqualTo("on a null object reference")
        assertThat(Private.mask("a@b.co, 0532 123 45 67, level 12")).isEqualTo("[e-mail], [number], level 12")
    }

    @Test
    fun `causes that go in a circle end`() {
        val one = Exception("one")
        val two = Exception("two", one)
        one.initCause(two)
        assertThat(Report.of(one, "crash", Thread.currentThread(), emptyMap()).type).isEqualTo("java.lang.Exception")
    }

    @Test
    fun `a report is never over the limit`() {
        val many = List(400) { Stack("t$it".repeat(20), it == 0, List(500) { Frame("com.app.a.very.long.name.of.a.class", "method", "File.kt", 1) }) }
        val run = RunFile(temporary.root, about).content()
        val json = Report("crash", "E", null, 1, many).toJson("i", run, Device(RuntimeEnvironment.getApplication(), true))
        assertThat(json.length).isLessThan(1_000_000)
        assertThat(JSONObject(json).getJSONArray("threads").length()).isEqualTo(1)
    }

    @Test
    fun `an ANR trace becomes stacks`() {
        val text = """
            |----- pid 1 at 2026-12-31 -----
            |"Signal Catcher" daemon prio=10 tid=2 Runnable
            |  native: #00 pc 000d  /apex/libart.so (art::Dump+8)
            |  (no managed stack frames)
            |
            |"main" prio=5 tid=1 Sleeping
            |  | group="main" sCount=1
            |  at java.lang.Thread.sleep(Native method)
            |  - sleeping on <0x01> (a java.lang.Object)
            |  at a.b.c(r8-map-id-00aabbcc:4)
            |  at android.os.Handler.dispatchMessage(Handler.java:103)
            |
            |"worker" prio=5 tid=9 Waiting
            |  at java.lang.Object.wait(Object.java:405)
        """.trimMargin()
        val found = checkNotNull(AnrTrace.parse(text.lineSequence()))
        assertThat(found.map).isEqualTo("00aabbcc")
        assertThat(found.stacks.map { it.name to it.crashed }).containsExactly("main" to true, "worker" to false).inOrder()
        assertThat(found.stacks[0].frames).containsExactly(
            Frame("java.lang.Thread", "sleep"), Frame("a.b", "c", null, 4), Frame("android.os.Handler", "dispatchMessage", "Handler.java", 103),
        ).inOrder()
        assertThat(AnrTrace.parse(sequenceOf("nothing", "", "  at a.b(C:1)"))).isNull()
    }

    @Test
    fun `a tombstone becomes stacks, and a broken one nothing`() {
        fun number(value: Long) = ByteArrayOutputStream().also { out ->
            var rest = value
            while (rest > 127) { out.write((rest and 127 or 128).toInt()); rest = rest ushr 7 }
            out.write(rest.toInt())
        }.toByteArray()
        fun field(id: Int, value: Long) = number(id * 8L) + number(value)
        fun field(id: Int, value: ByteArray) = number(id * 8L + 2) + number(value.size.toLong()) + value
        val frame = field(1, 0x1234L) + field(4, "abort".toByteArray()) + field(6, "/apex/lib64/libc.so".toByteArray()) + field(8, "00aabbccdd".toByteArray())
        val thread = field(1, 77L) + field(2, "main".toByteArray()) + field(4, frame)
        val all = field(6, 77L) + field(10, field(1, 11L) + field(2, "SIGSEGV".toByteArray())) + field(16, field(1, 77L) + field(2, thread))
        val found = checkNotNull(Tombstone.parse(all))
        assertThat(found.signal).isEqualTo("SIGSEGV")
        assertThat(found.images).containsExactly(Image("libc.so", "00aabbccdd"))
        assertThat(found.stacks.single().frames).containsExactly(Frame(image = 0, offset = 0x1234, symbol = "abort"))
        for (end in all.indices) Tombstone.parse(all.copyOf(end))
        assertThat(Tombstone.parse(ByteArray(50) { -1 })).isNull()
    }

    @Test
    fun `a crash is told at the next start, and kept while the server fails`() {
        val seen = Collections.synchronizedList(mutableListOf<Pair<String, JSONObject>>())
        var status = 500
        var enabled = true
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { call ->
            seen += call.requestURI.path.substringAfterLast('/') to JSONObject(call.requestBody.reader().readText())
            val answer = """{"enabled":$enabled}""".toByteArray()
            call.sendResponseHeaders(status, answer.size.toLong())
            call.responseBody.use { it.write(answer) }
        }
        server.start()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        var passedOn = 0
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> passedOn++ }
        try {
            val context: Context = RuntimeEnvironment.getApplication()
            val options = Options("hub", "http://127.0.0.1:${server.address.port}", simulator = false)
            fun start() = Session(context, options).also { assertThat(it.begin()).isTrue() }
            fun wait(count: Int) {
                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (seen.size < count && System.nanoTime() < end) Thread.sleep(10)
                Thread.sleep(100)
                assertThat(seen.map { it.first }).hasSize(count)
            }

            val first = start()
            wait(1)
            first.run.addStep("opened a@b.co")
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), IllegalStateException("secret"))
            assertThat(passedOn).isEqualTo(1)

            Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
            start()
            wait(1 + 2)
            status = 202
            Thread.sleep(5)
            start()
            wait(3 + 4)
            assertThat(seen.drop(3).map { it.first }).containsExactly("launches", "launches", "launches", "reports").inOrder()
            assertThat(seen[3].second.has("last")).isFalse()
            assertThat(seen[4].second.getJSONObject("last").getString("end")).isEqualTo("crash")
            assertThat(seen[5].second.getJSONObject("last").getString("end")).isEqualTo("clean")
            val report = seen[6].second
            assertThat(report.getString("type")).isEqualTo("java.lang.IllegalStateException")
            assertThat(report.toString()).doesNotContain("secret")
            assertThat(report.getJSONArray("steps").getJSONObject(0).getString("text")).isEqualTo("opened [e-mail]")

            // Switched off in the panel: this run hears it, the next one obeys and still asks.
            enabled = false
            start()
            wait(8)
            val untouched = Thread.UncaughtExceptionHandler { _, _ -> }
            Thread.setDefaultUncaughtExceptionHandler(untouched)
            enabled = true
            val off = Session(context, options)
            assertThat(off.begin()).isFalse()
            assertThat(Thread.getDefaultUncaughtExceptionHandler()).isSameInstanceAs(untouched)
            off.record(IllegalStateException())
            wait(9)
            start()
            wait(10)
            assertThat(seen.drop(7).map { it.first }.toSet()).containsExactly("launches")
            assertThat(Thread.getDefaultUncaughtExceptionHandler()).isNotSameInstanceAs(untouched)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
            server.stop(0)
        }
    }
}
