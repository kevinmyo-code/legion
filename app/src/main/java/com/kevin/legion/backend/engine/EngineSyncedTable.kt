package com.kevin.legion.backend.engine

import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The JSON shape every Phase 5 backend in this package encodes and decodes with.
 *
 * `explicitNulls = true` is the load-bearing setting and it is the same one
 * [DjangoEventsBackend]/[DjangoChecklistsBackend] already use, for the same reason their own DTO
 * doc comments spell out: a nullable property left off the wire is a field DRF never sees, and on
 * the `PUT` this file drives that means the value ALREADY STORED survives a caller asking for it
 * to be cleared. Every writable column goes out on every write, nulls included, which is what
 * reproduces the whole-row-replace semantics `BodyweightLogFields` and its twelve siblings promise.
 *
 * `ignoreUnknownKeys = true` because DRF renders `id`, `provenance` and `created_at` on every row
 * and only some of the `Remote*` shapes carry them.
 */
internal val engineSyncedJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
}

/**
 * `GET <table>/`'s envelope - `{"results": [...], "next": <iso or null>}` (`server/api/sync.py`'s
 * `paginate_since`). [next] is the LAST row's own `updated_at` when a full 500-row page came back,
 * and null when this was the last page.
 *
 * Generic rather than one copy per table: `EnginePage.serializer(rowSerializer)` builds the
 * concrete serializer at each call site, so thirteen tables share one envelope declaration.
 */
@Serializable
internal data class EnginePage<ROW>(
    val results: List<ROW> = emptyList(),
    val next: String? = null,
    /** The last row's server id on a full page (`api/sync.paginate_keyset`), handed back as
     * `?after=` beside `?since=<next>` so a page of rows sharing ONE timestamp cannot re-serve
     * itself. Absent from an engine that predates it, in which case [EngineSyncedTable] sends only
     * `since`, exactly as before. */
    @kotlinx.serialization.SerialName("next_after") val nextAfter: String? = null,
)

/**
 * Every row a full read returned, and whether the read actually reached the last page.
 *
 * [complete] is false when the loop stopped for any reason other than the engine saying `next:
 * null`: a page that repeated its own cursor (an engine without the keyset tiebreak, holding more
 * than one page of rows on one timestamp) or the [EngineSyncedTable] page cap. **A caller that
 * treats "not in this list" as "deleted" must check it** - an incomplete read is not evidence that
 * anything is gone.
 */
internal data class EngineFetch<ROW>(
    val rows: List<ROW>,
    val complete: Boolean,
    /** The first page's ETag, when the engine sent one. */
    val etag: String? = null,
    /** True when the engine answered 304 to the caller's `If-None-Match`: nothing changed, [rows]
     * is empty and says nothing about what the table holds. */
    val notModified: Boolean = false,
)

/**
 * One table on the Django engine's generic synced shape (`server/api/synced.py`'s
 * `SyncedModelViewSet`), which is the shape thirteen of its tables share: places, voice notes, the
 * eight body tables and the three memory ones.
 *
 * The four routes, quoting that module's own summary of what each replaces on the phone:
 *
 * - `GET <table>/?since=<iso>` replaces `fetchChanged*Since`: **tombstones included**, ordered by
 *   `updated_at`, 500 rows per page with a `next` cursor.
 * - `GET <table>/?active=1` replaces `fetchActive*`: the same feed narrowed to `deleted_at is null`.
 * - `PUT <table>/<identity>/` replaces `upsert*(originGuid, fields)`: idempotent, 200 whether it
 *   inserted or updated.
 * - `DELETE <table>/<identity>/` replaces `softDelete*(originGuid)`: sets the tombstone, 204,
 *   idempotent. Never a hard delete.
 *
 * **Why this exists rather than thirteen hand-written page loops.** [DjangoEventsBackend] owns its
 * own `fetchPagesSince` because `/api/events` predates this generic shape and answers a
 * hand-written view; every table below it answers one view class, so the loop, the cursor rule and
 * the identity encoding live once here. That is not tidying - a page loop copied thirteen times is
 * thirteen chances to get the "stop when `next` repeats" guard wrong, and the guard is what stops
 * a whole page sharing one `updated_at` from serving itself forever (`api/synced.py`'s `list`
 * documents that limit in its own words).
 *
 * **`/api/changes?aspects=` is deliberately NOT what this uses**, even though all four aspects
 * appear there. `server/api/changes.py` says why in its own header: *"Unlike the per-table routes,
 * this feed is NOT paged: it answers with every changed row for every requested aspect... it is
 * the reason a client syncing a large first pull should use the per-table `?since=` routes, which
 * do page."* `memory_audit` alone is past 360 rows on the live engine today and only grows, so a
 * feed that cannot page is a feed that will one day truncate silently. The per-table routes also
 * take one watermark EACH, which is exactly the shape [com.kevin.legion.backend.BodyBackend]'s
 * eight independent `fetchChanged*Since(sinceMs)` cursors need; the changes feed takes one
 * watermark for a whole aspect.
 *
 * **No `object` singleton** - a plain class taking its collaborators as constructor parameters,
 * per CLAUDE.md section 8's controller rule.
 */
internal class EngineSyncedTable<ROW>(
    private val http: EngineHttp,
    /** The collection root, trailing slash included - `/api/body/meal_logs/`. `api/synced.py`'s
     * `route_prefix` builds `<aspect>/<table>/`, collapsed to `<table>/` where the two would
     * repeat the same word (places, voice notes). A missing trailing slash is a 404, not a
     * redirect. */
    private val path: String,
    private val rowSerializer: KSerializer<ROW>,
    /** The row's server-side primary key, used ONLY to de-duplicate rows that appear on two
     * consecutive pages (see [fetchPages]). Never sent anywhere. */
    private val idOf: (ROW) -> String,
) {

    /**
     * `GET <table>/?since=<iso>` - **tombstones included**, because a soft-deleted row is exactly
     * what a merge's tombstone branch is waiting for. A null [sinceIso] omits the parameter, which
     * `api/sync.parse_since` reads as "fetch everything", never as "fetch nothing".
     *
     * **A `since`-less call is also how a table with NO tombstones is read in full.** The five
     * gated tables and `chassis_quirks`/`vehicle_specs` set `has_tombstones = False`, so they have
     * no `?active=1` to narrow with - the unnarrowed feed already IS the live set, and calling
     * [fetchActive] against one would send a parameter the view does not advertise.
     *
     * [extraQuery] is for the one route that takes a filter of its own:
     * `GET /api/fleet/obd_samples/?vehicle=<uuid>` REFUSES with a 400 when `vehicle` is absent
     * (`api/fleet.py`'s `OBD_VEHICLE_PARAMETER`: "the one list route in the API with a mandatory
     * filter"). It is a map rather than a named `vehicle` parameter so this class stays ignorant of
     * fleet; every other caller omits it and sends exactly what it sent before this existed.
     */
    suspend fun fetchChangedSince(
        sinceIso: String?,
        extraQuery: Map<String, String> = emptyMap(),
    ): List<ROW> = fetchPages(sinceIso, activeOnly = false, extraQuery = extraQuery)

    /**
     * EXACTLY ONE page of `GET <table>/?since=<iso>`, envelope intact so the caller sees `next`.
     * For a caller that must store each page before asking for the next (the OBD pull: a year of
     * telemetry is too large to hold, and a failure on page 40 must not cost pages 1-39).
     */
    suspend fun fetchPage(sinceIso: String?, extraQuery: Map<String, String> = emptyMap()): EnginePage<ROW> {
        val query = buildMap {
            putAll(extraQuery)
            sinceIso?.let { put("since", it) }
        }
        return engineSyncedJson.decodeFromString(
            EnginePage.serializer(rowSerializer),
            http.get(path, query).getOrThrow().body,
        )
    }

    /** `GET <table>/?active=1` - live rows only. Narrowed SERVER-side (unlike
     * [DjangoEventsBackend.fetchActive], which has to filter tombstones in the client because
     * `/api/events` is the older hand-written view and takes no `active` parameter). */
    suspend fun fetchActive(): List<ROW> = fetchPages(sinceIso = null, activeOnly = true)

    /** Every row (no `since`), with whether the read reached the last page - see [EngineFetch]. For
     * a caller that mirrors the table and so has to know an absent row is really absent. */
    suspend fun fetchEverything(): EngineFetch<ROW> = fetchPagesReporting(sinceIso = null, activeOnly = false)

    /** [fetchEverything] with `If-None-Match: <etag>` on the first page, for a table whose list
     * route carries an ETag (the ledger's: `server/api/ledger_etag.py`). A 304 ends the read at
     * once with [EngineFetch.notModified]; otherwise the read is [fetchEverything]'s, and
     * [EngineFetch.etag] is the tag to send next time. A null [etag] is a plain full read. */
    suspend fun fetchEverythingIfChanged(etag: String?): EngineFetch<ROW> =
        fetchPagesReporting(sinceIso = null, activeOnly = false, ifNoneMatch = etag)

    private suspend fun fetchPages(
        sinceIso: String?,
        activeOnly: Boolean,
        extraQuery: Map<String, String> = emptyMap(),
    ): List<ROW> = fetchPagesReporting(sinceIso, activeOnly, extraQuery).rows

    /**
     * Every page, followed to the end.
     *
     * **The loop is bounded three ways and cannot spin**, the same three [DjangoEventsBackend]'s
     * own `fetchPagesSince` documents: `paginate_since` hands back the last row's own `updated_at`
     * and `parse_since` compares with `>=`, so the last row of each page reappears as the first
     * row of the next - rows are therefore collected into a map keyed by server id (a repeat
     * overwrites itself rather than duplicating), the loop stops the moment the cursor it is handed
     * repeats the one it just sent, and [MAX_PAGES] caps it outright.
     *
     * **The cursor is the pair `(next, next_after)`** when the engine sends `next_after`
     * (`api/sync.paginate_keyset`): with it, a page of rows sharing one timestamp is followed past
     * rather than re-served, which is the case the old `next == cursor` stop silently truncated. An
     * engine without it sends `next` alone, [nextAfter] stays null, and the loop is byte-for-byte
     * the old one. Either way, only `next: null` counts as [EngineFetch.complete].
     */
    private suspend fun fetchPagesReporting(
        sinceIso: String?,
        activeOnly: Boolean,
        extraQuery: Map<String, String> = emptyMap(),
        ifNoneMatch: String? = null,
    ): EngineFetch<ROW> {
        val collected = LinkedHashMap<String, ROW>()
        var firstEtag: String? = null
        var cursor = sinceIso
        var after: String? = null
        var pages = 0
        var complete = false
        while (pages < MAX_PAGES) {
            val query = buildMap {
                putAll(extraQuery)
                cursor?.let { put("since", it) }
                after?.let { put("after", it) }
                if (activeOnly) put("active", "1")
            }
            val body = if (pages == 0 && ifNoneMatch != null) {
                when (val answer = http.getConditional(path, query, ifNoneMatch).getOrThrow()) {
                    is ConditionalGet.NotModified ->
                        return EngineFetch(emptyList(), complete = false, etag = ifNoneMatch, notModified = true)
                    is ConditionalGet.Fresh -> {
                        firstEtag = answer.etag
                        answer.body
                    }
                }
            } else {
                http.get(path, query).getOrThrow().body
            }
            val page = engineSyncedJson.decodeFromString(EnginePage.serializer(rowSerializer), body)
            page.results.forEach { collected[idOf(it)] = it }
            val next = page.next
            complete = next == null
            // One exit for both ways out: the feed ended (complete), or the cursor did not move
            // (stuck; the fetch reports itself incomplete rather than looping forever).
            if (next == null || (next == cursor && page.nextAfter == after)) break
            cursor = next
            after = page.nextAfter
            pages++
        }
        return EngineFetch(collected.values.toList(), complete, etag = firstEtag)
    }

    /**
     * `PUT <table>/<identity>/` with [jsonBody]. Idempotent by construction - the identity is in
     * the URL, so a retry cannot make a second row - which is what makes an outbox drain of the
     * same queued entry twice safe.
     *
     * The response is the row AS STORED, which is why the caller decodes it rather than echoing
     * back what it sent: `updated_at` comes from the `touch_updated_at` trigger and both
     * timestamps from Postgres's own clock, and none of the three exists until the write lands.
     */
    suspend fun put(identity: String, jsonBody: String): ROW =
        decodeRow(http.put(detailPath(identity), jsonBody).getOrThrow().body)

    /** `POST <table>/` - routed only where the identity IS the server's own primary key (voice
     * notes), because a `PUT` to an id the server never minted cannot sensibly insert. Answers
     * 201 with the row it made. */
    suspend fun post(jsonBody: String): ROW = decodeRow(http.post(path, jsonBody).getOrThrow().body)

    /** `DELETE <table>/<identity>/`, raw. The caller wraps this in [deletingEngineRow] so a 404
     * becomes `Result.success(false)` ("there was no such row") rather than a failure. */
    suspend fun deleteRow(identity: String): Result<EngineOk> = http.delete(detailPath(identity))

    private fun decodeRow(body: String): ROW = engineSyncedJson.decodeFromString(rowSerializer, body)

    /**
     * `<path><identity>/`, with [identity] percent-encoded as a PATH segment.
     *
     * **The encoding is not decoration: `places` is keyed by a label a person spoke, and the live
     * engine holds one called `fancy walmart`.** A raw space in a request line is not a legal URL
     * and `java.net.URLEncoder` is the wrong tool here - it renders a space as `+`, which is the
     * `application/x-www-form-urlencoded` convention for QUERY strings and decodes to a literal
     * `+` inside a path segment, so it would address a place nobody ever tagged. Ktor's
     * [encodeURLPathPart] uses `%20` and leaves an `origin_guid` UUID untouched, so one call is
     * right for all thirteen tables. This is the path-segment sibling of the `+`-in-a-query
     * footgun [EngineHttp.get]'s own doc comment traces.
     */
    private fun detailPath(identity: String): String = "$path${identity.encodeURLPathPart()}/"

    private companion object {
        /** 200 pages x 500 rows = 100k rows in one table, two orders of magnitude past the 364
         * `memory_audit` holds on the live engine today - a ceiling so a server-side pagination
         * bug can never hang a foreground pull, not a number with meaning of its own. Same value
         * and same reasoning as [DjangoEventsBackend]'s own cap. */
        const val MAX_PAGES = 200
    }
}
