package com.lamboorg.calendar.proton

import android.util.Base64
import kotlinx.coroutines.delay
import kotlinx.serialization.json.jsonObject
import java.net.URLEncoder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Browser sign-in through Proton's session fork, the same flow the official
 * Proton Drive CLI uses: we never see the password, the browser hands us a
 * session plus the key password encrypted to a one-time key.
 */
class ProtonAuth(private val api: ProtonApi, private val sessions: SessionStore) {

    class Fork(val selector: String, val userCode: String, val key: ByteArray, val url: String)

    suspend fun start(accountUrl: String = "https://account.proton.me"): Fork {
        val r = api.raw("GET", "/auth/v4/sessions/forks")
        if (r.status !in 200..299) throw ProtonException(r.body.int("Code") ?: 0, r.status, r.body.str("Error") ?: "Could not start sign-in (${r.status})")
        val selector = r.body.str("Selector") ?: throw ProtonException(0, r.status, "No selector")
        val userCode = r.body.str("UserCode") ?: throw ProtonException(0, r.status, "No user code")
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val payload = "0:$userCode:${Base64.encodeToString(key, Base64.NO_WRAP)}:$CLIENT_ID"
        val url = "$accountUrl/desktop/login?app=drive&pv=3#payload=" + URLEncoder.encode(payload, "UTF-8").replace("+", "%20")
        return Fork(selector, userCode, key, url)
    }

    /** Polls until the user finished signing in in the browser (max 10 minutes). */
    suspend fun await(fork: Fork, cancelled: () -> Boolean = { false }): ProtonSession {
        delay(4000)
        val deadline = System.currentTimeMillis() + 10 * 60 * 1000
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw kotlinx.coroutines.CancellationException("cancelled")
            val r = runCatching { api.raw("GET", "/auth/v4/sessions/forks/${fork.selector}") }.getOrNull()
            if (r != null && r.status in 200..299) {
                val keyPassword = decryptPayload(fork.key, r.body.str("Payload") ?: throw ProtonException(0, r.status, "No payload"))
                val s = ProtonSession(
                    uid = r.body.str("UID") ?: throw ProtonException(0, r.status, "No UID"),
                    accessToken = r.body.str("AccessToken") ?: throw ProtonException(0, r.status, "No token"),
                    refreshToken = r.body.str("RefreshToken") ?: "",
                    keyPassword = keyPassword,
                )
                sessions.set(s)
                // Best effort: remember which account this is.
                runCatching {
                    val user = api.get("/core/v4/users").obj("User")
                    val email = user?.str("Email") ?: user?.str("Name")
                    if (email != null) sessions.set(s.copy(email = email))
                }
                return sessions.get()!!
            }
            if (r != null && r.status != 422 && r.status !in 500..599 && r.status != 429) {
                throw ProtonException(r.body.int("Code") ?: 0, r.status, r.body.str("Error") ?: "Sign-in failed (${r.status})")
            }
            delay(5000)
        }
        throw ProtonException(0, 408, "Sign-in timed out")
    }

    private fun decryptPayload(key: ByteArray, payloadB64: String): String {
        val blob = Base64.decode(payloadB64, Base64.DEFAULT)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, blob, 0, 12))
        c.updateAAD("fork".toByteArray(Charsets.UTF_8))
        val clear = c.doFinal(blob, 12, blob.size - 12)
        val json = ProtonJson.parseToJsonElement(String(clear, Charsets.UTF_8)).jsonObject
        return json.str("keyPassword") ?: throw ProtonException(0, 0, "No key password in sign-in payload")
    }

    companion object {
        /** Client ID Proton assigns to third-party Drive SDK apps. */
        const val CLIENT_ID = "external-drive"
    }
}
