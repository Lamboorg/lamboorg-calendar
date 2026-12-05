package com.lamboorg.calendar.proton

import com.lamboorg.calendar.data.SecureStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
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
import okhttp3.OkHttpClient
import okhttp3.Request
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
fun JsonObject.longs(key: String): List<Long> = (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.longOrNull }.orEmpty()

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

class SessionStore(private val secure: SecureStore) {
    @Volatile private var cached: ProtonSession? = null

    fun get(): ProtonSession? = cached ?: secure.get(KEY)?.let { runCatching { ProtonJson.decodeFromString<ProtonSession>(it) }.getOrNull() }?.also { cached = it }

    fun set(s: ProtonSession?) {
        cached = s
        secure.put(KEY, s?.let { ProtonJson.encodeToString(it) })
    }

    companion object { private const val KEY = "proton_session" }
}

/** Authenticated access to Proton's API with token refresh and back-off. */
class ProtonApi(private val baseUrl: () -> String, private val sessions: SessionStore) {
    /**
     * Proton only lets the third-party "external-drive" client reach Drive, so the calendar
     * signs in with SRP like other third-party Proton clients, which send "Other".
     */
    val appVersion = "Other"
    private val refreshLock = Mutex()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun url(path: String, query: Map<String, Any?>): String {
        val b = (baseUrl().trimEnd('/') + path).toHttpUrl().newBuilder()
        for ((k, v) in query) if (v != null) b.addQueryParameter(k, v.toString())
        return b.build().toString()
    }

    class Raw(val status: Int, val body: JsonObject)

    /** Sends a request without any session (used by the sign-in flow). */
    suspend fun raw(
        method: String,
        path: String,
        query: Map<String, Any?> = emptyMap(),
        body: JsonElement? = null,
        session: ProtonSession? = null,
        headers: Map<String, String> = emptyMap(),
    ): Raw =
        withContext(Dispatchers.IO) {
            val rb = Request.Builder().url(url(path, query))
                .header("x-pm-appversion", appVersion)
                .header("Accept", "application/vnd.protonmail.v1+json")
            for ((k, v) in headers) rb.header(k, v)
            if (session != null) {
                rb.header("x-pm-uid", session.uid)
                rb.header("Authorization", "Bearer ${session.accessToken}")
            }
            val reqBody = body?.let { ProtonJson.encodeToString(JsonElement.serializer(), it).toRequestBody(jsonType) }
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

    suspend fun call(method: String, path: String, query: Map<String, Any?>, body: JsonElement?): JsonObject {
        var session = sessions.get() ?: throw AuthRequiredException()
        var attempt = 0
        while (true) {
            attempt++
            val r = raw(method, path, query, body, session)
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
