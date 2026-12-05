package com.lamboorg.calendar.proton

import org.bouncycastle.bcpg.ArmoredInputStream
import org.bouncycastle.crypto.generators.OpenBSDBCrypt
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSignatureList
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.bc.BcPGPObjectFactory
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Proton's SRP-6a variant (as in ProtonMail/go-srp): 2048-bit modulus signed by Proton,
 * little-endian numbers, SHA-512 "expandHash", bcrypt password hashing.
 * The password itself never leaves the phone; Proton only gets a proof.
 */
object ProtonSrp {
    private const val BITS = 2048
    private const val LEN = BITS / 8
    private val G = BigInteger.valueOf(2)
    private val random = SecureRandom()

    class Proofs(val clientEphemeral: ByteArray, val clientProof: ByteArray, val expectedServerProof: ByteArray)

    /** Proton's public key that signs SRP moduli (from go-srp). */
    const val MODULUS_KEY =
        "-----BEGIN PGP PUBLIC KEY BLOCK-----\n" +
        "\n" +
        "xjMEXAHLgxYJKwYBBAHaRw8BAQdAFurWXXwjTemqjD7CXjXVyKf0of7n9Ctm\n" +
        "L8v9enkzggHNEnByb3RvbkBzcnAubW9kdWx1c8J3BBAWCgApBQJcAcuDBgsJ\n" +
        "BwgDAgkQNQWFxOlRjyYEFQgKAgMWAgECGQECGwMCHgEAAPGRAP9sauJsW12U\n" +
        "MnTQUZpsbJb53d0Wv55mZIIiJL2XulpWPQD/V6NglBd96lZKBmInSXX/kXat\n" +
        "Sv+y0io+LR8i2+jV+AbOOARcAcuDEgorBgEEAZdVAQUBAQdAeJHUz1c9+KfE\n" +
        "kSIgcBRE3WuXC4oj5a2/U3oASExGDW4DAQgHwmEEGBYIABMFAlwBy4MJEDUF\n" +
        "hcTpUY8mAhsMAAD/XQD8DxNI6E78meodQI+wLsrKLeHn32iLvUqJbVDhfWSU\n" +
        "WO4BAMcm1u02t4VKw++ttECPt+HUgPUq5pqQWe5Q2cW4TMsE\n" +
        "=Y4Mw\n" +
        "-----END PGP PUBLIC KEY BLOCK-----\n"

    fun expandHash(data: ByteArray): ByteArray {
        val out = ByteArray(256)
        for (i in 0 until 4) {
            val md = MessageDigest.getInstance("SHA-512")
            md.update(data)
            md.update(i.toByte())
            System.arraycopy(md.digest(), 0, out, i * 64, 64)
        }
        return out
    }

    /** Standard bcrypt, cost 10, "$2y$" prefix; returns the 60-character string. */
    fun bcrypt(password: String, salt16: ByteArray): String =
        OpenBSDBCrypt.generate("2y", password.toCharArray(), salt16.copyOf(16), 10)

    /** Auth versions 3 and 4 (every current account). */
    fun hashPassword(password: String, saltB64: String, modulus: ByteArray): ByteArray {
        val salt = Base64.getDecoder().decode(saltB64) + "proton".toByteArray(Charsets.US_ASCII)
        val crypted = bcrypt(password, salt.copyOf(16)).toByteArray(Charsets.US_ASCII)
        return expandHash(crypted + modulus)
    }

    /** Key password that unlocks the account's private keys. */
    fun mailboxPassword(password: String, keySaltB64: String): String {
        val hashed = bcrypt(password, Base64.getDecoder().decode(keySaltB64))
        return hashed.substring(hashed.length - 31)
    }

    fun toBig(le: ByteArray): BigInteger = BigInteger(1, le.reversedArray())

    fun toLe(n: BigInteger): ByteArray {
        var be = n.toByteArray()
        if (be.size > 1 && be[0] == 0.toByte()) be = be.copyOfRange(1, be.size)
        val le = be.reversedArray()
        return if (le.size >= LEN) le.copyOf(LEN) else le + ByteArray(LEN - le.size)
    }

    /** Checks Proton's signature on the modulus and returns the modulus bytes. */
    fun readModulus(signedModulus: String, verify: Boolean = true): ByteArray {
        val lines = signedModulus.replace("\r\n", "\n").split("\n")
        val start = lines.indexOfFirst { it.trim() == "-----BEGIN PGP SIGNED MESSAGE-----" }
        require(start >= 0) { "modulus is not a signed message" }
        var i = start + 1
        while (i < lines.size && lines[i].isNotBlank()) i++ // armor headers (Hash: SHA256)
        i++
        val text = ArrayList<String>()
        while (i < lines.size && lines[i].trim() != "-----BEGIN PGP SIGNATURE-----") {
            text += lines[i].let { if (it.startsWith("- ")) it.substring(2) else it }.trimEnd()
            i++
        }
        require(i < lines.size) { "modulus signature missing" }
        val cleartext = text.joinToString("\r\n")
        if (verify) {
            val sigArmor = lines.subList(i, lines.size).joinToString("\n")
            val sigs = BcPGPObjectFactory(PGPUtil.getDecoderStream(ByteArrayInputStream(sigArmor.toByteArray()))).nextObject() as? PGPSignatureList
                ?: throw SecurityException("bad modulus signature")
            val ring = PGPPublicKeyRing(ArmoredInputStream(ByteArrayInputStream(MODULUS_KEY.toByteArray())), BcKeyFingerprintCalculator())
            val ok = (0 until sigs.size()).any { idx ->
                val sig = sigs[idx]
                val key = ring.getPublicKey(sig.keyID) ?: return@any false
                sig.init(BcPGPContentVerifierBuilderProvider(), key)
                sig.update(cleartext.toByteArray(Charsets.UTF_8))
                sig.verify()
            }
            if (!ok) throw SecurityException("Proton's SRP modulus signature didn't verify")
        }
        return Base64.getDecoder().decode(cleartext.trim())
    }

    /** Client side of the handshake. [secret] is only for tests. */
    fun proofs(modulusLe: ByteArray, serverEphemeralLe: ByteArray, hashedPassword: ByteArray, secret: BigInteger? = null): Proofs {
        val n = toBig(modulusLe)
        val nMinus1 = n.subtract(BigInteger.ONE)
        val b = toBig(serverEphemeralLe)
        require(n.bitLength() == BITS) { "SRP modulus has the wrong size" }
        require(n.testBit(0) && n.testBit(1) && !n.testBit(2)) { "SRP modulus is not 3 mod 8" }
        require(b > BigInteger.ONE && b < nMinus1) { "SRP server ephemeral out of bounds" }
        val k = toBig(expandHash(toLe(G) + toLe(n))).mod(n)
        require(k > BigInteger.ONE && k < nMinus1) { "SRP multiplier out of bounds" }
        val x = toBig(hashedPassword)
        val lower = BigInteger.valueOf((BITS * 2).toLong())
        while (true) {
            val a = secret ?: BigInteger(BITS, random).mod(nMinus1)
            if (a <= lower || a >= nMinus1) { require(secret == null) { "bad test secret" }; continue }
            val aPub = G.modPow(a, n)
            val aLe = toLe(aPub)
            val bLe = toLe(b)
            val u = toBig(expandHash(aLe + bLe))
            if (u.signum() == 0) { require(secret == null); continue }
            val base = b.subtract(k.multiply(G.modPow(x, n)).mod(n)).mod(n)
            val exponent = u.multiply(x).mod(nMinus1).add(a).mod(nMinus1)
            val s = toLe(base.modPow(exponent, n))
            val m1 = expandHash(aLe + bLe + s)
            val m2 = expandHash(aLe + m1 + s)
            return Proofs(aLe, m1, m2)
        }
    }
}
