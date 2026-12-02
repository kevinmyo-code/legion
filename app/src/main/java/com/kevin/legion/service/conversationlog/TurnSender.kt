package com.kevin.legion.service.conversationlog

import com.kevin.legion.backend.engine.EngineFailure
import com.kevin.legion.backend.engine.EngineHttp
import com.kevin.legion.backend.engine.EngineHttpException
import java.net.URLEncoder
import kotlinx.serialization.json.Json

/** How one send went: kept off the queue ([SENT], [DROP]) or left at its head for the next try. */
internal enum class TurnSendResult { SENT, DROP, RETRY }

/** The engine calls [TurnSender] makes, transport-neutral so a test needs no network. */
internal interface TurnTransport {
    suspend fun save(json: String): TurnSendResult
    suspend fun forget(session: String): TurnSendResult

    /** Issue #451: a conversation ended; the engine summarizes it before it answers. */
    suspend fun end(json: String): TurnSendResult

    /** Issue #454: a fact he asked to be remembered becomes one of his memories. */
    suspend fun remember(json: String): TurnSendResult
}

/** The engine sign-in an action was made under: the member and the engine they signed in to. */
internal data class TurnOwner(val member: String, val engine: String)

/** One action and the sign-in it was made under, stamped when it was made, never when it is sent. */
internal data class QueuedTurn(val action: TurnAction, val owner: TurnOwner)

/**
 * Crisis forgets that have not reached the engine yet, kept on disk so an app restart cannot lose
 * one: a forget that never arrives leaves the conversation it should have removed summarized,
 * loaded into the next chat and searchable. Written when the forget is made, removed only once
 * the engine has carried it out.
 */
internal interface PendingForgets {
    fun all(): Map<String, TurnOwner>
    fun add(session: String, owner: TurnOwner)
    fun remove(session: String)
}

/**
 * Sends each [QueuedTurn] in order, one at a time. A turn that could not go (offline, the engine
 * down, no sign-in yet) stays queued and goes before the next one; a refusal the engine gave in
 * words is dropped, never retried. A forget first removes any queued save or end of the same
 * conversation, so nothing it forgets can arrive after it. An end goes in order behind its
 * conversation's turns, so the engine summarizes all of them.
 *
 * **Whose it is.** Each action goes only under the sign-in it was made under ([signedIn] equal to
 * its [QueuedTurn.owner]). One made under another member, or another engine, is held: never sent
 * under this sign-in, kept until its own signs in again ([held]). Sending it here would make one
 * member's words another's turns, summaries and memories.
 *
 * **Forgets are durable.** [forgets] holds every forget until the engine carries it out, the bounded
 * queue never evicts one, and [restore] queues them again after an app restart. Everything else
 * lives in memory only: the conversation record ([ConversationLog]) is still the durable path.
 */
internal class TurnSender(
    private val transport: TurnTransport,
    private val signedIn: () -> TurnOwner?,
    private val forgets: PendingForgets = NO_FORGETS,
    private val maxPending: Int = MAX_PENDING,
) {
    private val pending = ArrayList<QueuedTurn>()

    val waiting: Int get() = pending.size

    /** Queued actions made under a sign-in other than the current one: held, never sent here. */
    val held: Int get() = signedIn().let { now -> pending.count { it.owner != now } }

    suspend fun send(item: QueuedTurn) {
        enqueue(item)
        drain()
    }

    /** After a restart: every forget the engine never answered goes back on the queue. */
    suspend fun restore() {
        for ((session, owner) in forgets.all()) enqueue(QueuedTurn(TurnAction.Forget(session), owner))
        drain()
    }

    /** Tries the queue again with nothing new to add (the periodic retry). */
    suspend fun retry() = drain()

    private fun enqueue(item: QueuedTurn) {
        val action = item.action
        if (action is TurnAction.Forget) {
            pending.removeAll { it.action !is TurnAction.Forget && it.action.session == action.session }
            if (pending.any { it == item }) return
        }
        pending.add(item)
        while (pending.size > maxPending) {
            val oldest = pending.indexOfFirst { it.action !is TurnAction.Forget }
            if (oldest < 0) break
            pending.removeAt(oldest)
        }
    }

    private suspend fun drain() {
        var i = 0
        while (i < pending.size) {
            val item = pending[i]
            // Read per item: a sign-out and sign-in during a drain must not send the rest as another.
            if (item.owner == signedIn()) {
                val result = sendOne(item)
                if (result == TurnSendResult.RETRY) return
                pending.removeAt(i)
                // Only a forget the engine carried out leaves the disk; a refused one (an engine
                // without the route) is tried again at the next start.
                if (item.action is TurnAction.Forget && result == TurnSendResult.SENT) {
                    forgets.remove(item.action.session)
                }
            } else {
                i++
            }
        }
    }

    private suspend fun sendOne(item: QueuedTurn): TurnSendResult = when (val action = item.action) {
        is TurnAction.Save -> {
            // The claim of whose turn it is: the engine refuses one without it, or with another's.
            val body = action.body.copy(member = item.owner.member)
            transport.save(turnJson.encodeToString(TurnBody.serializer(), body))
        }
        is TurnAction.Forget -> transport.forget(action.session)
        is TurnAction.End -> transport.end(turnJson.encodeToString(EndBody.serializer(), action.body))
        is TurnAction.Remember ->
            transport.remember(turnJson.encodeToString(RememberBody.serializer(), action.body))
    }

    companion object {
        const val MAX_PENDING = 50

        private val NO_FORGETS = object : PendingForgets {
            override fun all(): Map<String, TurnOwner> = emptyMap()
            override fun add(session: String, owner: TurnOwner) = Unit
            override fun remove(session: String) = Unit
        }
    }
}

internal val turnJson = Json { encodeDefaults = true }

/** Production [TurnTransport]: the phone's engine sign-in through [EngineHttp]. */
internal class EngineTurnTransport(private val http: EngineHttp) : TurnTransport {
    override suspend fun save(json: String): TurnSendResult = classify(http.post(PATH, json))

    override suspend fun forget(session: String): TurnSendResult =
        classify(http.delete("$PATH?session=${URLEncoder.encode(session, "UTF-8")}"))

    override suspend fun end(json: String): TurnSendResult = classify(http.post(END_PATH, json))

    override suspend fun remember(json: String): TurnSendResult = classify(http.post(MEMORIES_PATH, json))

    private fun classify(result: Result<*>): TurnSendResult =
        result.fold(onSuccess = { TurnSendResult.SENT }, onFailure = { resultOf(it) })

    companion object {
        const val PATH = "/api/member-memories/turns"
        const val END_PATH = "/api/member-memories/turns/end"
        const val MEMORIES_PATH = "/api/member-memories/"
        private const val UNAUTHORIZED = 401
        private const val TIMEOUT = 408
        private const val TOO_MANY = 429
        private val CLIENT_ERROR = 400..499

        /** Not reachable, not signed in yet, or the engine failed on its side: try again later. */
        fun resultOf(e: Throwable): TurnSendResult = when (val failure = (e as? EngineHttpException)?.failure) {
            is EngineFailure.Unreachable -> TurnSendResult.RETRY
            is EngineFailure.Unauthorized ->
                if (failure.status == UNAUTHORIZED) TurnSendResult.RETRY else TurnSendResult.DROP
            is EngineFailure.Refused -> when (failure.status) {
                TIMEOUT, TOO_MANY -> TurnSendResult.RETRY
                in CLIENT_ERROR -> TurnSendResult.DROP
                else -> TurnSendResult.RETRY
            }
            is EngineFailure.Malformed -> TurnSendResult.DROP
            null -> TurnSendResult.RETRY
        }
    }
}
