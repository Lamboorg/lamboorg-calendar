package com.lamboorg.mail.crypto

import org.bouncycastle.openpgp.PGPCompressedData
import org.bouncycastle.openpgp.PGPEncryptedDataList
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPLiteralData
import org.bouncycastle.openpgp.PGPOnePassSignature
import org.bouncycastle.openpgp.PGPOnePassSignatureList
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPPublicKeyEncryptedData
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSessionKey
import org.bouncycastle.openpgp.PGPSignatureList
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.bc.BcPGPObjectFactory
import org.bouncycastle.openpgp.bc.BcPGPPublicKeyRingCollection
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyDataDecryptorFactory
import org.bouncycastle.openpgp.operator.bc.BcSessionKeyDataDecryptorFactory
import java.io.ByteArrayInputStream
import java.io.InputStream

/** Signature result, same four states Proton's clients use. */
enum class Verification { NOT_SIGNED, NOT_VERIFIED, VALID, INVALID }

class Opened(val data: ByteArray, val sessionKey: PGPSessionKey, val verification: Verification)

/** A body encrypted once with a fresh session key: the data packet plus the key to hand out per recipient. */
class SplitMessage(val sessionKey: PGPSessionKey, val dataPacket: ByteArray)

/** OpenPGP for mail on top of [Pgp]: verify signatures, read public keys, split messages for sending. */
object MailCrypto {

    fun readPublicKeys(armored: String): List<PGPPublicKey> {
        if (armored.isBlank()) return emptyList()
        val input = PGPUtil.getDecoderStream(ByteArrayInputStream(armored.toByteArray(Charsets.UTF_8)))
        val rings = BcPGPPublicKeyRingCollection(input)
        val out = ArrayList<PGPPublicKey>()
        for (ring in rings.keyRings) for (k in (ring as PGPPublicKeyRing).publicKeys) out += k
        return out
    }

    /** The key to encrypt to: the newest usable encryption subkey of the first ring. */
    fun encryptionKey(keys: List<PGPPublicKey>): PGPPublicKey? =
        keys.filter { it.isEncryptionKey && !it.hasRevocation() }.sortedBy { it.isMasterKey }.firstOrNull()

    /**
     * Decrypts with any of [rings] and checks an inline signature against [verifyKeys].
     * With no keys to check against, a signed message comes back as NOT_VERIFIED.
     */
    fun open(message: ByteArray, rings: List<UnlockedRing>, verifyKeys: List<PGPPublicKey>): Opened {
        val keys = rings.flatMap { it.keys }
        val factory = BcPGPObjectFactory(PGPUtil.getDecoderStream(ByteArrayInputStream(message)))
        var obj: Any? = factory.nextObject()
        while (obj != null && obj !is PGPEncryptedDataList) obj = factory.nextObject()
        val list = obj as? PGPEncryptedDataList ?: throw PGPException("not an encrypted message")
        var lastError: Exception? = null
        for (ed in list) {
            if (ed !is PGPPublicKeyEncryptedData) continue
            for (k in keys.filter { it.keyId == ed.keyID }.ifEmpty { keys }) {
                val sk = try {
                    ed.getSessionKey(BcPublicKeyDataDecryptorFactory(k.privateKey))
                } catch (e: Exception) {
                    lastError = e
                    continue
                }
                val clear = ed.getDataStream(BcSessionKeyDataDecryptorFactory(sk))
                val (data, verification) = readVerified(clear, verifyKeys)
                if (ed.isIntegrityProtected && !ed.verify()) throw PGPException("integrity check failed")
                return Opened(data, sk, verification)
            }
        }
        throw PGPException("no key could decrypt the message", lastError)
    }

    fun openArmored(armored: String, rings: List<UnlockedRing>, verifyKeys: List<PGPPublicKey>): Opened =
        open(armored.toByteArray(Charsets.UTF_8), rings, verifyKeys)

    private fun readVerified(stream: InputStream, verifyKeys: List<PGPPublicKey>): Pair<ByteArray, Verification> {
        var factory = BcPGPObjectFactory(stream)
        var ops: PGPOnePassSignature? = null
        var signed = false
        var data: ByteArray? = null
        var result: Verification? = null
        var obj: Any? = factory.nextObject()
        while (obj != null) {
            when (obj) {
                is PGPCompressedData -> {
                    factory = BcPGPObjectFactory(obj.dataStream)
                    obj = factory.nextObject()
                    continue
                }
                is PGPOnePassSignatureList -> {
                    signed = true
                    for (i in 0 until obj.size()) {
                        val o = obj[i]
                        val key = verifyKeys.firstOrNull { it.keyID == o.keyID } ?: continue
                        o.init(BcPGPContentVerifierBuilderProvider(), key)
                        ops = o
                        break
                    }
                }
                is PGPLiteralData -> {
                    val bytes = obj.inputStream.readBytes()
                    data = bytes
                    ops?.update(bytes)
                }
                is PGPSignatureList -> {
                    signed = true
                    val o = ops
                    result = if (o == null) {
                        Verification.NOT_VERIFIED
                    } else {
                        val sig = (0 until obj.size()).map { obj[it] }.firstOrNull { it.keyID == o.keyID }
                        if (sig != null && runCatching { o.verify(sig) }.getOrDefault(false)) Verification.VALID else Verification.INVALID
                    }
                }
            }
            obj = factory.nextObject()
        }
        val bytes = data ?: throw PGPException("no literal data in message")
        return bytes to (result ?: if (signed) Verification.NOT_VERIFIED else Verification.NOT_SIGNED)
    }

    /** Body signed by [signer], encrypted with a fresh session key (go-proton-api's encSplit). */
    fun signAndSplit(body: ByteArray, signer: UnlockedRing): SplitMessage {
        val sk = Pgp.newSessionKey()
        return SplitMessage(sk, Pgp.encryptPackets(sk, Pgp.signedInner(body, signer)))
    }

    /** What a draft's Body holds: encrypted to your own address key and signed. */
    fun draftBody(body: ByteArray, own: UnlockedRing): String = Pgp.encryptAndSignArmored(body, own.encryptionKey(), own)

    fun keyPacket(sessionKey: PGPSessionKey, to: PGPPublicKey): ByteArray = Pgp.encryptSessionKey(sessionKey, to)

    /** Armored detached signature over text (canonical line endings), as openpgp.js signs textData. */
    fun signText(ring: UnlockedRing, text: String): String {
        val key = ring.signingKey()
        val gen = org.bouncycastle.openpgp.PGPSignatureGenerator(
            org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder(key.publicKey.algorithm, org.bouncycastle.bcpg.HashAlgorithmTags.SHA256),
        )
        gen.init(org.bouncycastle.openpgp.PGPSignature.CANONICAL_TEXT_DOCUMENT, key.privateKey)
        val sub = org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator()
        sub.setSignatureCreationTime(false, java.util.Date())
        sub.setIssuerFingerprint(false, key.publicKey)
        gen.setHashedSubpackets(sub.generate())
        gen.update(text.toByteArray(Charsets.UTF_8))
        val sig = gen.generate()
        val bos = java.io.ByteArrayOutputStream()
        val aos = org.bouncycastle.bcpg.ArmoredOutputStream(bos)
        sig.encode(aos)
        aos.close()
        return bos.toString("UTF-8")
    }

    fun sessionKeyAlgorithm(sk: PGPSessionKey): String = when (sk.algorithm) {
        7 -> "aes128"
        8 -> "aes192"
        9 -> "aes256"
        else -> "aes256"
    }
}
