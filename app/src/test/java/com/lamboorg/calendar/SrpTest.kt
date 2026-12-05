package com.lamboorg.calendar

import com.lamboorg.calendar.proton.ProtonSrp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.SecureRandom
import java.util.Base64

class SrpTest {
    private val signed = javaClass.getResource("/srp-modulus-signed.txt")!!.readText()
    private val modulusB64 = javaClass.getResource("/srp-modulus.txt")!!.readText().trim()

    @Test fun verifiesProtonModulusSignature() {
        assertEquals(modulusB64, Base64.getEncoder().encodeToString(ProtonSrp.readModulus(signed)))
        val tampered = runCatching { ProtonSrp.readModulus(signed.replace("W2z5", "W2z6")) }
        assertTrue(tampered.isFailure)
    }

    @Test fun bcryptMatchesReference() {
        // Reference value from the Python bcrypt package.
        assertEquals("\$2y\$10\$KBCwKxOzLha2MUDgW0PjXeWmAgWdbY1YxyFaXKMVS8bXIUxAv52w2", ProtonSrp.bcrypt("abc123", "0123456789abcdef".toByteArray()))
        assertEquals("WmAgWdbY1YxyFaXKMVS8bXIUxAv52w2", ProtonSrp.mailboxPassword("abc123", Base64.getEncoder().encodeToString("0123456789abcdef".toByteArray())))
    }

    @Test fun handshakeAgreesWithServerSide() {
        val modulus = ProtonSrp.readModulus(signed)
        val n = ProtonSrp.toBig(modulus)
        val g = BigInteger.valueOf(2)
        val hashed = ProtonSrp.hashPassword("abc123", "yKlc5/CvObfoiw==", modulus)
        val v = g.modPow(ProtonSrp.toBig(hashed), n)
        val k = ProtonSrp.toBig(ProtonSrp.expandHash(ProtonSrp.toLe(g) + modulus)).mod(n)
        val b = BigInteger(2048, SecureRandom()).mod(n)
        val bPub = ProtonSrp.toLe(k.multiply(v).add(g.modPow(b, n)).mod(n))
        val p = ProtonSrp.proofs(modulus, bPub, hashed)
        val u = ProtonSrp.toBig(ProtonSrp.expandHash(p.clientEphemeral + bPub))
        val s = ProtonSrp.toLe(ProtonSrp.toBig(p.clientEphemeral).multiply(v.modPow(u, n)).mod(n).modPow(b, n))
        val m1 = ProtonSrp.expandHash(p.clientEphemeral + bPub + s)
        assertArrayEquals(m1, p.clientProof)
        assertArrayEquals(ProtonSrp.expandHash(p.clientEphemeral + m1 + s), p.expectedServerProof)
    }
}
