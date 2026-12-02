package com.kevin.legion.sync

import android.content.Context
import android.content.Intent

/**
 * Ends this process and relaunches the launcher activity fresh. A restore replaces the live database file,
 * and every in-memory cache and controller still holds state read from the old one, so nothing may run
 * against the new file in this process (#480 review 2, item 4). The restore calls [now] from inside
 * `CarDatabase.withDatabaseLock`, right after the file swap: `getDatabase` is blocked on that same lock,
 * so no reader or writer (the telemetry recorder, an outbox drain) can open Room on the restored file
 * before the process dies. Exiting the process also stops every service it hosts, the voice foreground
 * service included; the relaunch starts a clean one.
 *
 * Not a change to CarDatabase: the lock already existed for the file swap and is simply held a moment
 * longer.
 */
object AppRestart {
    /** Test seam. The default never returns; a test swaps in a recorder, since exiting would end the JVM. */
    internal val defaultRequester: (Context) -> Unit = ::relaunchAndExit
    internal var requester: (Context) -> Unit = defaultRequester

    fun now(context: Context) = requester(context)

    private fun relaunchAndExit(context: Context) {
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(intent)
        }
        // Runtime.exit, not System.exit or a return: nothing after this line may touch the replaced database.
        Runtime.getRuntime().exit(0)
    }
}
