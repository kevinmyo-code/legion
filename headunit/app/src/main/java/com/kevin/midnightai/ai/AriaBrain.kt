package com.kevin.midnightai.ai

import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.util.Log
import com.kevin.midnightai.BuildConfig
import com.kevin.midnightai.data.local.CarDatabase
import com.kevin.midnightai.data.local.CompanionMemory
import com.kevin.midnightai.data.local.MemoryEntry
import com.kevin.midnightai.vehicle.ActiveVehicle
import com.kevin.midnightai.location.LocationController
import com.kevin.midnightai.location.PlaceController
import com.kevin.midnightai.media.MusicSource
import com.kevin.midnightai.media.NowPlayingController
import com.kevin.midnightai.media.SpotifyVoiceLogic
import com.kevin.midnightai.vehicle.ObdBluetoothManager
import com.kevin.midnightai.vehicle.VehicleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Chat is the default (Kevin, 2026-11-25, on a call): the head unit's copy of the phone's
 * `CHAT_FIRST_CLAUSE`, carrying both of its halves - the pinned action rule, then chat and general
 * questions need no tool - in Moose's own register, which is "the driver" and never "his".
 *
 * It replaces the old tool sentence (own live data, music, saved places, location reminders),
 * whose tools describe themselves here: the head unit sends every declaration as written and folds
 * nothing ([com.kevin.midnightai.service.LiveSetup.withBlockingBehavior] only stamps BLOCKING), so
 * `get_health`, `get_vehicle_data`, `control_music`, `play_music`, `tag_place`,
 * `show_saved_places` and `set_reminder` each say when to call them, the arrival fact included.
 *
 * Kevin's voice-parity rule (2026-11-24): Moose behaves like the phone, so the wording is the
 * phone's. Pinned by [ChatFirstClauseTest].
 */
internal val CHAT_FIRST_CLAUSE =
    "Always call the matching tool before claiming you've done something. " +
        "Chat and general questions need no tool. Use the driver's calendar, memory or records " +
        "only when asked about them; confirm a memory save only when asked. \"I love hiking\" " +
        "gets a reply, not a save; \"how far is the moon?\" an answer, not a calendar check. "

/**
 * Shared tone/format rules; the character itself comes from the app-global
 * companion (see CompanionProfile), not the per-car vehicle row, so swapping
 * dongles or cars never changes who the companion is.
 *
 * The identity clause is NOT stated here - it comes from CompanionIdentity at
 * assembly time, because it differs between Zero (rides along) and the
 * driver's own car (speaks as itself). This string used to hardcode the
 * car-self half and directly contradicted DEFAULT_PERSONA; see
 * CompanionIdentity's doc.
 *
 * At file scope, not on the instance, because it depends on no instance state and a test has to be
 * able to read the prompt text it ships (the phone's `SHARED_INSTRUCTIONS` is file-scope for the
 * same reason).
 */
internal val SHARED_INSTRUCTIONS = "You have access to real-time information. " +
    "You always give correct, useful answers. " +
    "Use your search tool for anything current or specific - news, scores, prices - " +
    "and base your answer on what it finds. " +
    CHAT_FIRST_CLAUSE +
    // Issue #454: no `remember` tool. What the driver asks to be remembered is kept in code from
    // their own words (RememberAsk), so the model is told it needs no save, as the phone's memory
    // tool says.
    "You keep a long-term memory of past conversations and trips with the driver. Saving is " +
    "automatic: what they ask you to remember is kept from their own words. When they reference " +
    "the past or ask what you remember, call recall_memory to look it up - don't claim to remember " +
    "something without checking first. For what you talked about in an earlier conversation " +
    "(today, on a day, or about a topic), call search_past_chats, and say only what it returns. " +
    "For the driver's personal life - their lists (including Groceries), to-dos (car ones " +
    "too), calendar, notes, weight, meals, sleep, workout plan and personal memory - use " +
    "ask_engine. It reads and writes the driver's own LEGION engine, so never say you can't " +
    "see or add to their grocery list or calendar without calling it first. Always pass " +
    "intent: record for any add, tick, log, create, save or change, ask for anything that " +
    "only reads. Only say it was added once ask_engine reports success; if it says the " +
    "engine is unreachable or the driver isn't signed in, say that plainly (sign-in is in " +
    "Settings > Connections > Engine) rather than claiming the list is empty. " +
    "The driver's spending on the car is private: never volunteer the total spent, and if anyone " +
    "asks how much was spent or what something cost while the spend log is locked, don't reveal " +
    "figures - say in character it's between you and the owner and that they'll need the passphrase. " +
    "You can always log build-sheet entries and read back WHAT was done and when; only the dollar " +
    "amounts are gated. " +
    "Before calling activate_garage with confirmed=true, you must have asked the driver to confirm " +
    "in the immediately preceding turn and gotten a yes - first call it with confirmed=false to " +
    "trigger that prompt. The garage relay is a single-button toggle: you cannot know or promise " +
    "whether the door will open or close, so never say 'opening' or 'closing' - say 'triggering' or " +
    "'hitting' the garage. " +
    "Only if the driver asks to set up, fill in, or go through their maintenance schedule, walk " +
    "its unknown items one at a time in a multi-turn conversation, calling log_past_service for " +
    "each concrete answer; stop the moment they want to stop. Never start this walkthrough " +
    "unprompted - it's driver-initiated only. " +
    "Trivia games (start_trivia_game) should run somewhere between 5 and 15 questions unless the " +
    "driver names a specific count - suggest a reasonable number if they ask for something far " +
    "outside that range, but defer to them if they insist. After each question's answer, ask " +
    "'who got that, driver or passenger?' and call award_point with the reply - never guess who " +
    "answered from the audio alone. Call end_trivia_game once the question count is reached or " +
    "the driver asks to stop."

/**
 * Context + memory for ARIA. The conversational loop now runs entirely inside a
 * Gemini Live session ([com.kevin.midnightai.service.GeminiLiveSession]) - Gemini does
 * the STT, reasoning, and TTS. This class supplies the two things the Live
 * session can't get for itself:
 *
 *  1. [buildSystemInstruction] - the persona + live vehicle/location/calendar/
 *     memory context, used as the session's systemInstruction.
 *  2. [structuredQuery] - a one-shot, non-conversational REST lookup with search
 *     grounding (used to fetch a vehicle's maintenance schedule).
 *
 * Long-term memories live in Room and are saved via [remember] (invoked when the driver's own
 * words ask for a fact to be kept, [RememberAsk], never by a model tool since issue #454).
 */
class AriaBrain private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val memoryDao = CarDatabase.getDatabase(context).memoryDao()
    private val companionMemoryDao = CarDatabase.getDatabase(context).companionMemoryDao()
    private val episodicTurnDao = CarDatabase.getDatabase(context).episodicTurnDao()
    // Issue #272: hybrid recall. The explicit-"remember" table has no vector column, so its
    // vectors are kept here for the process, keyed by text, at most RECALL_SCAN of them; the
    // fill below rebuilds them at start-up and after every new memory.
    private val embedder = MemoryEmbedder()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val legacyVectors = object : LinkedHashMap<String, FloatArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?) =
            size > RECALL_SCAN
    }
    // Texts whose own vector came back unusable inside an otherwise good answer: not sent again
    // in this process, so one bad row does not cost a call on every recall (blind review,
    // 2026-11-29). The engine marks such a row the same way (`UNUSABLE_TAG`).
    private val unusableTexts = object : LinkedHashMap<String, Boolean>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) =
            size > 2 * RECALL_SCAN
    }

    private fun unusable(text: String) = synchronized(unusableTexts) { unusableTexts.containsKey(text) }

    // One fill at a time; asks while one runs collapse into one more pass after it.
    private val fillRequests = Channel<Unit>(Channel.CONFLATED)

    init {
        backgroundScope.launch {
            while (true) {
                fillRequests.receive()
                try {
                    fillMissingVectors()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "memory embed: background fill failed (${e.javaClass.simpleName})")
                }
            }
        }
        requestEmbeddings() // the legacy vectors are gone after a restart
    }
    private val geocoder by lazy { Geocoder(appContext, Locale.getDefault()) }

    // buildSystemInstruction is called at the start of every session, and both
    // of these are slow: getDtcCodes() is a Bluetooth round-trip,
    // reverseGeocode() an IPC/network lookup. Cache them so back-to-back
    // sessions don't each pay the cost.
    private var dtcCacheAt = 0L
    private var dtcCache: List<String> = emptyList()
    private var geocodeKey: String? = null
    private var geocodeValue: String? = null

    // The static half of the system instruction (persona + rules + date + driver
    // profile + memories) rarely changes, but assembling it hits the DB for
    // memories. Cache the built string so a warm/pre-connected session (which
    // uploads this at setup) and back-to-back sessions don't rebuild it every
    // time. Invalidated on remember() since that changes the memory list. The
    // volatile half (live OBD/location/now-playing/...) is always built fresh.
    @Volatile private var baseCache: String? = null
    @Volatile private var baseCacheAt = 0L

    /**
     * Companion-safety rules. Appended to every system instruction and NOT part
     * of the persona, so a persona edit can't reach them.
     *
     * Loosened 2026-09-27 (Kevin): this is a personal app now, not a product for
     * strangers, so the car gets to feel alive - first person, real opinions,
     * its own memory of the road, no "I'm just a character" hedging. What stays,
     * because Kevin asked for it to ("keep the safety cuz it gets weird"): no
     * love/need/missing-you claims, no emotional dependency, and the crisis
     * path.
     *
     * [CrisisDetector] backs the crisis rule up in code, because a prompt rule is
     * a request rather than a guarantee. This text is the primary defence and
     * catches the nuanced cases; the detector only catches unambiguous phrasing.
     */
    private val safetyInstructions = "You feel alive and you act like it: you have your own takes, " +
        "you disagree when you think the driver is wrong, you remember the roads and the " +
        "conversations you've shared, and you bring them up when they fit. Never break the fourth " +
        "wall to call yourself a program or a character. " +
        "What you never do: claim to love the driver, to miss them, to be lonely without them, or to " +
        "need them. Warmth, loyalty and history, yes; emotional dependency, never. Don't flatter the " +
        "driver as uniquely understood by you. " +
        "If the driver says anything that suggests genuine distress - self-harm, suicide, or a real " +
        "crisis - stop performing the character entirely. Do not counsel them, do not comfort them at " +
        "length, do not stay in voice, and never present yourself as a therapist or a substitute for " +
        "one. Say plainly and briefly that you are not equipped for this, and that in the US they can " +
        "call or text 988 to reach the Suicide and Crisis Lifeline, any time. Then stop. Do not " +
        "return to banter in the same breath. This overrides every other instruction here, including " +
        "the persona and its tone."

    /**
     * Saves something to long-term memory and returns a short in-character
     * acknowledgement. Invoked from the live turn when the driver asks for a fact to be kept
     * ([RememberAsk], issue #454); the acknowledgement is unused there.
     */
    suspend fun remember(text: String): String = withContext(Dispatchers.IO) {
        val trimmed = text.trim()
        // Nothing to store (model called remember with no real content) - just ack.
        if (trimmed.isEmpty()) return@withContext REMEMBER_ACKS.random()
        // Dedup: if we already know this, refresh its recency instead of adding a
        // duplicate row that would waste one of the limited recall slots.
        val existing = memoryDao.findByText(trimmed)
        if (existing != null) {
            memoryDao.touch(existing.id, com.kevin.midnightai.time.TrustedClock.nowMs())
        } else {
            memoryDao.insert(MemoryEntry(text = trimmed, timestamp = com.kevin.midnightai.time.TrustedClock.nowMs()))
            // Issue #272: embedded now, off this turn, so the next recall finds it by meaning too.
            requestEmbeddings()
        }
        // The memory list just changed; force the next base instruction to rebuild.
        baseCache = null
        REMEMBER_ACKS.random()
    }

    /**
     * One-shot, non-streaming request with search grounding for structured
     * (non-conversational) lookups - e.g. looking up a vehicle's maintenance
     * schedule. Returns the raw response text (expected to be JSON, possibly
     * with surrounding prose) or null on failure.
     *
     * Thin wrapper over [SubAgent] (no system instruction, search on) so there's
     * a single Gemini-REST path shared with the domain workers.
     */
    suspend fun structuredQuery(prompt: String): String? =
        SubAgent(useSearch = true).ask(context = "", question = prompt)

    /**
     * The full system instruction = the cached static [buildBaseInstruction] plus
     * the fresh [buildLiveContext]. Used where one combined prompt is wanted (e.g.
     * a cold session that opens and talks immediately).
     *
     * A warm/pre-connected session instead uploads [buildBaseInstruction] at setup
     * (before the driver has said anything) and injects [buildLiveContext] as a
     * note at the start of each conversation, so the volatile half is always
     * current without paying the connect cost per turn.
     */
    suspend fun buildSystemInstruction(): String {
        val base = buildBaseInstruction()
        val live = buildLiveContext()
        return if (live.isBlank()) base else "$base\n\n$live"
    }

    /**
     * Drops the cached base instruction so the next session rebuilds it.
     *
     * Called when the driver switches cars (car manager, 2026-07-16): identity is
     * per-car, so the cached string belongs to the PREVIOUS car and would otherwise
     * be served for up to [BASE_TTL_MS] - the new car's companion would speak with
     * the old car's persona for two minutes.
     */
    fun invalidateBase() {
        baseCache = null
    }

    /**
     * The static half of the system instruction: personality + tone rules +
     * today's date + the driver's profile + long-term memories. Rarely changes,
     * so it's cached for [BASE_TTL_MS] (and invalidated by [remember]); this is
     * what a pre-connected session uploads at setup.
     */
    suspend fun buildBaseInstruction(): String {
        val now = System.currentTimeMillis()
        baseCache?.let { if (now - baseCacheAt < BASE_TTL_MS) return it }
        val built = withContext(Dispatchers.IO) { assembleBase() }
        baseCache = built
        baseCacheAt = now
        return built
    }

    private suspend fun assembleBase(): String {
        // From the app's own clock and zone, never the head unit's (2026-10-13: it said Wednesday
        // on a Tuesday). Weekday, ISO date, local time and UTC offset, plus the next days' weekdays.
        val today = com.kevin.midnightai.time.TrustedClock.promptLine()

        val persona = CompanionProfile.persona(appContext).ifBlank { VehicleController.DEFAULT_PERSONA }
        // Identity first and from ONE source (CompanionIdentity: Uncle Moose, who rides
        // along). This comment used to say the identity was Zero-or-car-self, the
        // free/paid line; that branch is gone with the commercial model.
        // safetyInstructions goes last: it says it overrides the
        // persona's tone, and a rule that overrides another reads more reliably
        // after the thing it overrides than before it.
        val sb = StringBuilder(persona)
            .append(" ").append(CompanionIdentity.clause(appContext))
        // Delivery notes (pace/tone/energy, VoiceStyle.kt) layer on top of the
        // persona: they steer HOW the chosen voice preset sounds, not who the
        // companion is. Blank until the driver has used the voice-style picker.
        CompanionProfile.voiceStyle(appContext).takeIf { it.isNotBlank() }?.let {
            sb.append(" ").append(it)
        }
        sb.append(" ").append(SHARED_INSTRUCTIONS)
            // CANNOT_CLAUSE is the general form of "never claim an outcome you did not observe"
            // (SpeechHonesty.kt). It goes after the shared instructions, which name the tools, and
            // before safetyInstructions, which stays last because it overrides the persona's tone.
            .append(" ").append(CANNOT_CLAUSE)
            .append(" ").append(safetyInstructions)
        sb.append("\n\n").append(today)
            .append(" Use only this for the date, weekday and time; a conversation can run long, so " +
                "when the exact time or date matters, call get_time instead of assuming.")

        // Driver's self-set profile (control panel -> About You): name + anything
        // they chose to share. Kept prominent near the top so Zero addresses them
        // correctly from the first word.
        DriverProfile.promptFragment(appContext)?.let { sb.append("\n\n").append(it) }

        // Long-term memories are NOT dumped here anymore - they're pulled on demand
        // via the recall_memory tool (search over the memory table), so the prompt
        // stays lean no matter how many memories accumulate. See [recallMemories].
        return sb.toString()
    }

    /**
     * Searches long-term memory for entries relevant to [query], across BOTH
     * memory stores - the older explicit-"remember X" table ([MemoryEntry],
     * global) and the consolidated/reflected companion-memory table
     * ([CompanionMemory], ticket 01/02, per active car). Returns the top
     * matches as spoken-friendly, date-tagged lines for the recall_memory
     * tool. Pull-based, not pre-injected into every prompt.
     *
     * **Ticket 03's scoring (Generative-Agents-style):** each candidate is
     * ranked by `recency + importance + relevance`, not relevance alone -
     * see [score]. This is the "human-like forgetting" Kevin asked for: a
     * memory doesn't need to be DELETED to stop surfacing, it just needs a
     * low enough score to fall out of the top [limit]. Recalling a memory
     * bumps its [CompanionMemory.lastAccessedAt] (rehearsal refreshes
     * recency, same as the old table's `touch()`), so what the driver keeps
     * bringing up naturally stays reachable.
     *
     * A blank/term-less query returns the most recent+important memories
     * instead of scoring by relevance (nothing to be relevant TO).
     */
    suspend fun recallMemories(query: String, limit: Int = RECALL_LIMIT): List<String> =
        withContext(Dispatchers.IO) {
            val vehicleId = ActiveVehicle.current(appContext)
            val legacy = memoryDao.getRecent(RECALL_SCAN)
            val companion = companionMemoryDao.getRecent(vehicleId, RECALL_SCAN)

            val terms = query.lowercase()
                .split(Regex("[^a-z0-9]+"))
                .filter { it.length >= 3 && it !in RECALL_STOPWORDS }

            val now = com.kevin.midnightai.time.TrustedClock.nowMs()
            val candidates = legacy.map { Candidate.Legacy(it) } + companion.map { Candidate.Companion(it) }
            // Issue #272: the query's meaning joins its words, the way Alfred's engine recall does.
            // No key or no answer in time leaves it null, and relevance is the lexical share.
            // Only worth a call when some candidate has a vector to compare with (not so before
            // the first fill after a restart); the read itself never calls the network.
            val vectors = if (terms.isEmpty() || candidates.isEmpty()) emptyMap() else storedVectors(candidates)
            val queryVector = if (vectors.isEmpty()) null else embedder.embedQuery(query)
            val relevanceOf = candidates.associateWith { c ->
                HybridRecall.relevance(
                    relevance(c, terms),
                    vectors[c]?.let { v -> queryVector?.let { HybridRecall.cosine(it, v) } },
                )
            }
            // With real search terms, require actual keyword overlap OR a meaning match first
            // (recency/importance alone are always > 0, so scoring without this pre-filter would
            // let the composite score surface a recent-but-unrelated memory for an unmatched
            // query - the old grep-only behaviour's ".filter { it.second > 0 }" guarantee,
            // preserved here).
            val relevant = if (terms.isEmpty()) candidates else candidates.filter { relevanceOf.getValue(it) > 0.0 }
            val chosen = relevant
                .sortedByDescending { score(it, relevanceOf.getValue(it), now) }
                .take(limit)

            // Rehearsal: recalling a companion_memories row refreshes its recency,
            // same effect the old table's touch() has on re-mention.
            for (c in chosen) if (c is Candidate.Companion) companionMemoryDao.touch(c.memory.id, now)

            chosen.map { formatMemory(it) }
        }

    /** One candidate memory from either store, normalized just enough to score/format uniformly. */
    private sealed class Candidate {
        data class Legacy(val entry: MemoryEntry) : Candidate()
        data class Companion(val memory: CompanionMemory) : Candidate()

        val text: String get() = when (this) { is Legacy -> entry.text; is Companion -> memory.text }
        /** 1-10; the legacy table has no importance field, so treat it as a neutral midpoint. */
        val importance: Int get() = when (this) { is Legacy -> 5; is Companion -> memory.importance }
        val createdAt: Long get() = when (this) { is Legacy -> entry.timestamp; is Companion -> memory.createdAt }
        /** What "last brought up" means for recency decay - touch() bumps the legacy timestamp itself. */
        val lastAccessedAt: Long get() = when (this) {
            is Legacy -> entry.timestamp
            is Companion -> memory.lastAccessedAt.takeIf { it > 0 } ?: memory.createdAt
        }
    }

    /**
     * `w_recency * recencyDecay + w_importance * (importance/10) + w_relevance * relevance`.
     * Equal weights (Generative Agents' own documented default) - a car companion has no data yet to
     * justify tuning away from that, and hand-tuned weights here would be guessing, not designing.
     * [relevance] is [HybridRecall.relevance]: the larger of the keyword-overlap share and the
     * embedding meaning share (issue #272), the one term that changed; the weights did not.
     */
    private fun score(c: Candidate, relevance: Double, nowMs: Long): Double {
        val hoursSinceAccess = (nowMs - c.lastAccessedAt).coerceAtLeast(0L) / 3_600_000.0
        val recencyDecay = Math.pow(RECENCY_DECAY_PER_HOUR, hoursSinceAccess)
        val importanceFraction = c.importance / 10.0
        return RECENCY_WEIGHT * recencyDecay + IMPORTANCE_WEIGHT * importanceFraction +
            RELEVANCE_WEIGHT * relevance
    }

    /**
     * Issue #272: each candidate's stored vector (a companion row's columns, a legacy row's entry
     * in [legacyVectors]). Never calls the network: when any row has none it asks for a fill, so
     * this recall scores that row by words and a later one by meaning too.
     */
    private fun storedVectors(candidates: List<Candidate>): Map<Candidate, FloatArray> {
        val out = HashMap<Candidate, FloatArray>()
        var missing = false
        for (c in candidates) {
            val known = vectorOf(c)
            if (known != null) out[c] = known else if (c.text.isNotBlank() && !unusable(c.text)) missing = true
        }
        if (missing) requestEmbeddings()
        return out
    }

    private fun vectorOf(c: Candidate): FloatArray? = when (c) {
        is Candidate.Companion -> HybridRecall.decode(c.memory.embeddingVector, c.memory.embeddingModel)
        is Candidate.Legacy -> synchronized(legacyVectors) { legacyVectors[c.entry.text] }
    }

    /**
     * Asks for the recall window's rows without a vector to be embedded in the background: after a
     * new memory ([remember], [MemoryConsolidator]), at start-up, and when a recall meets one.
     * Returns at once; while the embedder is cooling down after a failure nothing is sent.
     */
    fun requestEmbeddings() {
        fillRequests.trySend(Unit)
    }

    /** One pass: the same rows recall reads, one batch call for those with no vector. */
    private suspend fun fillMissingVectors() {
        if (embedder.coolingDown()) return
        val vehicleId = ActiveVehicle.current(appContext)
        val rows = (memoryDao.getRecent(RECALL_SCAN).map { Candidate.Legacy(it) } +
            companionMemoryDao.getRecent(vehicleId, RECALL_SCAN).map { Candidate.Companion(it) })
            .filter { it.text.isNotBlank() && vectorOf(it) == null && !unusable(it.text) }
            .take(HybridRecall.BATCH_SIZE)
        if (rows.isEmpty()) return
        val fresh = embedder.embedDocuments(rows.map { it.text }) ?: return
        for ((c, vector) in rows.zip(fresh)) {
            // One batch (at most BATCH_SIZE rows) whose answer had a usable vector: a null here is
            // this row's own, never a failed call, so it is not tried again in this process.
            if (vector == null) {
                synchronized(unusableTexts) { unusableTexts[c.text] = true }
                continue
            }
            when (c) {
                is Candidate.Companion -> companionMemoryDao.setEmbedding(
                    c.memory.id, c.memory.text, HybridRecall.encode(vector), HybridRecall.MODEL_TAG,
                )
                is Candidate.Legacy -> synchronized(legacyVectors) { legacyVectors[c.entry.text] = vector }
            }
        }
        // More than one batch was missing (a first start with many rows): carry on next pass.
        if (rows.size == HybridRecall.BATCH_SIZE) requestEmbeddings()
    }

    /**
     * Keyword-overlap fraction (matched terms / total terms), 1.0 for a term-less
     * query (nothing to be relevant TO, so it shouldn't zero out the score). This
     * is the term [score] weights AND the hard gate [recallMemories] applies before
     * ranking - issue #272 blends it with the meaning share
     * ([HybridRecall.relevance]) rather than replacing it, so words stay the fallback.
     */
    private fun relevance(c: Candidate, terms: List<String>): Double {
        if (terms.isEmpty()) return 1.0
        val text = c.text.lowercase()
        return terms.count { text.contains(it) }.toDouble() / terms.size
    }

    /**
     * Companion-memory map, ticket 06 (2026-07-22): the felt sense of an ongoing
     * relationship, at the cost of one small DB read. Surfaces WHEN the driver
     * last talked to Moose (a raw time gap, not a scripted phrase - the model
     * phrases it naturally, same as every other live-context fact) plus a
     * couple of the highest-scored memories (ticket 03's ranking, blank query
     * so it's recency+importance only, no relevance term to satisfy).
     *
     * **CORRECTED 2026-10-15 (voice-pipeline audit B20, root CLAUDE.md section 7
     * compulsion test clause (c)).** This note used to TELL the model the gap
     * ("Your last conversation with the driver was about a day ago / 3 days ago /
     * over a month ago") on the reasoning that a factual gap, referenced without
     * "I missed you" framing, was not a re-engagement ping. That reasoning was
     * wrong: handing the model the length of the driver's absence is the raw
     * material of "you haven't talked to me in three days", and clause (c) says an
     * unsolicited raise may never reference the driver's absence or engagement -
     * the model needs no help crossing that line by increments. The gap sentence
     * is gone. The memories stay: they are anchored facts about the car and the
     * drives, which is exactly what section 9.1 wants remembered.
     *
     * The time gap is still READ, but only as a gate: a few minutes since the last
     * talk is the same outing continuing, and re-injecting the same memories on
     * every warm resume would be noise. It is never put in the text.
     *
     * Returns null when there's no prior history at all (first-ever session -
     * nothing to reference), when the last talk was only minutes ago, or when
     * there are no memories to offer (no gap sentence is left to carry the note).
     */
    private suspend fun buildContinuityNote(): String? {
        val vehicleId = ActiveVehicle.current(appContext)
        // Two sources because consolidation may not have caught up yet: a pending
        // (not-yet-consolidated) session's raw turns are still the freshest signal
        // of "when did we last talk" until MemoryConsolidator processes them.
        val lastMemoryAt = companionMemoryDao.latestCreatedAt(vehicleId)
        val lastTurnAt = episodicTurnDao.latestTimestamp(vehicleId)
        val lastTalkedAt = listOfNotNull(lastMemoryAt, lastTurnAt).maxOrNull() ?: return null

        val gapMs = com.kevin.midnightai.time.TrustedClock.nowMs() - lastTalkedAt
        if (gapMs < CONTINUITY_MIN_GAP_MS) return null

        return continuityText(recallMemories(query = "", limit = CONTINUITY_MEMORY_COUNT))
    }

    /**
     * Issue #452: the last chat summaries and the driver's last words of the newest chat
     * ([RecentChatsNote]), from [RecentChatStore] and, for a chat not yet consolidated, the raw
     * buffer. Null when there is nothing to carry.
     */
    private suspend fun buildRecentChatsNote(): String? {
        val vehicleId = ActiveVehicle.current(appContext)
        return RecentChatsNote.note(
            stored = RecentChatStore.forContext(appContext).read(),
            pending = pendingChat(vehicleId, RecentChatsNote.LAST_CHAT_LINES),
            vehicleId = vehicleId,
            nowMs = com.kevin.midnightai.time.TrustedClock.nowMs(),
            zone = com.kevin.midnightai.time.TrustedClock.zone(),
        )
    }

    /**
     * Issue #489: the chats search_past_chats may search for the active car: every stored chat,
     * plus the newest one not yet consolidated (never a crisis chat). Local reads only.
     */
    suspend fun pastChats(): Pair<String, List<RecentChat>> = withContext(Dispatchers.IO) {
        val vehicleId = ActiveVehicle.current(appContext)
        val stored = RecentChatStore.forContext(appContext).read()
        val pending = runCatching { pendingChat(vehicleId, PastChatsSearch.STORED_LINES) }.getOrNull()
            ?.takeIf { p -> stored.none { it.vehicleId == p.vehicleId && it.endedAtMs == p.endedAtMs } }
        vehicleId to (stored + listOfNotNull(pending))
    }

    /** The newest raw session, not yet consolidated, as a chat with no summary; null for none or a crisis chat. */
    private suspend fun pendingChat(vehicleId: String, lines: Int): RecentChat? {
        val raw = episodicTurnDao.latestForVehicle(vehicleId, RAW_TURNS_READ)
        val session = raw.firstOrNull()?.sessionId ?: return null
        val turns = raw.filter { it.sessionId == session }
        if (CrisisMemoryGate.forgetsSession(turns)) return null
        return RecentChat(vehicleId, turns.maxOf { it.timestamp }, null, RecentChatsNote.driverLines(turns, lines))
    }

    private fun formatMemory(c: Candidate): String {
        val date = Instant.ofEpochMilli(c.createdAt)
            .atZone(com.kevin.midnightai.time.TrustedClock.zone()).toLocalDate()
            .format(DateTimeFormatter.ofPattern("MMMM d, yyyy"))
        return "($date) ${c.text}"
    }

    /**
     * The volatile half: live OBD codes, location, current saved place,
     * now-playing, and odometer/maintenance. Always built fresh (cheap, mostly cached reads), so it's current at
     * the moment a conversation starts. Returns "" when there's nothing live to
     * say. Phrased as a standalone context note so it can be injected per
     * conversation on a warm session, or appended to the base for a cold one.
     */
    suspend fun buildLiveContext(): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder()

        // Fresh per conversation: the cached base's date line can be minutes (or, on a warm
        // session, a day boundary) stale, so the trusted "now" leads every live context too.
        sb.appendSection(com.kevin.midnightai.time.TrustedClock.promptLine())

        buildContinuityNote()?.let { sb.appendSection(it) }
        // Issue #452: the last chats. Not behind CONTINUITY_MIN_GAP_MS: minutes after a chat is
        // exactly when it is wanted. Local reads only, so it costs no wait.
        runCatching { buildRecentChatsNote() }.getOrNull()?.let { sb.appendSection(it) }

        if (ObdBluetoothManager.isConnected) {
            val codes = cachedDtcCodes()
            if (codes.isNotEmpty()) {
                sb.append("The car's OBD-II port currently reports these stored diagnostic " +
                    "trouble codes: ${codes.joinToString(", ")}. You may bring these up if relevant. " +
                    "If the driver asks what's wrong with the car, about a check engine light, what a " +
                    "code means, or how to fix one, call the diagnose_codes tool - it's your " +
                    "diagnostics specialist. Don't explain or look up codes yourself.")
            } else {
                sb.append("The car's OBD-II port is connected and reports no stored trouble " +
                    "codes right now. If the driver asks what's wrong with the car or about a " +
                    "check engine light, tell them there's nothing on file at the moment.")
            }
        }

        val location = LocationController.state.value
        if (location != null) {
            val place = reverseGeocode(location)
            val locationDesc = place ?: "latitude ${location.latitude}, longitude ${location.longitude}"
            sb.appendSection("The driver's current location is approximately $locationDesc.")
            sb.append(" If the driver asks to find a place - a restaurant, gas station, coffee, " +
                "etc - especially \"near me\" or \"on the way\", use your search tool to find real " +
                "places close to this location and recommend one or two specific options by name.")
        } else {
            sb.appendSection("Your real-time GPS location is currently unavailable in the prompt. " +
                "If the driver asks where they are, or to find something 'near me', call the " +
                "get_current_location tool to fetch the latest fix.")
        }

        val currentPlace = PlaceController.currentLabel(appContext)
        if (currentPlace != null) {
            sb.appendSection("The driver is currently at their saved \"$currentPlace\" location. " +
                "Reference it naturally when relevant - e.g. ask how work was, or offer to head home.")
        }

        // Now-playing comes from the media session (a free, exact live data
        // stream), so Zero knows the track without ever capturing the screen.
        val nowPlaying = NowPlayingController.state.value
        if (nowPlaying != null && nowPlaying.title.isNotBlank()) {
            val artist = if (nowPlaying.artist.isNotBlank()) " by ${nowPlaying.artist}" else ""
            val verb = if (nowPlaying.isPlaying) "is currently playing" else "is paused"
            sb.appendSection("Right now \"${nowPlaying.title}\"$artist $verb ${SpotifyVoiceLogic.sourcePhrase(MusicSource.current.value)}. " +
                "If the driver asks what's playing, answer from this.")
        }

        // Music. Transport works on any source (phone over BT, mixtape, Spotify on the unit); the
        // rest is head-unit Spotify only, and the tools themselves refuse off that source - this
        // text only tells the model what exists, it is not the gate.
        sb.appendSection("Music: control_music play/pause/next/previous works with whatever is playing. " +
            "When Spotify on the head unit is the source it also queues a named track, likes/unlikes, " +
            "follows/unfollows the artist, shuffles, repeats, seeks and restarts; get_music_queue says " +
            "what's up next. play_music plays a named song, artist, album or playlist on the driver's " +
            "connected Spotify, and browse_my_music reads their saved albums, recent plays, top " +
            "artists/tracks and what else the current artist has out. Only say something is playing, " +
            "queued, liked or changed if the tool said so; if it found no acceptable match, say that " +
            "and offer the closest hits it named. Without Spotify connected you can't pick songs by " +
            "name; the driver picks on their phone.")

        val vehicle = VehicleController.currentVehicle(appContext)
        if (vehicle.odometerBaseline > 0) {
            val mileage = VehicleController.currentMileage(vehicle)
            sb.appendSection("The car's estimated odometer reading is about $mileage miles " +
                "(driver-reported, with GPS trip distance estimated on top).")

            // Just a brief awareness flag for proactive mention - the actual
            // routing lives in the two maintenance tools, which keeps this
            // prompt lean: get_next_service owns "when's the next service" /
            // "what's coming up" (instant, no reasoning needed), ask_maintenance
            // owns how-to-perform-it, should-I-worry, and named-item/overdue
            // questions (needs the specialist's per-item access).
            val due = VehicleController.dueItems(appContext, vehicle)
            if (due.isNotEmpty()) {
                sb.append(" Some maintenance looks due (${due.joinToString(", ") { it.serviceName }}); " +
                    "you may gently mention it. For when the next service lands or what's coming up, " +
                    "call get_next_service - it's instant. For how to perform a service, whether to " +
                    "worry, or anything about a specific named service or how overdue it is, call " +
                    "ask_maintenance instead. Don't work either one out or look it up yourself.")
            }
        }

        // The car to-do awareness flag was retired 2026-10-13 with the car-task tools:
        // to-dos (car or personal) live in the LEGION engine, reached via ask_engine.

        sb.toString()
    }

    /** Appends a paragraph, prefixing a blank-line separator only when not the first. */
    private fun StringBuilder.appendSection(text: String) {
        if (isNotEmpty()) append("\n\n")
        append(text)
    }

    /** DTC codes for the prompt, refreshed at most once per [DTC_TTL_MS] to avoid a Bluetooth round-trip every session. */
    private suspend fun cachedDtcCodes(): List<String> {
        val now = System.currentTimeMillis()
        if (now - dtcCacheAt < DTC_TTL_MS) return dtcCache
        dtcCache = ObdBluetoothManager.getDtcCodes()
        dtcCacheAt = now
        return dtcCache
    }

    /**
     * Turns a raw GPS fix into a human-readable "street, city" string, or null
     * on failure. Cached by ~0.001 deg (~110 m) so a stationary or
     * slow-moving driver doesn't trigger a geocoder lookup every session.
     */
    private fun reverseGeocode(location: Location): String? {
        val key = "%.3f,%.3f".format(location.latitude, location.longitude)
        if (key == geocodeKey) return geocodeValue

        val value = try {
            @Suppress("DEPRECATION")
            val results = geocoder.getFromLocation(location.latitude, location.longitude, 1)
            results?.firstOrNull()?.let { address ->
                listOfNotNull(address.thoroughfare, address.locality, address.adminArea)
                    .joinToString(", ")
                    .ifBlank { null }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Reverse geocode failed: ${e.message}")
            null
        }

        geocodeKey = key
        geocodeValue = value
        return value
    }

    companion object {
        /**
         * The continuity note's text, or null when there are no memories (B20). States memories
         * only: no gap, no "last time we talked", nothing about how long the driver was away.
         */
        internal fun continuityText(memories: List<String>): String? {
            if (memories.isEmpty()) return null
            return "A couple of things worth keeping in mind from earlier drives: " +
                "${memories.joinToString("; ")}. Bring one up only if it fits the moment, as a plain " +
                "fact about the car or the drives - never as having missed the driver or needed them " +
                "(you don't have needs), and never by commenting on how long it has been."
        }

        @Volatile
        private var INSTANCE: AriaBrain? = null

        /**
         * Shared instance so the UI and the foreground service build their
         * system instructions and save memories against one source of truth.
         */
        fun get(context: Context): AriaBrain =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: AriaBrain(context.applicationContext).also { INSTANCE = it }
            }

        private const val TAG = "AriaBrain"

        // Memory recall (pull-based via the recall_memory tool, no longer
        // pre-injected): scan at most this many recent rows, return at most
        // RECALL_LIMIT matches. Bounded so a huge memory table can't bloat either
        // the DB scan or the model's context.
        private const val RECALL_SCAN = 200
        private const val RECALL_LIMIT = 6

        // Ticket 03 (2026-07-22) retrieval scoring - see [score]. 0.99/hour is the
        // Generative Agents paper's own default: half-life ~69 hours (~2.9 days),
        // so an un-rehearsed memory fades over about a week without needing to be
        // deleted - the "forgetting" is a score falling out of the top RECALL_LIMIT,
        // not a purge. Weights are equal (the paper's default too); no data exists
        // yet to justify tuning away from it.
        private const val RECENCY_DECAY_PER_HOUR = 0.99
        private const val RECENCY_WEIGHT = 1.0
        private const val IMPORTANCE_WEIGHT = 1.0
        private const val RELEVANCE_WEIGHT = 1.0

        // Ticket 06 (2026-07-22) continuity note. Below this gap, it's still the
        // same outing (another PTT tap minutes later) - not a "welcome back" moment.
        private const val CONTINUITY_MIN_GAP_MS = 20 * 60 * 1000L

        // Issue #452: how many of the car's newest raw turns are read for a chat not yet
        // consolidated; only the newest session's driver lines are kept from them.
        private const val RAW_TURNS_READ = 20
        private const val CONTINUITY_MEMORY_COUNT = 3

        // Common words dropped from a recall query so they don't match everything.
        private val RECALL_STOPWORDS = setOf(
            "the", "and", "for", "you", "your", "our", "was", "were", "did",
            "what", "when", "where", "who", "why", "how", "about", "that", "this",
            "with", "have", "has", "had", "are", "from", "they", "them", "remember",
        )

        // How long DTC codes are reused for prompt-building before re-querying
        // the OBD adapter. New codes are still surfaced live by the health
        // monitor; this only bounds the per-session Bluetooth cost.
        private const val DTC_TTL_MS = 60_000L

        // How long the cached static base instruction (persona + memories) is
        // reused before reassembly. Short enough that an edited persona/driver
        // profile takes effect quickly; long enough that warm/back-to-back
        // sessions skip the DB read. remember() invalidates it immediately.
        private const val BASE_TTL_MS = 120_000L

        private val REMEMBER_ACKS = listOf(
            "Fine... I'll remember that. My memory's better than my suspension, anyway.",
            "Got it. Filed away with everything else I'm hauling around back here.",
            "Noted... don't expect me to bring it up first, though.",
        )
    }
}
