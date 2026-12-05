package com.lamboorg.calendar.tasks.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class WrongPassphraseException : Exception("Wrong sync passphrase (the data was encrypted with a different one)")

/**
 * End-to-end encryption for the to-do sync file. Only devices that know the
 * passphrase can read or change it; servers just store random-looking bytes.
 *
 *   "LMB1" | kdf=1 | iterations u32 | salt[16] | nonce[12] | AES-256-GCM(gzip(json)) + tag
 *   key = PBKDF2-HMAC-SHA256(passphrase, salt, iterations), AAD = the 37-byte header
 */
object SyncCrypto {
    private val MAGIC = byteArrayOf('L'.code.toByte(), 'M'.code.toByte(), 'B'.code.toByte(), '1'.code.toByte())
    const val HEADER = 37
    const val DEFAULT_ITERATIONS = 600_000
    private val random = SecureRandom()

    class Header(val iterations: Int, val salt: ByteArray)

    fun header(blob: ByteArray): Header {
        if (blob.size < HEADER + 16 || !blob.copyOfRange(0, 4).contentEquals(MAGIC) || blob[4] != 1.toByte()) {
            throw IllegalArgumentException("Not a Lamboorg sync file")
        }
        val it = ByteBuffer.wrap(blob, 5, 4).int
        return Header(it, blob.copyOfRange(9, 25))
    }

    fun newHeader(): Header = Header(DEFAULT_ITERATIONS, ByteArray(16).also { random.nextBytes(it) })

    fun deriveKey(passphrase: String, h: Header): ByteArray {
        val spec = PBEKeySpec(passphrase.toCharArray(), h.salt, h.iterations, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    fun encrypt(plain: ByteArray, key: ByteArray, h: Header): ByteArray {
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val header = ByteBuffer.allocate(HEADER).put(MAGIC).put(1.toByte()).putInt(h.iterations).put(h.salt).put(nonce).array()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(header)
        return header + c.doFinal(gzip(plain))
    }

    fun decrypt(blob: ByteArray, key: ByteArray): ByteArray {
        header(blob)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, blob, 25, 12))
        c.updateAAD(blob, 0, HEADER)
        val plain = try {
            c.doFinal(blob, HEADER, blob.size - HEADER)
        } catch (e: AEADBadTagException) {
            throw WrongPassphraseException()
        }
        return gunzip(plain)
    }

    private fun gzip(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()
    private fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }
}
