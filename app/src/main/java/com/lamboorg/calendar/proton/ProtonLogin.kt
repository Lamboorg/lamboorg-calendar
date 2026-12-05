package com.lamboorg.calendar.proton

import com.lamboorg.calendar.crypto.Pgp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Base64

/**
 * Proton sign-in with email + password (SRP), then 2FA and the mailbox password if the
 * account has them. The password is only used on the phone: Proton gets an SRP proof,
 * and the derived key password is kept in the Keystore-encrypted store.
 */
class ProtonLogin(private val api: ProtonApi, private val sessions: SessionStore) {

    sealed interface Step {
        data class HumanVerification(val url: String, val token: String, val methods: List<String>) : Step
        data object TwoFactor : Step
        data object MailboxPassword : Step
        data class Done(val session: ProtonSession) : Step
    }

    private class Pending(
        val username: String,
        val password: String,
        val uid: String,
        val accessToken: String,
        val refreshToken: String,
        val twoPasswordMode: Boolean,
        var twoFactorPending: Boolean,
    ) {
        fun temp() = ProtonSession(uid, accessToken, refreshToken, keyPassword = "")
    }

    private var pending: Pending? = null
    private var verification: Pair<String, String>? = null // token, type

    fun reset() { pending = null; verification = null }

    suspend fun start(username: String, password: String): Step {
        pending = null
        val user = username.trim()
        val hv = verification?.let { (token, type) -> mapOf("x-pm-human-verification-token" to token, "x-pm-human-verification-token-type" to type) }.orEmpty()

        // The verification token is single-use and belongs to the sign-in request itself
        // (POST /auth/v4); sending it earlier would use it up.
        val infoBody = buildJsonObject { put("Username", user); put("Intent", "Proton") }
        var info = api.raw("POST", "/auth/v4/info", body = infoBody)
        if (info.body.int("Code") == 9001 && hv.isNotEmpty()) info = api.raw("POST", "/auth/v4/info", body = infoBody, headers = hv)
        humanVerification(info)?.let { return it }
        ensureOk(info, "Couldn't start sign-in", "info")
        val version = info.body.int("Version") ?: 4
        if (version < 3) throw ProtonException(0, info.status, "This account uses an old login format. Sign in once on proton.me, then try again.")
        val modulus = ProtonSrp.readModulus(info.body.str("Modulus") ?: throw ProtonException(0, info.status, "No modulus"))
        val hashed = ProtonSrp.hashPassword(password, info.body.str("Salt") ?: "", modulus)
        val proofs = ProtonSrp.proofs(modulus, b64(info.body.str("ServerEphemeral") ?: ""), hashed)

        val auth = api.raw(
            "POST", "/auth/v4",
            body = buildJsonObject {
                put("Username", user)
                put("ClientEphemeral", e64(proofs.clientEphemeral))
                put("ClientProof", e64(proofs.clientProof))
                put("SRPSession", info.body.str("SRPSession") ?: "")
                put("PersistentCookies", 0)
            },
            headers = hv,
        )
        val hadToken = verification != null
        verification = null
        humanVerification(auth)?.let { return it }
        if (auth.body.int("Code") == 9001 || (hadToken && auth.body.int("Code") in setOf(12087, 12088, 9002))) {
            throw ProtonException(9001, auth.status, "Proton didn't accept the verification [auth, code ${auth.body.int("Code")}, HTTP ${auth.status}, details ${if (auth.body.obj("Details") != null) "yes" else "no"}]")
        }
        if (auth.body.int("Code") == 8002) throw ProtonException(8002, auth.status, "Wrong email or password")
        ensureOk(auth, "Sign-in failed", "auth")
        val serverProof = auth.body.str("ServerProof")?.let { b64(it) }
        if (serverProof == null || !serverProof.contentEquals(proofs.expectedServerProof)) {
            throw ProtonException(0, auth.status, "Proton's server proof didn't match; sign-in stopped for safety")
        }
        val twoFactor = auth.body.obj("2FA") ?: auth.body.obj("TwoFactor")
        val enabled = twoFactor?.int("Enabled") ?: auth.body.int("TwoFactor") ?: 0
        val totp = (twoFactor?.int("TOTP") ?: 0) == 1 || (enabled and 1) == 1
        if (enabled != 0 && !totp) {
            throw ProtonException(0, auth.status, "This account only has a security key as second factor. Add an authenticator app (TOTP) in Proton's settings to sign in here.")
        }
        val p = Pending(
            username = user,
            password = password,
            uid = auth.body.str("UID") ?: throw ProtonException(0, auth.status, "No UID"),
            accessToken = auth.body.str("AccessToken") ?: throw ProtonException(0, auth.status, "No token"),
            refreshToken = auth.body.str("RefreshToken") ?: "",
            twoPasswordMode = (auth.body.int("PasswordMode") ?: 1) == 2,
            twoFactorPending = enabled != 0,
        )
        pending = p
        return try { next(p) } catch (e: NeedsVerification) { e.step }
    }

    /**
     * After the verification page hands back a token: if the password step already passed,
     * repeat only the request that asked for it; otherwise sign in again with it.
     */
    suspend fun withVerification(token: String, type: String, username: String, password: String): Step {
        verification = token to type
        val p = pending ?: return start(username, password)
        return try { next(p) } catch (e: NeedsVerification) { e.step }
    }

    private class NeedsVerification(val step: Step.HumanVerification) : Exception()

    /** Request with the new session; uses a pending verification token once, and turns 9001 into a verification step. */
    private suspend fun authed(method: String, path: String, p: Pending, body: kotlinx.serialization.json.JsonElement? = null): ProtonApi.Raw {
        val hv = verification?.let { (token, type) -> mapOf("x-pm-human-verification-token" to token, "x-pm-human-verification-token-type" to type) }.orEmpty()
        verification = null
        val r = api.raw(method, path, body = body, session = p.temp(), headers = hv)
        humanVerification(r)?.let { throw NeedsVerification(it) }
        return r
    }

    suspend fun submitTwoFactor(code: String): Step {
        val p = pending ?: throw ProtonException(0, 0, "Sign-in expired, start again")
        val r = try {
            authed("POST", "/auth/v4/2fa", p, buildJsonObject { put("TwoFactorCode", code.filter { it.isDigit() }) })
        } catch (e: NeedsVerification) { return e.step }
        if (r.status !in 200..299 || (r.body.int("Code") ?: 1000) != 1000) {
            throw ProtonException(r.body.int("Code") ?: 0, r.status, (r.body.str("Error") ?: "Wrong code") + " [2fa, code ${r.body.int("Code")}, HTTP ${r.status}]")
        }
        p.twoFactorPending = false
        return try { next(p) } catch (e: NeedsVerification) { e.step }
    }

    suspend fun submitMailboxPassword(mailboxPassword: String): Step {
        val p = pending ?: throw ProtonException(0, 0, "Sign-in expired, start again")
        return try { finish(p, mailboxPassword) } catch (e: NeedsVerification) { e.step }
    }

    private suspend fun next(p: Pending): Step = when {
        p.twoFactorPending -> Step.TwoFactor
        p.twoPasswordMode -> Step.MailboxPassword
        else -> finish(p, p.password)
    }

    private suspend fun finish(p: Pending, keyPasswordSource: String): Step {
        val userRes = authed("GET", "/core/v4/users", p)
        ensureOk(userRes, "Couldn't load your account", "user")
        val user = userRes.body.obj("User")
        val keys = user?.arr("Keys").orEmpty()
        val primary = keys.firstOrNull { (it.int("Primary") ?: 0) == 1 } ?: keys.firstOrNull()
            ?: throw ProtonException(0, 0, "Your account has no keys yet. Sign in once on proton.me first.")
        val saltsRes = authed("GET", "/core/v4/keys/salts", p)
        ensureOk(saltsRes, "Couldn't load key salts", "salts")
        val salt = saltsRes.body.arr("KeySalts").firstOrNull { it.str("ID") == primary.str("ID") }?.str("KeySalt")
        val keyPassword = if (salt.isNullOrEmpty()) keyPasswordSource else ProtonSrp.mailboxPassword(keyPasswordSource, salt)
        // Make sure it really unlocks the keys before saving anything.
        val armored = primary.str("PrivateKey") ?: throw ProtonException(0, 0, "No private key")
        runCatching { Pgp.unlock(armored, keyPassword) }.getOrElse {
            throw ProtonException(0, 0, if (p.twoPasswordMode) "Wrong mailbox password" else "Couldn't unlock your keys with this password")
        }
        val session = ProtonSession(
            uid = p.uid,
            accessToken = p.accessToken,
            refreshToken = p.refreshToken,
            keyPassword = keyPassword,
            email = user?.str("Email") ?: user?.str("Name") ?: p.username,
        )
        sessions.set(session)
        pending = null
        return Step.Done(session)
    }

    private fun humanVerification(r: ProtonApi.Raw): Step.HumanVerification? {
        if (r.body.int("Code") != 9001) return null
        val details = r.body.obj("Details") ?: return null
        val token = details.str("HumanVerificationToken") ?: return null
        val methods = (details["HumanVerificationMethods"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty().ifEmpty { listOf("captcha") }
        // Keep this layout: email code first when allowed, and Proton's compact "embed" page.
        // Proton's default page address is too big for the phone screen (don't switch back to it).
        val ordered = methods.sortedBy { if (it == "email") 0 else 1 }
        val url = "https://verify.proton.me/?methods=${ordered.joinToString(",")}&token=" +
            java.net.URLEncoder.encode(token, "UTF-8") + "&embed=true"
        return Step.HumanVerification(url, token, ordered)
    }

    /** Errors carry the step and Proton's code, so a screenshot is enough to debug. */
    private fun ensureOk(r: ProtonApi.Raw, what: String, step: String) {
        val code = r.body.int("Code") ?: if (r.status in 200..299) 1000 else 0
        if (r.status !in 200..299 || (code != 1000 && code != 1001)) {
            throw ProtonException(code, r.status, (r.body.str("Error") ?: what) + " [$step, code $code, HTTP ${r.status}]")
        }
    }

    private fun b64(s: String): ByteArray = Base64.getDecoder().decode(s)
    private fun e64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
}
