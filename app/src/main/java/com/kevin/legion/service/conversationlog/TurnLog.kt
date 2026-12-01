package com.kevin.legion.service.conversationlog

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.kevin.legion.backend.engine.EngineConfig
import com.kevin.legion.backend.engine.EngineHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Each finished turn goes to the engine the moment it ends (issue #450, Kevin 2026-11-25: a new
 * chat asked "what did we talk about today?" knew nothing of a chat from minutes earlier, because
 * the conversation reached the engine as a 3-minute batch and memory an hour later).
 *
 * Rides the same switch as the conversation record ([ConversationLog.keepAndSend], "Keep the
 * conversation log"): off sends no turn and no end (issue #451). A forget is always sent, so a crisis conversation is
 * removed whatever the switch says now. So is a fact he asked to be remembered (issue #454): the
 * switch is about the conversation record, and "remember that X" is his own ask, which the retired
 * `remember` tool honoured whatever the switch said. Not initialised means silent: JVM tests and anything
 * before `MidnightApplication.onCreate` submit into nothing.
 *
 * Every action is stamped with the sign-in it was made under ([TurnOwner]) as it is submitted, and
 * goes only under that sign-in ([TurnSender]). Made while signed out, it has no one to go to and is
 * dropped, except a forget, which is held for the last sign-in seen. A forget is written to disk
 * here, before it is queued, so a restart cannot lose it.
 * While anything waits, the queue is tried again every [RETRY_MS], so a forget made offline goes
 * once the engine is back even if nothing more is ever said.
 */
object TurnLog {
    private const val TAG = "TURN_LOG"
    private const val PREFS = "turn_log_pending_forgets"
    private const val RETRY_MS = 60_000L

    @Volatile private var queue: Channel<QueuedTurn>? = null
    @Volatile private var signedInNow: () -> TurnOwner? = { null }
    @Volatile private var forgets: PendingForgets? = null

    /** The last sign-in an action was stamped with: a forget made signed out still goes to it. */
    @Volatile private var lastStamp: TurnOwner? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val heldNow = MutableStateFlow(0)

    /** How many actions wait for a sign-in other than the current one; the Settings line says it in words. */
    val held: StateFlow<Int> = heldNow

    @Synchronized
    fun init(context: Context) {
        if (queue != null) return
        val app = context.applicationContext
        val config = EngineConfig(app)
        val signedIn = { config.userId()?.let { TurnOwner(member = it, engine = config.baseUrl()) } }
        val store = PrefsPendingForgets(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
        val sender = TurnSender(EngineTurnTransport(EngineHttp(config)), signedIn, store)
        signedInNow = signedIn
        forgets = store
        val channel = Channel<QueuedTurn>(Channel.UNLIMITED)
        queue = channel
        scope.launch { pump(sender, channel) }
    }

    internal fun submit(action: TurnAction) {
        val channel = queue ?: return
        val alwaysSent = action is TurnAction.Forget || action is TurnAction.Remember
        val now = signedInNow()
        if (now != null) lastStamp = now
        // A forget made signed out belongs to whoever sent the turns it forgets: held for them.
        val stamp = (now ?: lastStamp?.takeIf { action is TurnAction.Forget })
            ?.takeIf { alwaysSent || ConversationLog.keepAndSend }
            ?: return
        if (action is TurnAction.Forget) forgets?.add(action.session, stamp)
        channel.trySend(QueuedTurn(action, stamp))
    }

    /** Restores unanswered forgets, then sends each action as it comes, retrying while any wait. */
    private suspend fun pump(sender: TurnSender, channel: Channel<QueuedTurn>) {
        guarded { sender.restore() }
        heldNow.value = sender.held
        while (true) {
            val next = if (sender.waiting > 0) withTimeoutOrNull(RETRY_MS) { channel.receive() } else channel.receive()
            guarded { if (next != null) sender.send(next) else sender.retry() }
            heldNow.value = sender.held
        }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        runCatching { block() }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.w(TAG, "a turn was not sent: ${it::class.simpleName}")
        }
    }
}

/** [PendingForgets] in this app's own preferences: one key per conversation, the owner as its value. */
private class PrefsPendingForgets(private val prefs: SharedPreferences) : PendingForgets {
    override fun all(): Map<String, TurnOwner> = prefs.all.mapNotNull { (session, value) ->
        val parts = (value as? String)?.split(SEPARATOR, limit = 2)
        if (parts?.size == 2) session to TurnOwner(parts[0], parts[1]) else null
    }.toMap()

    override fun add(session: String, owner: TurnOwner) {
        prefs.edit().putString(session, owner.member + SEPARATOR + owner.engine).apply()
    }

    override fun remove(session: String) {
        prefs.edit().remove(session).apply()
    }

    private companion object {
        const val SEPARATOR = "\n"
    }
}
