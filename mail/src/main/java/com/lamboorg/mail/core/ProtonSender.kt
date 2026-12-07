package com.lamboorg.mail.core

import android.util.Base64
import com.lamboorg.mail.crypto.MailCrypto
import com.lamboorg.mail.crypto.Pgp
import com.lamboorg.mail.data.MessageEntity
import com.lamboorg.mail.proton.OwnAddress
import com.lamboorg.mail.proton.obj
import com.lamboorg.mail.proton.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

/** An attachment of a draft: uploaded to Proton (keyPackets), or kept in a local file for IMAP. */
data class DraftAttachment(
    val id: String,
    val name: String,
    val size: Long,
    val mimeType: String,
    val keyPackets: String = "",
    val localPath: String? = null,
)

/** Drafts and sending, per account type. */
interface MailSender {
    suspend fun security(address: String): RecipientSecurity
    suspend fun save(d: DraftState): String
    suspend fun upload(d: DraftState, draftId: String, name: String, mimeType: String, bytes: ByteArray, inlineCid: String? = null): DraftAttachment
    suspend fun removeAttachment(attachmentId: String)
    suspend fun deleteDraft(draftId: String)
    suspend fun send(d: DraftState, draftId: String): MessageEntity?
}

data class DraftState(
    val accountId: String,
    val draftId: String? = null,
    val from: OwnAddress? = null,
    val to: List<MailAddress> = emptyList(),
    val cc: List<MailAddress> = emptyList(),
    val bcc: List<MailAddress> = emptyList(),
    val subject: String = "",
    /** What you typed (plain text). */
    val text: String = "",
    /** Quoted original + signature, already HTML. */
    val quoteHtml: String = "",
    val signatureHtml: String = "",
    val attachments: List<DraftAttachment> = emptyList(),
    val parentId: String? = null,
    /** Proton draft action: 0 reply, 1 reply all, 2 forward, -1 new. */
    val action: Int = -1,
    val expiresInSeconds: Long = 0,
    val scheduleAt: Long = 0,
) {
    val recipients: List<MailAddress> get() = (to + cc + bcc).distinctBy { it.address.lowercase() }

    fun html(): String {
        val typed = HtmlCleaner.plainToHtml(text).removePrefix("""<div class="lm-plain">""").removeSuffix("</div>")
        val sb = StringBuilder("""<div style="font-family: Arial, sans-serif; font-size: 14px;">""")
        sb.append(typed)
        sb.append("</div>")
        if (signatureHtml.isNotBlank()) sb.append("""<div style="font-family: Arial, sans-serif; font-size: 14px;"><br></div><div class="protonmail_signature_block">""").append(signatureHtml).append("</div>")
        if (quoteHtml.isNotBlank()) sb.append(quoteHtml)
        return sb.toString()
    }
}

/** How each recipient will receive the message (for the lock icons in the composer). */
data class RecipientSecurity(val address: String, val endToEnd: Boolean, val error: String? = null)

/** Drafts, attachments and sending for Proton, following go-proton-api / Proton's web client. */
class ProtonSender(private val pm: ProtonMail) : MailSender {

    override suspend fun security(address: String): RecipientSecurity {
        val k = pm.keyring.publicKeys(address)
        return RecipientSecurity(address, k.internal && k.keys.isNotEmpty(), k.error)
    }

    private suspend fun ring(from: OwnAddress) = pm.keyring.ringsFor(from.id).first()

    private fun JsonObjectBuilder.addresses(key: String, list: List<MailAddress>) {
        putJsonArray(key) { list.forEach { a -> addJsonObject { put("Name", a.name); put("Address", a.address) } } }
    }

    private suspend fun messageJson(d: DraftState): JsonObject {
        val from = d.from ?: throw IllegalStateException("Pick an address to send from")
        val body = MailCrypto.draftBody(d.html().toByteArray(Charsets.UTF_8), ring(from))
        return buildJsonObject {
            addresses("ToList", d.to)
            addresses("CCList", d.cc)
            addresses("BCCList", d.bcc)
            put("Subject", d.subject)
            put("Unread", 0)
            putJsonObject("Sender") { put("Name", from.displayName); put("Address", from.email) }
            put("AddressID", from.id)
            put("Body", body)
            put("MIMEType", "text/html")
        }
    }

    /** Creates or updates the draft on Proton; returns its ID. */
    override suspend fun save(d: DraftState): String {
        val message = messageJson(d)
        val res = if (d.draftId == null) {
            pm.api.post("/mail/v4/messages", buildJsonObject {
                put("Message", message)
                if (d.parentId != null && d.action >= 0) {
                    put("ParentID", d.parentId)
                    put("Action", d.action)
                }
            })
        } else {
            pm.api.put("/mail/v4/messages/${d.draftId}", buildJsonObject { put("Message", message) })
        }
        return res.obj("Message")?.str("ID") ?: d.draftId ?: throw IllegalStateException("Proton didn't return the draft")
    }

    override suspend fun upload(d: DraftState, draftId: String, name: String, mimeType: String, bytes: ByteArray, inlineCid: String?): DraftAttachment {
        val from = d.from ?: throw IllegalStateException("No sender address")
        val r = ring(from)
        val sk = Pgp.newSessionKey()
        val keyPackets = Pgp.encryptSessionKey(sk, r.encryptionKey())
        val data = Pgp.encryptData(sk, bytes)
        val signature = Pgp.signDetachedBinary(r, bytes)
        val octet = "application/octet-stream".toMediaType()
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("Filename", name)
            .addFormDataPart("MessageID", draftId)
            .addFormDataPart("MIMEType", mimeType)
            .addFormDataPart("Disposition", if (inlineCid != null) "inline" else "attachment")
            .apply { if (inlineCid != null) addFormDataPart("ContentID", inlineCid) }
            .addFormDataPart("KeyPackets", "blob", keyPackets.toRequestBody(octet))
            .addFormDataPart("DataPacket", "blob", data.toRequestBody(octet))
            .addFormDataPart("Signature", "blob", signature.toRequestBody(octet))
            .build()
        val res = pm.api.postMultipart("/mail/v4/attachments", form)
        val id = res.obj("Attachment")?.str("ID") ?: throw IllegalStateException("Upload failed")
        return DraftAttachment(id, name, bytes.size.toLong(), mimeType, keyPackets = Base64.encodeToString(keyPackets, Base64.NO_WRAP))
    }

    override suspend fun removeAttachment(attachmentId: String) {
        pm.api.delete("/mail/v4/attachments/$attachmentId")
    }

    override suspend fun deleteDraft(draftId: String) = pm.deleteForever(listOf(draftId))

    /**
     * Sends the saved draft. Proton recipients get it end-to-end encrypted (the body key wrapped
     * for their key); everyone else gets it from Proton's servers the normal way.
     */
    override suspend fun send(d: DraftState, draftId: String): MessageEntity? {
        val from = d.from ?: throw IllegalStateException("No sender address")
        val r = ring(from)
        val rings = pm.keyring.ringsFor(from.id)
        val split = MailCrypto.signAndSplit(d.html().toByteArray(Charsets.UTF_8), r)
        val attKeys = d.attachments.associate { a ->
            a.id to Pgp.sessionKeyOf(Base64.decode(a.keyPackets, Base64.DEFAULT), rings)
        }
        var type = 0
        var anyClear = false
        val addresses = buildJsonObject {
            for (rcpt in d.recipients) {
                val keys = pm.keyring.publicKeys(rcpt.address)
                keys.error?.let { throw IllegalStateException("${rcpt.address}: $it") }
                val encKey = if (keys.internal) MailCrypto.encryptionKey(keys.keys) else null
                if (encKey != null) {
                    type = type or 1
                    putJsonObject(rcpt.address) {
                        put("Type", 1)
                        put("Signature", 1)
                        put("BodyKeyPacket", b64(MailCrypto.keyPacket(split.sessionKey, encKey)))
                        putJsonObject("AttachmentKeyPackets") {
                            for ((id, sk) in attKeys) put(id, b64(MailCrypto.keyPacket(sk, encKey)))
                        }
                    }
                } else {
                    type = type or 4
                    anyClear = true
                    putJsonObject(rcpt.address) {
                        put("Type", 4)
                        put("Signature", 0)
                    }
                }
            }
        }
        val pkg = buildJsonObject {
            put("Addresses", addresses)
            put("MIMEType", "text/html")
            put("Type", type)
            put("Body", b64(split.dataPacket))
            if (anyClear) {
                putJsonObject("BodyKey") {
                    put("Key", b64(split.sessionKey.key))
                    put("Algorithm", MailCrypto.sessionKeyAlgorithm(split.sessionKey))
                }
                putJsonObject("AttachmentKeys") {
                    for ((id, sk) in attKeys) putJsonObject(id) {
                        put("Key", b64(sk.key))
                        put("Algorithm", MailCrypto.sessionKeyAlgorithm(sk))
                    }
                }
            }
        }
        val res = pm.api.post("/mail/v4/messages/$draftId", buildJsonObject {
            putJsonArray("Packages") { add(pkg) }
            put("AutoSaveContacts", 1)
            if (d.expiresInSeconds > 0) put("ExpiresIn", d.expiresInSeconds)
            if (d.scheduleAt > 0) put("DeliveryTime", d.scheduleAt)
        })
        return res.obj("Sent")?.let { pm.entity(it) }
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
}

/** IMAP accounts: drafts stay on the phone, sending goes over SMTP. */
class ImapSender(
    private val imap: ImapMail,
    private val cacheDir: java.io.File,
    private val sentFolder: suspend () -> String?,
    private val parentOf: suspend (String) -> MessageEntity?,
) : MailSender {
    override suspend fun security(address: String) = RecipientSecurity(address, endToEnd = false)

    override suspend fun save(d: DraftState): String = d.draftId ?: "local-${java.util.UUID.randomUUID()}"

    override suspend fun upload(d: DraftState, draftId: String, name: String, mimeType: String, bytes: ByteArray, inlineCid: String?): DraftAttachment {
        val dir = java.io.File(cacheDir, "outbox/$draftId").apply { mkdirs() }
        val id = java.util.UUID.randomUUID().toString()
        val file = java.io.File(dir, id)
        file.writeBytes(bytes)
        return DraftAttachment(id, name, bytes.size.toLong(), mimeType, localPath = file.absolutePath)
    }

    override suspend fun removeAttachment(attachmentId: String) {}

    override suspend fun deleteDraft(draftId: String) {
        java.io.File(cacheDir, "outbox/$draftId").deleteRecursively()
    }

    override suspend fun send(d: DraftState, draftId: String): MessageEntity? {
        val files = d.attachments.mapNotNull { a -> a.localPath?.let { p -> a to java.io.File(p).readBytes() } }
        imap.send(d, files, sentFolder(), d.parentId?.let { parentOf(it) })
        deleteDraft(draftId)
        return null
    }
}
