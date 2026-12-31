package com.vxhub.crash.proof

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.system.Os
import android.system.OsConstants
import com.vxhub.crash.VxCrash
import kotlin.concurrent.thread

/** `--es server <url> --es hub <id>`; `--es crash <kind>` dies one second later, and the next start sends the report. */
class ProofActivity : Activity() {
    @SuppressLint("RestrictedApi")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val server = intent.getStringExtra("server") ?: return
        val hub = intent.getStringExtra("hub") ?: return
        VxCrash.startForProof(this, hub, server)
        VxCrash.setDevice("22222222-2222-4222-8222-222222222222")
        VxCrash.setKey("theme", "dark")
        val kind = intent.getStringExtra("crash") ?: return
        VxCrash.log("about to crash: $kind")
        if (kind == "early") Crasher.main(null)
        Handler(Looper.getMainLooper()).postDelayed({ Crasher.run(kind) }, 1000)
    }
}

object Crasher {
    fun run(kind: String) {
        when (kind) {
            "main" -> main(null)
            "thread" -> thread { other(listOf(1, 2, 3)) }
            "overflow" -> overflow(1)
            "memory" -> memory()
            "anr" -> anr()
            "native" -> native()
            "error" -> VxCrash.record(IllegalStateException("made on purpose")) // CRASH error
        }
    }

    fun main(nothing: String?) {
        println(nothing!!.length) // CRASH main
    }

    private fun other(numbers: List<Int>) {
        println(numbers[numbers.size + 4]) // CRASH thread
    }

    private fun overflow(n: Int): Int = overflow(n + 1) + n // CRASH overflow

    private fun memory() {
        val all = mutableListOf<ByteArray>()
        while (true) all += ByteArray(50_000_000) // CRASH memory
    }

    private fun anr() {
        while (true) Thread.sleep(100) // CRASH anr
    }

    private fun native() {
        Os.kill(Process.myPid(), OsConstants.SIGSEGV) // CRASH native
    }
}
