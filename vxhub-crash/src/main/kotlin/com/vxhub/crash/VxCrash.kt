package com.vxhub.crash

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.annotation.RestrictTo

/**
 * Records exceptions, ANRs (Android 11+) and native crashes (Android 12+) and sends them to VxHub at the next start.
 *
 * ```
 * VxCrash.start(this, hubId = "…")   // first line of Application.onCreate
 * VxCrash.setDevice(vid)             // when VxHub knows it
 * VxCrash.log("opened the board")    // the last 50 come with a crash
 * VxCrash.setKey("theme", "dark")    // at most 20
 * VxCrash.record(error)              // an error the app has handled
 * ```
 *
 * Never pass anything a person typed. Every call may be made from any thread and never fails into the app.
 */
public object VxCrash {
    @Volatile private var session: Session? = null

    /**
     * Call it before anything that could fail. More than one call is one start. Debuggable builds record nothing unless
     * [inDebug] is true, and only the app's main process records. False: nothing is recorded.
     */
    @JvmStatic
    @JvmOverloads
    public fun start(context: Context, hubId: String, inDebug: Boolean = false): Boolean {
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debuggable && !inDebug) return false
        return start(context, Options(hubId))
    }

    /** For the proof app: another server, and not marked as an emulator's. */
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public fun startForProof(context: Context, hubId: String, server: String): Boolean =
        start(context, Options(hubId, server, simulator = false))

    @Synchronized
    internal fun start(context: Context, options: Options): Boolean {
        session?.let { return it.recording }
        if (options.hubId.isBlank()) return false
        return try {
            val app = context.applicationContext ?: context
            if (!Device.isMainProcess(app)) return false
            Session(app, options).also { session = it }.begin()
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    public fun log(text: String): Unit = quietly { it.run.addStep(text) }

    /** `null` takes the key away. */
    @JvmStatic
    public fun setKey(name: String, value: String?): Unit = quietly { it.run.setKey(name, value) }

    /** The VxHub id of this device, to find a person's crashes when they write to support, and to delete them. */
    @JvmStatic
    public fun setDevice(vid: String): Unit = quietly { it.setDevice(vid) }

    /** Listed apart from crashes. Holds the type and the stack of the error; its text only if it is a known one of the system. */
    @JvmStatic
    public fun record(error: Throwable): Unit = quietly { it.record(error) }

    private inline fun quietly(action: (Session) -> Unit) {
        try {
            session?.let(action)
        } catch (_: Throwable) {
            // Recording must never be the reason of a crash.
        }
    }
}

internal data class Options(
    val hubId: String,
    val server: String = "https://vxhub-api.volvoxmobile.com/api/v1",
    val simulator: Boolean? = null,
)
