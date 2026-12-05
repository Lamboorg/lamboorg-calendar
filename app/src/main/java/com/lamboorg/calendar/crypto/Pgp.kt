package com.lamboorg.calendar.crypto

import org.bouncycastle.bcpg.ArmoredOutputStream
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPCompressedData
import org.bouncycastle.openpgp.PGPEncryptedDataList
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPLiteralData
import org.bouncycastle.openpgp.PGPPrivateKey
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPPublicKeyEncryptedData
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.PGPSessionKey
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureGenerator
import org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.bc.BcPGPObjectFactory
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyDecryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyDataDecryptorFactory
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyKeyEncryptionMethodGenerator
import org.bouncycastle.openpgp.operator.bc.BcSessionKeyDataDecryptorFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A secret key (primary or subkey) that has been unlocked with its passphrase. */
class UnlockedKey(val keyId: Long, val privateKey: PGPPrivateKey, val publicKey: PGPPublicKey)

/** A key ring with all usable secret keys unlocked. */
class UnlockedRing(val ring: PGPSecretKeyRing, val keys: List<UnlockedKey>) {
    val primaryFingerprint: String get() = ring.publicKey.fingerprint.joinToString("") { "%02x".format(it) }

    fun signingKey(): UnlockedKey =
        keys.firstOrNull { it.publicKey.isMasterKey && it.publicKey.algorithm in SIGNING_ALGOS }
            ?: keys.firstOrNull { it.publicKey.algorithm in SIGNING_ALGOS }
            ?: throw PGPException("no signing key")

    fun encryptionKey(): PGPPublicKey =
        ring.publicKeys.asSequence().filter { it.isEncryptionKey && !it.hasRevocation() }.sortedBy { it.isMasterKey }.firstOrNull()
            ?: throw PGPException("no encryption key")

    companion object {
        // RSA, RSA-sign, DSA, ECDSA, EdDSA (legacy), Ed25519, Ed448
        val SIGNING_ALGOS = setOf(1, 3, 17, 19, 22, 27, 28)
    }
}

class Decrypted(val data: ByteArray, val sessionKey: PGPSessionKey) {
    val text: String get() = String(data, Charsets.UTF_8)
}

/**
 * The OpenPGP operations Proton's calendar needs, on top of Bouncy Castle.
 * Mirrors what Proton's web client does with openpgp.js.
 */
object Pgp {
    private val random = SecureRandom()

    fun readSecretRing(armored: String): PGPSecretKeyRing =
        PGPSecretKeyRing(PGPUtil.getDecoderStream(ByteArrayInputStream(armored.toByteArray(Charsets.UTF_8))), BcKeyFingerprintCalculator())

    /** Unlocks every secret key in the ring; throws if the passphrase is wrong. */
    fun unlock(armored: String, passphrase: String): UnlockedRing {
        val ring = readSecretRing(armored)
        val decryptor = BcPBESecretKeyDecryptorBuilder(BcPGPDigestCalculatorProvider()).build(passphrase.toCharArray())
        val keys = ArrayList<UnlockedKey>()
        var lastError: Exception? = null
        for (sk in ring.secretKeys) {
            if (sk.isPrivateKeyEmpty) continue
            try {
                val pk = sk.extractPrivateKey(decryptor) ?: continue
                keys += UnlockedKey(sk.keyID, pk, sk.publicKey)
            } catch (e: Exception) {
                lastError = e
            }
        }
        if (keys.isEmpty()) throw PGPException("could not unlock key", lastError)
        return UnlockedRing(ring, keys)
    }

    /** Decrypts an armored or binary message with any of [rings]. */
    fun decrypt(message: ByteArray, rings: List<UnlockedRing>): Decrypted {
        val keys = rings.flatMap { it.keys }
        val input = PGPUtil.getDecoderStream(ByteArrayInputStream(message))
        val factory = BcPGPObjectFactory(input)
        var obj: Any? = factory.nextObject()
        while (obj != null && obj !is PGPEncryptedDataList) obj = factory.nextObject()
        val list = obj as? PGPEncryptedDataList ?: throw PGPException("not an encrypted message")
        var lastError: Exception? = null
        for (ed in list) {
            if (ed !is PGPPublicKeyEncryptedData) continue
            val exact = keys.filter { it.keyId == ed.keyID }
            val candidates = exact.ifEmpty { keys }
            for (k in candidates) {
                try {
                    val sk = ed.getSessionKey(BcPublicKeyDataDecryptorFactory(k.privateKey))
                    val clear = ed.getDataStream(BcSessionKeyDataDecryptorFactory(sk))
                    val data = readLiteral(clear)
                    if (ed.isIntegrityProtected && !ed.verify()) throw PGPException("integrity check failed")
                    return Decrypted(data, sk)
                } catch (e: Exception) {
                    lastError = e
                }
            }
        }
        throw PGPException("no key could decrypt the message", lastError)
    }

    fun decryptArmored(armored: String, rings: List<UnlockedRing>): Decrypted =
        decrypt(armored.toByteArray(Charsets.UTF_8), rings)

    /** Proton stores calendar parts as a separate key packet and data packet. */
    fun decryptSplit(keyPacket: ByteArray, dataPacket: ByteArray, rings: List<UnlockedRing>): Decrypted =
        decrypt(keyPacket + dataPacket, rings)

    /** Recovers the session key from a key packet (needed to re-encrypt edited parts). */
    fun sessionKeyOf(keyPacket: ByteArray, rings: List<UnlockedRing>): PGPSessionKey {
        // Bouncy Castle only parses key packets that are followed by a data packet,
        // so append an empty SEIPD packet; only the key packet is used.
        val factory = BcPGPObjectFactory(ByteArrayInputStream(keyPacket + byteArrayOf(0xD2.toByte(), 1, 1)))
        var obj: Any? = factory.nextObject()
        while (obj != null && obj !is PGPEncryptedDataList) obj = factory.nextObject()
        val list = obj as? PGPEncryptedDataList ?: throw PGPException("no key packet")
        val keys = rings.flatMap { it.keys }
        var lastError: Exception? = null
        for (ed in list) {
            if (ed !is PGPPublicKeyEncryptedData) continue
            for (k in keys.filter { it.keyId == ed.keyID }.ifEmpty { keys }) {
                try {
                    return ed.getSessionKey(BcPublicKeyDataDecryptorFactory(k.privateKey))
                } catch (e: Exception) {
                    lastError = e
                }
            }
        }
        throw PGPException("could not recover session key", lastError)
    }

    private fun readLiteral(stream: InputStream): ByteArray {
        var factory = BcPGPObjectFactory(stream)
        var obj: Any? = factory.nextObject()
        while (obj != null) {
            when (obj) {
                is PGPCompressedData -> {
                    factory = BcPGPObjectFactory(obj.dataStream)
                    obj = factory.nextObject()
                }
                is PGPLiteralData -> return obj.inputStream.readBytes()
                else -> obj = factory.nextObject()
            }
        }
        throw PGPException("no literal data in message")
    }

    // ---- writing --------------------------------------------------------------

    fun newSessionKey(): PGPSessionKey {
        val key = ByteArray(32).also { random.nextBytes(it) }
        return PGPSessionKey(SymmetricKeyAlgorithmTags.AES_256, key)
    }

    /** Public-key encrypted session key packet (what Proton calls a key packet). */
    fun encryptSessionKey(sessionKey: PGPSessionKey, recipient: PGPPublicKey): ByteArray {
        val key = sessionKey.key
        val info = ByteArray(key.size + 3)
        info[0] = sessionKey.algorithm.toByte()
        System.arraycopy(key, 0, info, 1, key.size)
        var check = 0
        for (b in key) check += b.toInt() and 0xff
        info[info.size - 2] = (check shr 8).toByte()
        info[info.size - 1] = check.toByte()
        return BcPublicKeyKeyEncryptionMethodGenerator(recipient)
            .setSecureRandom(random)
            .generate(sessionKey.algorithm, info)
            .encoded
    }

    /**
     * Symmetrically encrypted, integrity protected data packet (SEIPD v1) holding a
     * binary literal packet, built with an existing session key. This is what lets
     * an edited event reuse the key packets already stored on Proton's servers.
     */
    fun encryptData(sessionKey: PGPSessionKey, plaintext: ByteArray): ByteArray {
        val algo = when (sessionKey.algorithm) {
            SymmetricKeyAlgorithmTags.AES_128, SymmetricKeyAlgorithmTags.AES_192, SymmetricKeyAlgorithmTags.AES_256 -> "AES"
            else -> throw PGPException("unsupported session key algorithm ${sessionKey.algorithm}")
        }
        val literal = packet(11, byteArrayOf('b'.code.toByte(), 0, 0, 0, 0, 0) + plaintext)
        val prefix = ByteArray(16).also { random.nextBytes(it) }
        val pre = prefix + prefix.copyOfRange(14, 16)
        val mdcHeader = byteArrayOf(0xD3.toByte(), 0x14)
        val sha1 = MessageDigest.getInstance("SHA-1").run {
            update(pre); update(literal); update(mdcHeader); digest()
        }
        val inner = pre + literal + mdcHeader + sha1
        val cipher = Cipher.getInstance("$algo/CFB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sessionKey.key, algo), IvParameterSpec(ByteArray(16)))
        return packet(18, byteArrayOf(1) + cipher.doFinal(inner))
    }

    /** Armored detached signature over binary data, as Proton's signPart does. */
    fun signDetached(ring: UnlockedRing, data: ByteArray): String {
        val key = ring.signingKey()
        val gen = PGPSignatureGenerator(BcPGPContentSignerBuilder(key.publicKey.algorithm, HashAlgorithmTags.SHA256))
        gen.init(PGPSignature.BINARY_DOCUMENT, key.privateKey)
        val sub = PGPSignatureSubpacketGenerator()
        sub.setSignatureCreationTime(false, Date())
        sub.setIssuerFingerprint(false, key.publicKey)
        gen.setHashedSubpackets(sub.generate())
        gen.update(data)
        val sig = gen.generate()
        return armor { sig.encode(it) }
    }

    private fun armor(write: (OutputStream) -> Unit): String {
        val bos = ByteArrayOutputStream()
        val aos = ArmoredOutputStream(bos)
        write(aos)
        aos.close()
        return bos.toString("UTF-8")
    }

    /** New-format OpenPGP packet with the given tag. */
    private fun packet(tag: Int, body: ByteArray): ByteArray {
        val len = body.size
        val header = when {
            len < 192 -> byteArrayOf((0xC0 or tag).toByte(), len.toByte())
            len < 8384 -> {
                val l = len - 192
                byteArrayOf((0xC0 or tag).toByte(), ((l shr 8) + 192).toByte(), (l and 0xff).toByte())
            }
            else -> byteArrayOf(
                (0xC0 or tag).toByte(), 0xFF.toByte(),
                (len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte(),
            )
        }
        return header + body
    }
}
