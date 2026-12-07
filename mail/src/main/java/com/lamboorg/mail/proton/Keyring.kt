package com.lamboorg.mail.proton

import com.lamboorg.mail.crypto.MailCrypto
import com.lamboorg.mail.crypto.Pgp
import com.lamboorg.mail.crypto.UnlockedRing
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.bouncycastle.openpgp.PGPPublicKey

/** One of your Proton addresses (you@proton.me, aliases, custom domains). */
data class OwnAddress(
    val id: String,
    val email: String,
    val displayName: String,
    val signature: String,
    val enabled: Boolean,
    val order: Int,
)

/** Public keys Proton knows for a recipient. */
data class RecipientKeys(val internal: Boolean, val keys: List<PGPPublicKey>, val error: String? = null)

/** Unlocked user and address keys of one Proton account, plus a cache of other people's keys. */
class Keyring(private val api: ProtonApi, private val sessions: SessionStore) {
    private val lock = Mutex()
    private var user: List<UnlockedRing>? = null
    private val addressRings = HashMap<String, List<UnlockedRing>>()
    private var own: List<OwnAddress> = emptyList()
    private val publicCache = HashMap<String, Pair<Long, RecipientKeys>>()

    fun clear() {
        user = null
        addressRings.clear()
        own = emptyList()
        publicCache.clear()
    }

    private suspend fun userRings(): List<UnlockedRing> {
        user?.let { return it }
        val session = sessions.get() ?: throw AuthRequiredException()
        val keys = api.get("/core/v4/users").obj("User")?.arr("Keys").orEmpty()
        val rings = keys.sortedByDescending { it.int("Primary") ?: 0 }.mapNotNull { k ->
            val armored = k.str("PrivateKey") ?: return@mapNotNull null
            runCatching { Pgp.unlock(armored, session.keyPassword) }.getOrNull()
        }
        if (rings.isEmpty()) throw ProtonException(0, 0, "Could not unlock your Proton keys")
        user = rings
        return rings
    }

    suspend fun userKeys(): List<UnlockedRing> = lock.withLock { userRings() }

    private suspend fun load() {
        if (own.isNotEmpty()) return
        val session = sessions.get() ?: throw AuthRequiredException()
        val users = userRings()
        val list = ArrayList<OwnAddress>()
        for (a in api.get("/core/v4/addresses").arr("Addresses")) {
            val id = a.str("ID") ?: continue
            list += OwnAddress(
                id = id,
                email = a.str("Email") ?: continue,
                displayName = a.str("DisplayName").orEmpty(),
                signature = a.str("Signature").orEmpty(),
                enabled = (a.int("Status") ?: 1) == 1 && (a.int("Receive") ?: 1) == 1,
                order = a.int("Order") ?: 0,
            )
            val rings = a.arr("Keys").sortedByDescending { it.int("Primary") ?: 0 }.mapNotNull { k ->
                val armored = k.str("PrivateKey") ?: return@mapNotNull null
                runCatching {
                    val token = k.str("Token")
                    val pass = if (token != null) Pgp.decryptArmored(token, users).text else session.keyPassword
                    Pgp.unlock(armored, pass)
                }.getOrNull()
            }
            if (rings.isNotEmpty()) addressRings[id] = rings
        }
        own = list.sortedBy { it.order }
    }

    suspend fun addresses(): List<OwnAddress> = lock.withLock { load(); own }

    suspend fun ringsFor(addressId: String?): List<UnlockedRing> = lock.withLock {
        load()
        addressId?.let { addressRings[it] } ?: addressRings.values.flatten().ifEmpty { userRings() }
    }

    suspend fun allRings(): List<UnlockedRing> = lock.withLock { load(); addressRings.values.flatten() + userRings() }

    /** Keys Proton publishes for [email] (internal users, or WKD keys of external ones). */
    suspend fun publicKeys(email: String): RecipientKeys {
        val k = email.trim().lowercase()
        publicCache[k]?.let { (at, v) -> if (System.currentTimeMillis() - at < 30 * 60_000) return v }
        val v = try {
            val r = api.get("/core/v4/keys", mapOf("Email" to k))
            val keys = r.arr("Keys")
                .sortedByDescending { (it.int("Flags") ?: 3) and 2 }
                .flatMap { runCatching { MailCrypto.readPublicKeys(it.str("PublicKey").orEmpty()) }.getOrDefault(emptyList()) }
            RecipientKeys(internal = (r.int("RecipientType") ?: 2) == 1, keys = keys)
        } catch (e: ProtonException) {
            // 33102: no such Proton address
            RecipientKeys(internal = false, keys = emptyList(), error = if (e.code == 33102 || e.code == 33103) e.message else null)
        }
        publicCache[k] = System.currentTimeMillis() to v
        return v
    }
}
