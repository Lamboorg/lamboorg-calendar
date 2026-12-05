package com.lamboorg.calendar

import com.lamboorg.calendar.crypto.Pgp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * Proton-shaped data made by openpgp.js (tools/pgp-interop/gen-vectors.mjs) must decrypt here,
 * and what we produce is written out for CI to verify with openpgp.js.
 */
class PgpInteropTest {
    private val vec: JsonObject = Json.parseToJsonElement(javaClass.getResource("/proton-vectors.json")!!.readText()).jsonObject
    private fun s(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.content
    private fun b64(x: String) = Base64.getMimeDecoder().decode(x)
    private fun e64(x: ByteArray) = Base64.getEncoder().encodeToString(x)

    @Test fun keyChainAndEventRoundTrip() {
        val user = Pgp.unlock(s(vec, "userKey"), s(vec, "keyPassword"))
        val addrObj = vec["addressKey"]!!.jsonObject
        val token = Pgp.decryptArmored(s(addrObj, "Token"), listOf(user)).text
        val address = Pgp.unlock(s(addrObj, "PrivateKey"), token)
        val calPass = Pgp.decryptArmored(s(vec, "memberPassphrase"), listOf(address)).text
        assertEquals(s(vec, "calendarPassphrase"), calPass)
        val calendar = Pgp.unlock(s(vec, "calendarKey"), calPass)

        val event = vec["event"]!!.jsonObject
        val keyPacket = s(event, "SharedKeyPacket")
        val encPart = event["SharedEvents"]!!.jsonArray[1].jsonObject
        val decrypted = Pgp.decryptSplit(b64(keyPacket), b64(s(encPart, "Data")), listOf(calendar))
        assertEquals(s(vec["expected"]!!.jsonObject, "sharedEncrypted"), decrypted.text)

        // New event: fresh session key + key packet. Edited event: reuse the stored key packet's session key.
        val text = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Lamboorg//test//EN\r\nBEGIN:VEVENT\r\nUID:x@proton.me\r\nSUMMARY:Hello 日本 ü\r\nEND:VEVENT\r\nEND:VCALENDAR"
        val sk = Pgp.newSessionKey()
        val kp = Pgp.encryptSessionKey(sk, calendar.encryptionKey())
        val dp = Pgp.encryptData(sk, text.toByteArray())
        assertEquals(text, Pgp.decryptSplit(kp, dp, listOf(calendar)).text)
        val reused = Pgp.sessionKeyOf(b64(keyPacket), listOf(calendar))
        val edited = decrypted.text.replace("Dentist", "Dentist (moved)")
        val dp2 = Pgp.encryptData(reused, edited.toByteArray())
        assertEquals(edited, Pgp.decryptSplit(b64(keyPacket), dp2, listOf(calendar)).text)

        val signedText = s(event["SharedEvents"]!!.jsonArray[0].jsonObject, "Data")
        val out = buildJsonObject {
            putJsonArray("parts") {
                addJsonObject { put("name", "new"); put("keyPacket", e64(kp)); put("dataPacket", e64(dp)); put("plaintext", text); put("signature", Pgp.signDetached(address, text.toByteArray())) }
                addJsonObject { put("name", "edit"); put("keyPacket", keyPacket); put("dataPacket", e64(dp2)); put("plaintext", edited); put("signature", Pgp.signDetached(address, edited.toByteArray())) }
            }
            putJsonArray("signatures") {
                addJsonObject { put("name", "signed part"); put("plaintext", signedText); put("signature", Pgp.signDetached(address, signedText.toByteArray())) }
            }
        }
        val dir = File("build/pgp-interop").apply { mkdirs() }
        File(dir, "app-out.json").writeText(out.toString())
    }
}
