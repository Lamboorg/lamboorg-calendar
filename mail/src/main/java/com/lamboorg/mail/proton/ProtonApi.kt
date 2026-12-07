package com.lamboorg.mail.proton

import com.lamboorg.mail.data.SecureStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

val ProtonJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

// ---- tiny JSON helpers ----------------------------------------------------------
fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull ?: (this[key] as? JsonPrimitive)?.booleanOrNull?.let { if (it) 1 else 0 }
fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
fun JsonObject.arr(key: String): List<JsonObject> = (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content }.orEmpty()

@Serializable
data class ProtonSession(
    val uid: String,
    val accessToken: String,
    val refreshToken: String,
    val keyPassword: String,
    val email: String? = null,
)

class ProtonException(val code: Int, val httpStatus: Int, message: String, val body: JsonObject? = null) : IOException(message)
class AuthRequiredException(message: String = "Sign in to Proton again") : IOException(message)

/** One account's Proton session, kept encrypted with the Android Keystore. */
class SessionStore(private val secure: SecureStore, private val key: String) {
    @Volatile private var cached: ProtonSession? = null

    fun get(): ProtonSession? = cached ?: secure.get(key)?.let { runCatching { ProtonJson.decodeFromString<ProtonSession>(it) }.getOrNull() }?.also { cached = it }

    fun set(s: ProtonSession?) {
        cached = s
        secure.put(key, s?.let { ProtonJson.encodeToString(it) })
    }

    companion object {
        fun forAccount(secure: SecureStore, accountId: String) = SessionStore(secure, "proton_session_$accountId")
    }
}

object ProtonHttp {
    /** Same API host the calendar app signs in through (all of Proton's routes live behind it). */
    const val BASE = "https://drive-api.proton.me"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()
}

/** Authenticated access to Proton's API for one account, with token refresh and back-off. */
class ProtonApi(private val sessions: SessionStore, private val baseUrl: String = ProtonHttp.BASE) {
    /** Third-party Proton clients identify as "Other" (same as the calendar app). */
    val appVersion = "Other"
    private val refreshLock = Mutex()
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    val http get() = ProtonHttp.client

    fun session(): ProtonSession? = sessions.get()

    fun url(path: String, query: Map<String, Any?> = emptyMap()): String {
        val b = (baseUrl.trimEnd('/') + path).toHttpUrl().newBuilder()
        for ((k, v) in query) if (v != null) b.addQueryParameter(k, v.toString())
        return b.build().toString()
    }

    class Raw(val status: Int, val body: JsonObject)

    private fun builder(path: String, query: Map<String, Any?>, session: ProtonSession?, headers: Map<String, String>): Request.Builder {
        val rb = Request.Builder().url(url(path, query))
            .header("x-pm-appversion", appVersion)
            .header("Accept", "application/vnd.protonmail.v1+json")
        for ((k, v) in headers) rb.header(k, v)
        if (session != null) {
            rb.header("x-pm-uid", session.uid)
            rb.header("Authorization", "Bearer ${session.accessToken}")
        }
        return rb
    }

    /** Sends a request without refresh handling (used by the sign-in flow). */
    suspend fun raw(
        method: String,
        path: String,
        query: Map<String, Any?> = emptyMap(),
        body: JsonElement? = null,
        session: ProtonSession? = null,
        headers: Map<String, String> = emptyMap(),
        rawBody: RequestBody? = null,
    ): Raw = withContext(Dispatchers.IO) {
        val rb = builder(path, query, session, headers)
        val reqBody = rawBody ?: body?.let { ProtonJson.encodeToString(JsonElement.serializer(), it).toRequestBody(jsonType) }
        when (method) {
            "GET" -> rb.get()
            "DELETE" -> rb.delete(reqBody)
            else -> rb.method(method, reqBody ?: "{}".toRequestBody(jsonType))
        }
        http.newCall(rb.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val json = runCatching { ProtonJson.parseToJsonElement(text).jsonObject }.getOrElse { JsonObject(emptyMap()) }
            Raw(resp.code, json)
        }
    }

    suspend fun get(path: String, query: Map<String, Any?> = emptyMap()) = call("GET", path, query, null)
    suspend fun post(path: String, body: JsonElement) = call("POST", path, emptyMap(), body)
    suspend fun put(path: String, body: JsonElement) = call("PUT", path, emptyMap(), body)
    suspend fun delete(path: String, query: Map<String, Any?> = emptyMap()) = call("DELETE", path, query, null)

    suspend fun postMultipart(path: String, form: MultipartBody) = call("POST", path, emptyMap(), null, form)

    suspend fun call(method: String, path: String, query: Map<String, Any?>, body: JsonElement?, rawBody: RequestBody? = null): JsonObject {
        var session = sessions.get() ?: throw AuthRequiredException()
        var attempt = 0
        while (true) {
            attempt++
            val r = raw(method, path, query, body, session, rawBody = rawBody)
            when {
                r.status == 401 && attempt <= 2 -> session = refresh(session)
                (r.status == 429 || r.status == 503) && attempt <= 3 -> delay(2000L * attempt)
                r.status in 200..299 -> {
                    val code = r.body.int("Code") ?: 1000
                    if (code != 1000 && code != 1001) throw ProtonException(code, r.status, r.body.str("Error") ?: "Proton error $code", r.body)
                    return r.body
                }
                else -> {
                    val code = r.body.int("Code") ?: 0
                    throw ProtonException(code, r.status, r.body.str("Error") ?: "HTTP ${r.status} on $path", r.body)
                }
            }
        }
    }

    /** Binary download (attachments, images) with the session; null on 204/404. */
    suspend fun bytes(path: String, query: Map<String, Any?> = emptyMap()): ByteArray? = bytesUrl(url(path, query))

    suspend fun bytesUrl(fullUrl: String): ByteArray? = withContext(Dispatchers.IO) {
        var session = sessions.get() ?: throw AuthRequiredException()
        repeat(2) {
            val rb = Request.Builder().url(fullUrl)
                .header("x-pm-appversion", appVersion)
                .header("x-pm-uid", session.uid)
                .header("Authorization", "Bearer ${session.accessToken}")
                .get()
            val result = http.newCall(rb.build()).execute().use { resp ->
                when {
                    resp.code == 401 -> null
                    resp.code == 204 || resp.code == 404 || resp.code == 422 -> return@withContext null
                    !resp.isSuccessful -> throw ProtonException(0, resp.code, "Download failed (HTTP ${resp.code})")
                    else -> resp.body?.bytes()
                }
            }
            if (result != null) return@withContext result
            session = refresh(session)
        }
        null
    }

    private suspend fun refresh(old: ProtonSession): ProtonSession = refreshLock.withLock {
        val current = sessions.get() ?: throw AuthRequiredException()
        if (current.accessToken != old.accessToken) return@withLock current // someone else refreshed
        val r = raw(
            "POST", "/auth/v4/refresh",
            body = buildJsonObject {
                put("ResponseType", "token")
                put("GrantType", "refresh_token")
                put("RefreshToken", current.refreshToken)
                put("RedirectURI", "https://protonmail.ch")
            },
            session = current,
        )
        if (r.status !in 200..299) {
            if (r.status in 400..499 && r.status != 429) {
                sessions.set(null)
                throw AuthRequiredException()
            }
            throw ProtonException(r.body.int("Code") ?: 0, r.status, "Token refresh failed (${r.status})")
        }
        val next = current.copy(
            uid = r.body.str("UID") ?: current.uid,
            accessToken = r.body.str("AccessToken") ?: throw ProtonException(0, r.status, "No access token"),
            refreshToken = r.body.str("RefreshToken") ?: current.refreshToken,
        )
        sessions.set(next)
        next
    }

    suspend fun signOut() {
        val s = sessions.get()
        if (s != null) runCatching { raw("DELETE", "/auth/v4", session = s) }
        sessions.set(null)
    }
}
