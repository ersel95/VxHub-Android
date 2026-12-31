package com.vxhub.crash

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build.VERSION_CODES
import androidx.annotation.RequiresApi

/**
 * Why Android ended the earlier runs. Everything that names [ApplicationExitInfo] is in this class: before Android 11 the
 * class does not exist, and even a cast to it in shared code throws.
 */
@RequiresApi(VERSION_CODES.R)
internal object Exits {
    private fun activities(context: Context) = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    /** Android gives the id back with the reason why this process ended. */
    fun mark(context: Context, run: String) = activities(context).setProcessStateSummary(run.toByteArray())

    fun read(context: Context, runs: List<RunFile.Content>, keep: (Report, RunFile.Content) -> Unit): Map<String, String> {
        val byId = runs.associateBy { it.about.id }
        return activities(context).getHistoricalProcessExitReasons(null, 0, 0).mapNotNull { exit ->
            val content = byId[exit.processStateSummary?.let { String(it) }] ?: return@mapNotNull null
            content.about.id to end(exit, content, keep)
        }.toMap()
    }

    private fun end(exit: ApplicationExitInfo, content: RunFile.Content, keep: (Report, RunFile.Content) -> Unit): String =
        when (exit.reason) {
            ApplicationExitInfo.REASON_ANR -> {
                val trace = attempt { exit.traceInputStream?.bufferedReader()?.useLines { AnrTrace.parse(it) } }
                if (trace != null) keep(Report("freeze", "ANR", null, exit.timestamp, trace.stacks, map = trace.map), content)
                "freeze"
            }
            ApplicationExitInfo.REASON_CRASH_NATIVE -> {
                val found = attempt { exit.traceInputStream?.use { it.readBytes() }?.let(Tombstone::parse) }
                if (found != null) keep(Report("crash", found.signal, null, exit.timestamp, found.stacks, found.images), content)
                "crash"
            }
            ApplicationExitInfo.REASON_CRASH -> "crash"
            // In the background it is how Android works, and no fault of the app.
            ApplicationExitInfo.REASON_LOW_MEMORY -> if (exit.importance <= IMPORTANCE_VISIBLE) "memory" else "clean"
            else -> "clean"
        }
}
