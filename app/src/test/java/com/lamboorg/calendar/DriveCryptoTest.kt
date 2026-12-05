package com.lamboorg.calendar

import com.lamboorg.calendar.crypto.Pgp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.bouncycastle.bcpg.ArmoredOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

/** Drive-style output (node key, signed names, blocks); CI checks it with openpgp.js (tools/pgp-interop/verify-drive.mjs). */
class DriveCryptoTest {
    private val vec: JsonObject = Json.parseToJsonElement(javaClass.getResource("/proton-vectors.json")!!.readText()).jsonObject
    private fun s(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.content
    private fun e64(x: ByteArray) = Base64.getEncoder().encodeToString(x)

    @Test fun driveShapes() {
        val user = Pgp.unlock(s(vec, "userKey"), s(vec, "keyPassword"))
        val addrObj = vec["addressKey"]!!.jsonObject
        val address = Pgp.unlock(s(addrObj, "PrivateKey"), Pgp.decryptArmored(s(addrObj, "Token"), listOf(user)).text)

        val pass = Pgp.randomPassphrase()
        val (armoredKey, node) = Pgp.generateKey(pass)
        val name = Pgp.encryptAndSignArmored("Lamboorg".toByteArray(), node.encryptionKey(), address)
        assertEquals("Lamboorg", Pgp.decryptArmored(name, listOf(node)).text)

        val block = "hello drive block ü".toByteArray()
        val sk = Pgp.newSessionKey()
        val data = Pgp.encryptData(sk, block)
        assertArrayEquals(block, Pgp.decryptWithSessionKey(data, sk))
        assertArrayEquals(sk.key, Pgp.sessionKeyOf(Pgp.encryptSessionKey(sk, node.encryptionKey()), listOf(node)).key)

        val signerPub = ByteArrayOutputStream().also { bos -> ArmoredOutputStream(bos).use { a -> address.ring.publicKeys.forEach { it.encode(a) } } }.toString()
        val out = buildJsonObject {
            put("key", armoredKey)
            put("pass", pass)
            put("signerPub", signerPub)
            put("signedEncrypted", name)
            put("sessionKey", e64(sk.key))
            put("skAlgo", sk.algorithm)
            put("dataPacket", e64(data))
            put("encryptedWithSk", Pgp.encryptArmored(Pgp.signDetachedBinary(address, block), node.encryptionKey(), sk))
            put("skSig", Pgp.signDetached(node, sk.key))
        }
        val dir = File("build/pgp-interop").apply { mkdirs() }
        File(dir, "drive-out.json").writeText(out.toString())
    }
}
