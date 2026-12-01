package com.kevin.legion.service.cascade

import android.content.Context
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Answer on the engine" (engine-brain ticket 04). **The setting is the member's, on the engine**
 * (`GET`/`PUT /api/agents/brain`, debt (g)), off for everyone until he turns it on, and the same
 * on every device he signs in to. This object is only the phone's COPY of the engine's last answer,
 * so a conversation can open with no network call: [EngineBrainOpen] reads [on] once per
 * conversation, and a change applies to the next one.
 *
 * The copy is written only by [EngineBrainController], from the engine's own answer: at app start,
 * when Settings opens, when he flips the row, and over the adb door. Engine unreachable at refresh:
 * the copy keeps the last answer, and if the engine is still unreachable when a conversation opens,
 * the attach fails and the phone's own loop answers, as before.
 *
 * The key is new, so the old per-device developer switch (`answer_on_engine`) is never carried
 * over: every phone starts off until the engine says otherwise. The prefs file is excluded from
 * backups (`res/xml/backup_rules.xml`, `data_extraction_rules.xml`).
 *
 * This and the phone's own loop are the named rollback for the engine brain: both go in ticket 07,
 * once the engine has answered every turn kind for long enough.
 */
object EngineBrainSettings {
    private const val PREFS = "engine_brain"
    private const val KEY_ON = "member_answers_on_engine"
    const val ADB_METHOD = "engine_brain"
    private const val ADB_TIMEOUT_MS = 15_000L
    private const val TIMED_OUT = "The engine did not answer in time, so it is not known whether that took."

    /** The engine's last answer: true only when the engine said this member's turns are its own. */
    fun on(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)

    /** Stores the engine's answer. Only [EngineBrainController] and tests call this. */
    fun setOn(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ON, on).apply()
    }

    /**
     * The adb door's `engine_brain` method (`TestTurnProvider`, shell or root only): `on` and `off`
     * change the member's setting ON THE ENGINE, through the controller the Settings row uses;
     * anything else re-reads it. Runs on a binder thread, so blocking here is fine.
     *
     * `adb shell content call --uri content://com.kevin.legion.testturn --method engine_brain --arg on|off|status`
     */
    fun fromAdb(
        context: Context,
        arg: String?,
        controller: EngineBrainController = EngineBrainController.forContext(context),
    ): Map<String, Any> {
        val answer = runBlocking {
            withTimeoutOrNull(ADB_TIMEOUT_MS) {
                when (arg?.trim()?.lowercase()) {
                    "on" -> controller.set(true)
                    "off" -> controller.set(false)
                    else -> controller.read()
                }
            } ?: EngineBrainController.Answer(false, TIMED_OUT)
        }
        return mapOf("ok" to answer.ok, "engine_brain" to on(context), "words" to answer.words)
    }
}
