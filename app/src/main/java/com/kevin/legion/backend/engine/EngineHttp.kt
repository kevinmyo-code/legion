package com.kevin.legion.backend.engine

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.delete
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import java.io.IOException

/**
 * Why a request to the Django engine did not come back with a 2xx. **Every branch is a failure -
 * there is no branch here that a caller could mistake for a success**, which is CLAUDE.md section
 * 7's outcome-verb rule expressed as a type rather than as a convention someone has to remember:
 * `EngineHttp` returns `Result.success` for a 2xx and nothing else, so "the write landed" can only
 * ever be said off a real 2xx body.
 *
 * The four branches exist because four different next actions follow from them, not for
 * taxonomy's sake:
 *
 * - [Unauthorized] - the token this device holds is gone, revoked or wrong
 *   (`household/authentication.py`'s `DeviceTokenAuthentication` 401s for all three, and DRF
 *   renders `IsHouseholdMember`'s 403 refusals in the same `{"detail": ...}` shape). Sign in
 *   again; retrying the same request will never help.
 * - [Unreachable] - nothing was sent at all. Offline, wrong address, refused connection, a
 *   cleartext-policy block. Retrying later, or fixing the address, is the right action; this is
 *   also the ONLY branch a caller may queue a write behind, because it is the only one where the
 *   server has not seen the request and cannot have applied it.
 * - [Refused] - the engine received the request, understood it, and said no in words
 *   ([body] is its own sentence, verbatim - the measured-tick refusal
 *   `checklists/serializers.py` copies from `ChecklistController.tick` reaches a phone screen
 *   through here unaltered). Queuing a refused write would retry a rejection forever; the wording
 *   has to reach the user instead.
 * - [Malformed] - a 2xx whose body could not be decoded into the shape the caller asked for. Kept
 *   distinct from [Refused] because the engine did NOT refuse anything: the write may well have
 *   landed, so nothing here may report it as either applied or queued.
 *
 * **[Refused.status] is carried alongside [Refused.body], and the body is still verbatim.** The
 * status is not decoration: `DjangoEventsBackend.softDelete` has to tell "no such row" (404) from
 * "the engine refused this write" (400) to honour [com.kevin.legion.backend.EventsBackend.softDelete]'s
 * own `Result.success(false)` contract, and a substring match against the server's English would
 * be a far worse way to answer that question than reading the status code the server actually sent.
 */
sealed interface EngineFailure {
    val sentence: String

    /**
     * A 401 or 403. [status] and [body] (memory-and-vault tickets 09 and 12) are kept beside the
     * "sign in again" sentence because a 403 is not always a lost token: memory and the ID vault
     * answer a recruiter, a Claude worker's token or a missing fingerprint header with a 403 whose
     * `detail` says why in words, and those callers read it back from [body]. Every other caller
     * reads [sentence] exactly as before.
     */
    data class Unauthorized(
        override val sentence: String,
        val status: Int = 401,
        val body: String = "",
    ) : EngineFailure

    data class Unreachable(val host: String, val message: String) : EngineFailure {
        override val sentence: String get() = message
    }

    data class Refused(val status: Int, val body: String) : EngineFailure {
        override val sentence: String get() = body
    }

    data class Malformed(override val sentence: String) : EngineFailure
}

/**
 * What every [EngineHttp] failure is wrapped in before it reaches a `Result.failure`. Owned by
 * this package, never a raw Ktor/OkHttp exception escaping into an aspect's backend - the same
 * posture [com.kevin.legion.backend.EventsBackendException] and
 * [com.kevin.legion.backend.LastAspectsBackendException] already take for the Supabase side.
 *
 * [failure] is the structured reason; [message] is the same thing already rendered into a sentence,
 * so a caller that only logs (every `MidnightEvents` breadcrumb) needs no `when` at all, and a
 * caller that must BEHAVE differently (queue vs. surface) reads [failure].
 */
class EngineHttpException(val failure: EngineFailure) : Exception(failure.sentence)

/**
 * A 2xx, with its status code kept rather than discarded. **The code is load-bearing on exactly
 * one path and it would be unrecoverable if thrown away here**:
 * `EventListCreateView.post`/`ChecklistListCreateView.post` answer an idempotent create with
 * **200 and the row that already existed** versus **201 and a row they just made**, and both hand
 * back an identical-looking body - so "did this write actually create something" is a question
 * only the status can answer. Every other caller ignores [status] and reads [body].
 */
data class EngineOk(val status: Int, val body: String)

/** A conditional `GET`'s answer: a fresh body with its ETag, or "what you hold is current" (304). */
sealed interface ConditionalGet {
    data class Fresh(val body: String, val etag: String?) : ConditionalGet
    data object NotModified : ConditionalGet
}

/**
 * A 2xx whose body is bytes, not text (books ticket 05: an EPUB comes back from the engine, and
 * decoding it as a string would corrupt it). [headers] holds only what the caller asked for.
 */
class EngineBinary(val status: Int, val bytes: ByteArray, val headers: Map<String, String>)

/**
 * One thin Ktor wrapper around the Django engine's HTTP surface: attaches
 * `Authorization: Token <key>` from [EngineConfig], resolves a path against the saved base URL,
 * and turns every non-2xx into a typed [EngineFailure]. It knows nothing about events, checklists
 * or any other aspect - `DjangoEventsBackend`/`DjangoChecklistsBackend` own the JSON shapes and
 * this owns the transport.
 *
 * **[client] is the test seam**, exactly as in [EngineAuth]: production gets the lazily-built real
 * client, a test passes an [HttpClient] built on [io.ktor.client.engine.mock.MockEngine] so no
 * socket ever opens.
 *
 * **No `object` singleton** - a plain class taking [EngineConfig] as a constructor parameter,
 * matching [EngineConfig]/[EngineAuth]/[EngineTransport]'s own Hilt-readiness note.
 *
 * **Network catches are [IOException], never a blanket `Exception`** - the identical reasoning
 * [EngineAuth]'s own class doc spells out: a bare `catch (e: Exception)` inside a suspend function
 * also swallows `kotlinx.coroutines.CancellationException` and would report a caller's own
 * cancellation as "the server is unreachable".
 */
@Suppress("TooManyFunctions") // one method per HTTP verb the engine takes, plus the binary and multipart POSTs
class EngineHttp(
    private val config: EngineConfig,
    private val client: HttpClient = defaultClient(),
) {

    /** True when this device has both an engine address and a stored token. Cheap and synchronous
     * (two SharedPreferences reads plus one decrypt), so a caller may use it as a pre-flight gate
     * before deciding to even build a backend - see [EngineBackends]. */
    fun isUsable(): Boolean = EngineConfig.isValidBaseUrl(config.baseUrl()) && config.isSignedIn()

    /** [path] on the saved engine address, or null with no usable address. For a link a browser opens. */
    fun absoluteUrl(path: String): String? =
        config.baseUrl().takeIf { EngineConfig.isValidBaseUrl(it) }?.trimEnd('/')?.plus(path)

    /**
     * `GET <base><path>?<query>`. [query] entries are attached through Ktor's own
     * `parameter(...)`, never string-concatenated into [path] - **the `+` footgun the server's own
     * `api/changes.py` documents at length**: `api/sync.paginate_since` renders its `next` cursor
     * with Python's `isoformat()`, which emits a `+00:00` offset, and a raw `+` in an
     * un-percent-encoded query string decodes to a literal SPACE by the
     * `application/x-www-form-urlencoded` convention. `parse_since` would then fail to parse the
     * corrupted watermark and fall back to EPOCH - "fetch everything" instead of "fetch what
     * changed", silently. Ktor's parameter encoding escapes `+` as `%2B`, which is precisely the
     * fix that server-side comment recommends ("a real HTTP client library encodes its own query
     * parameters and would never hit this").
     */
    suspend fun get(path: String, query: Map<String, String> = emptyMap()): Result<EngineOk> =
        send(path) { url ->
            client.get(url) {
                authorize()
                query.forEach { (key, value) -> parameter(key, value) }
            }
        }

    /**
     * `GET` with `If-None-Match: "<etag>"` when [etag] is given (alfred-ota ticket 02, the Alfred
     * pack). A 304 is [ConditionalGet.NotModified], not a failure; a 2xx is [ConditionalGet.Fresh]
     * with the response's own ETag. Everything else is classified exactly as [get] does.
     */
    suspend fun getConditional(
        path: String,
        query: Map<String, String> = emptyMap(),
        etag: String? = null,
    ): Result<ConditionalGet> {
        val baseUrl = config.baseUrl()
        if (!EngineConfig.isValidBaseUrl(baseUrl)) return Result.failure(noAddress())
        return try {
            val response = client.get(baseUrl + path) {
                authorize()
                query.forEach { (key, value) -> parameter(key, value) }
                if (!etag.isNullOrBlank()) header(HttpHeaders.IfNoneMatch, "\"$etag\"")
            }
            if (response.status.value == NOT_MODIFIED) {
                Result.success(ConditionalGet.NotModified)
            } else {
                val tag = response.headers[HttpHeaders.ETag]?.removePrefix("W/")?.trim('"')
                classify(response).map { ConditionalGet.Fresh(it.body, tag) }
            }
        } catch (e: IOException) {
            Result.failure(
                EngineHttpException(EngineFailure.Unreachable(baseUrl, unreachableMessage(baseUrl, e))),
            )
        }
    }

    /**
     * [extraHeaders] (engine-mcp ticket 11) exist because `/mcp` routes on `Accept` and the MCP
     * routing headers, which no REST caller needs; every pre-existing caller passes none and is
     * byte-identical to before. Never used to carry `Authorization` - [authorize] owns that.
     */
    suspend fun post(
        path: String,
        jsonBody: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Result<EngineOk> =
        send(path) { url ->
            client.post(url) {
                authorize()
                extraHeaders.forEach { (name, value) -> header(name, value) }
                contentType(ContentType.Application.Json)
                setBody(jsonBody)
            }
        }

    /**
     * `POST <path>` with a raw [bytes] body of [type] (not JSON, not multipart) and a binary 2xx
     * reply. Added for books ticket 05's `POST /api/books/convert`: a PDF goes up, an EPUB comes
     * back in the same response. [wantedHeaders] names the response headers to carry out
     * (`X-Legion-Pages`). A non-2xx is classified exactly as every other call, so the engine's own
     * `{"code", "message"}` sentence reaches the caller as [EngineFailure.Refused.body].
     */
    suspend fun postBytes(
        path: String,
        bytes: ByteArray,
        type: ContentType,
        wantedHeaders: List<String> = emptyList(),
    ): Result<EngineBinary> {
        val baseUrl = config.baseUrl()
        if (!EngineConfig.isValidBaseUrl(baseUrl)) return Result.failure(noAddress())
        return try {
            val response = client.post(baseUrl + path) {
                authorize()
                contentType(type)
                setBody(bytes)
            }
            if (response.status.value in SUCCESS_RANGE) {
                val headers = wantedHeaders.mapNotNull { name -> response.headers[name]?.let { name to it } }.toMap()
                Result.success(EngineBinary(response.status.value, response.bodyAsBytes(), headers))
            } else {
                val error = classify(response).exceptionOrNull()
                Result.failure(error ?: IllegalStateException("a non-2xx classified as success"))
            }
        } catch (e: IOException) {
            Result.failure(
                EngineHttpException(EngineFailure.Unreachable(baseUrl, unreachableMessage(baseUrl, e))),
            )
        }
    }

    /**
     * `GET <path>` with a binary 2xx reply (claude-session ticket 05: a file a laptop uploaded,
     * `GET /api/claude/tasks/{id}/files/{file_id}/`). Decoding it as text would corrupt it. A
     * non-2xx is classified exactly as every other call.
     */
    suspend fun getBytes(path: String): Result<EngineBinary> {
        val baseUrl = config.baseUrl()
        if (!EngineConfig.isValidBaseUrl(baseUrl)) return Result.failure(noAddress())
        return try {
            val response = client.get(baseUrl + path) { authorize() }
            if (response.status.value in SUCCESS_RANGE) {
                Result.success(EngineBinary(response.status.value, response.bodyAsBytes(), emptyMap()))
            } else {
                val error = classify(response).exceptionOrNull()
                Result.failure(error ?: IllegalStateException("a non-2xx classified as success"))
            }
        } catch (e: IOException) {
            Result.failure(
                EngineHttpException(EngineFailure.Unreachable(baseUrl, unreachableMessage(baseUrl, e))),
            )
        }
    }

    /**
     * `POST <path>` as `multipart/form-data`: the text [fields], then one file part named
     * [fileField] carrying [fileBytes] (conversation-records ticket 03, the phone's
     * `POST /api/device-logs/`). The file part's `Content-Disposition` carries `filename=`, which is
     * what makes Django treat it as an upload rather than a plain field (DRF's `FileField` answers
     * "No file was submitted" without it). A non-2xx is classified as every other call is.
     */
    suspend fun postMultipart(
        path: String,
        fields: Map<String, String>,
        fileField: String,
        fileName: String,
        fileBytes: ByteArray,
        fileMimeType: String,
    ): Result<EngineOk> =
        send(path) { url ->
            client.post(url) {
                authorize()
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            fields.forEach { (name, value) -> append(name, value) }
                            append(
                                fileField,
                                fileBytes,
                                Headers.build {
                                    append(HttpHeaders.ContentType, fileMimeType)
                                    append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                                },
                            )
                        },
                    ),
                )
            }
        }

    suspend fun patch(path: String, jsonBody: String): Result<EngineOk> =
        send(path) { url ->
            client.patch(url) {
                authorize()
                contentType(ContentType.Application.Json)
                setBody(jsonBody)
            }
        }

    /**
     * `PUT <path>` - the upsert verb of `server/api/synced.py`'s generic shape, added for the
     * Phase 5 aspects (places, voice notes, body, memory).
     *
     * **Distinct from [patch], not a synonym for it.** The Phase 2 slice patches: `PATCH
     * /api/events/<id>` is DRF's `partial=True` update of a row that must already exist. This is
     * an upsert whose identity comes from the URL, so the same request creates the row when it is
     * absent and replaces it when it is present, and answers 200 either way - which is what makes
     * a queued write safe to drain twice.
     */
    suspend fun put(path: String, jsonBody: String): Result<EngineOk> =
        send(path) { url ->
            client.put(url) {
                authorize()
                contentType(ContentType.Application.Json)
                setBody(jsonBody)
            }
        }

    /** `HEAD <path>`: an authorised request read only for its status (the wake's warm call). */
    suspend fun head(path: String): Result<EngineOk> =
        send(path) { url ->
            client.head(url) { authorize() }
        }

    suspend fun delete(path: String): Result<EngineOk> =
        send(path) { url ->
            client.delete(url) { authorize() }
        }

    private fun io.ktor.client.request.HttpRequestBuilder.authorize() {
        val token = config.token()
        if (!token.isNullOrBlank()) header("Authorization", "Token $token")
    }

    /**
     * The one place a request's outcome becomes a [Result]. A 2xx hands back an [EngineOk] -
     * the status code plus the raw body text (empty for a 204, which every `DELETE` in this API
     * returns); everything else becomes
     * an [EngineHttpException] carrying the branch of [EngineFailure] that says what to do next.
     *
     * **The base-URL check comes first and reports [EngineFailure.Unreachable]**, not a made-up
     * refusal: an unconfigured device did not have its request rejected, it never sent one, and a
     * queued write behind this branch is exactly right (it will go out once an address is saved).
     */
    private suspend fun send(
        path: String,
        request: suspend (String) -> HttpResponse,
    ): Result<EngineOk> {
        val baseUrl = config.baseUrl()
        if (!EngineConfig.isValidBaseUrl(baseUrl)) return Result.failure(noAddress())
        return try {
            classify(request(baseUrl + path))
        } catch (e: IOException) {
            Result.failure(
                EngineHttpException(EngineFailure.Unreachable(baseUrl, unreachableMessage(baseUrl, e))),
            )
        }
    }

    private fun noAddress() = EngineHttpException(
        EngineFailure.Unreachable(
            host = "(no engine address)",
            message = "No engine address saved on this device yet - nothing was sent.",
        ),
    )

    private suspend fun classify(response: HttpResponse): Result<EngineOk> {
        val code = response.status.value
        val body = runCatching { response.bodyAsText() }.getOrDefault("")
        return when {
            code in SUCCESS_RANGE -> Result.success(EngineOk(code, body))
            code == UNAUTHORIZED || code == FORBIDDEN -> Result.failure(
                EngineHttpException(
                    EngineFailure.Unauthorized(
                        "The engine no longer accepts this device's token${detailSuffix(body)} Sign in again.",
                        status = code,
                        body = body,
                    ),
                ),
            )
            code in CLIENT_ERROR_RANGE -> Result.failure(
                // The server's own sentence, verbatim and unwrapped - see EngineFailure.Refused's
                // own doc comment for why nothing here paraphrases it.
                EngineHttpException(EngineFailure.Refused(code, body)),
            )
            else -> Result.failure(
                // 5xx and anything else. Not Unreachable: the request DID reach the engine, so a
                // caller must not treat it as "nothing was sent" and silently queue it.
                EngineHttpException(
                    EngineFailure.Refused(code, body.ifBlank { "The engine failed on its side (HTTP $code)." }),
                ),
            )
        }
    }

    private fun detailSuffix(body: String): String = if (body.isBlank()) "." else ": $body."

    companion object {
        private val SUCCESS_RANGE = 200..299
        private val CLIENT_ERROR_RANGE = 400..499
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403
        private const val NOT_MODIFIED = 304

        /**
         * ONE Ktor/OkHttp client for the whole process, not one per [EngineHttp].
         * [EngineBackends] builds an [EngineHttp] per call (see its own comment for why it does
         * not cache one), and an `HttpClient` owns a connection pool and a dispatcher thread pool -
         * building one per request would leak both. `by lazy` so a process that never talks to an
         * engine never creates it at all.
         *
         * [EngineAuth] deliberately keeps its own separate client: it is constructed once per Setup
         * screen, its lifetime is a screen rather than the process, and entangling the two would
         * mean a login attempt and a background sync share a pool for no benefit.
         */
        private val sharedClient: HttpClient by lazy { HttpClient(OkHttp.create()) }

        private fun defaultClient(): HttpClient = sharedClient
    }
}
