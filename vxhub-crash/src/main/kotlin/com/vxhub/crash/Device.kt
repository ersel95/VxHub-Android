package com.vxhub.crash

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build.FINGERPRINT
import android.os.Build.HARDWARE
import android.os.Build.MODEL
import android.os.Build.VERSION
import android.os.Build.VERSION_CODES
import java.io.File

/** Facts for a report, read when asked: none of them may fail the report. */
internal class Device(private val context: Context, simulator: Boolean?) {
    val os: String = VERSION.RELEASE ?: "?"
    val model: String = MODEL ?: "?"
    val simulator: Boolean = simulator
        ?: (HARDWARE == "ranchu" || HARDWARE == "goldfish" || FINGERPRINT.orEmpty().startsWith("generic"))

    val memoryFree: Long?
        get() = attempt {
            val info = ActivityManager.MemoryInfo()
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
            info.availMem
        }
    val diskFree: Long? get() = attempt { context.noBackupFilesDir.usableSpace }

    companion object {
        fun isMainProcess(context: Context): Boolean {
            val name = if (VERSION.SDK_INT >= VERSION_CODES.P) Application.getProcessName()
            else attempt { File("/proc/self/cmdline").readText().substringBefore('\u0000') }
            return name == null || name == context.packageName
        }
    }
}

internal inline fun <T> attempt(action: () -> T): T? = try {
    action()
} catch (_: Exception) {
    null
}
