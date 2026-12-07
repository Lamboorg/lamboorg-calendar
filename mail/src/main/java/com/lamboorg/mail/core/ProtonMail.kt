package com.lamboorg.mail.core

import com.lamboorg.mail.crypto.MailCrypto
import com.lamboorg.mail.crypto.Pgp
import com.lamboorg.mail.crypto.Verification
import com.lamboorg.mail.data.FolderEntity
import com.lamboorg.mail.data.FolderKind
import com.lamboorg.mail.data.MessageEntity
import com.lamboorg.mail.data.SystemFolder
import com.lamboorg.mail.proton.Keyring
import com.lamboorg.mail.proton.ProtonApi
import com.lamboorg.mail.proton.arr
import com.lamboorg.mail.proton.int
import com.lamboorg.mail.proton.long
import com.lamboorg.mail.proton.obj
import com.lamboorg.mail.proton.str
import com.lamboorg.mail.proton.strings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File

/** What one call to Proton's event loop told us. */
class ProtonEvents(
    val nextEventId: String,
    val more: Boolean,
    val refresh: Boolean,
    val created: List<MessageEntity>,
    /** Raw message objects of updates; flag updates only carry the fields that changed. */
    val updated: List<JsonObject>,
    val deleted: List<String>,
    val counts: Map<String, Pair<Int, Int>>,
    val labelsChanged: Boolean,
    val contactsChanged: Boolean,
)

/** Proton Mail's API for one account. */
class ProtonMail(val accountId: String, val api: ProtonApi, val keyring: Keyring, private val cacheDir: File) {

    // ---- folders & labels ------------------------------------------------------------

    suspend fun folders(): List<FolderEntity> {
        val system = listOf(
            SystemFolder.INBOX to "Inbox", SystemFolder.DRAFTS to "Drafts", SystemFolder.SENT to "Sent",
            SystemFolder.STARRED to "Starred", SystemFolder.ARCHIVE to "Archive", SystemFolder.SPAM to "Spam",
            SystemFolder.TRASH to "Trash", SystemFolder.ALL_MAIL to "All mail", SystemFolder.SCHEDULED to "Scheduled",
            SystemFolder.SNOOZED to "Snoozed",
        ).mapIndexed { i, (id, name) -> FolderEntity(accountId, id, name, FolderKind.SYSTEM, position = i) }
        val custom = ArrayList<FolderEntity>()
        for (type in listOf(3, 1)) { // 3 = folders, 1 = labels
            val list = runCatching { api.get("/core/v4/labels", mapOf("Type" to type)).arr("Labels") }.getOrDefault(emptyList())
            for (l in list) {
                val id = l.str("ID") ?: continue
                custom += FolderEntity(
                    accountId = accountId,
                    id = id,
                    name = l.str("Name") ?: id,
                    kind = if (type == 3) FolderKind.FOLDER else FolderKind.LABEL,
                    color = l.str("Color"),
                    position = l.int("Order") ?: 0,
                    parentId = l.str("ParentID"),
                )
            }
        }
        return system + custom
    }

    suspend fun counts(): Map<String, Pair<Int, Int>> =
        api.get("/mail/v4/messages/count").arr("Counts").associate { c ->
            (c.str("LabelID") ?: "") to ((c.int("Unread") ?: 0) to (c.int("Total") ?: 0))
        }

    suspend fun createLabel(name: String, color: String, folder: Boolean): String? =
        api.post("/core/v4/labels", buildJsonObject {
            put("Name", name)
            put("Color", color)
            put("Type", if (folder) 3 else 1)
        }).obj("Label")?.str("ID")

    suspend fun deleteLabel(id: String) { api.delete("/core/v4/labels/$id") }

    // ---- listing ----------------------------------------------------------------------

    suspend fun list(labelId: String, page: Int, pageSize: Int = 50): List<MessageEntity> =
        api.get(
            "/mail/v4/messages",
            mapOf("LabelID" to labelId, "Page" to page, "PageSize" to pageSize, "Sort" to "Time", "Desc" to 1),
        ).arr("Messages").mapNotNull { entity(it) }

    suspend fun search(keyword: String, labelId: String = SystemFolder.ALL_MAIL): List<MessageEntity> =
        api.get(
            "/mail/v4/messages",
            mapOf("LabelID" to labelId, "Keyword" to keyword, "Page" to 0, "PageSize" to 100, "Sort" to "Time", "Desc" to 1),
        ).arr("Messages").mapNotNull { entity(it) }

    suspend fun conversation(id: String): List<MessageEntity> =
        api.get("/mail/v4/conversations/$id").arr("Messages").mapNotNull { entity(it) }

    suspend fun message(id: String): JsonObject =
        api.get("/mail/v4/messages/$id").obj("Message") ?: throw IllegalStateException("Message not found")

    fun entity(j: JsonObject): MessageEntity? {
        val id = j.str("ID") ?: return null
        val labels = j.strings("LabelIDs")
        val sender = j.obj("Sender")
        val flags = j.long("Flags") ?: 0L
        fun addrs(key: String) = j.arr(key).map { MailAddress(it.str("Name").orEmpty(), it.str("Address").orEmpty()) }.toJson()
        return MessageEntity(
            accountId = accountId,
            id = id,
            threadId = j.str("ConversationID") ?: id,
            subject = j.str("Subject").orEmpty(),
            fromName = sender?.str("Name").orEmpty(),
            fromAddress = sender?.str("Address").orEmpty(),
            toList = addrs("ToList"),
            ccList = addrs("CCList"),
            bccList = addrs("BCCList"),
            replyTo = addrs("ReplyTos"),
            time = j.long("Time") ?: 0,
            size = j.long("Size") ?: 0,
            unread = (j.int("Unread") ?: 0) == 1,
            starred = SystemFolder.STARRED in labels,
            labels = labels.joinToString(",", prefix = ",", postfix = ","),
            flags = flags,
            numAttachments = j.int("NumAttachments") ?: 0,
            addressId = j.str("AddressID"),
            isDraft = flags and (MsgFlag.RECEIVED or MsgFlag.SENT) == 0L,
            expiresAt = j.long("ExpirationTime") ?: 0,
            snoozeUntil = j.long("SnoozeTime") ?: 0,
            externalId = j.str("ExternalID"),
        )
    }

    /** Applies a (possibly partial) update from the event loop to what we have stored. */
    fun merge(existing: MessageEntity?, j: JsonObject): MessageEntity? {
        if (existing == null) return if (j.containsKey("Subject") && j.containsKey("Sender")) entity(j) else null
        if (j.containsKey("Subject") && j.containsKey("Sender") && j.containsKey("LabelIDs")) {
            return entity(j)?.copy(snippet = existing.snippet)
        }
        var labels = existing.labels.trim(',').split(',').filter { it.isNotEmpty() }.toMutableSet()
        if (j.containsKey("LabelIDs")) labels = j.strings("LabelIDs").toMutableSet()
        labels.addAll(j.strings("LabelIDsAdded"))
        labels.removeAll(j.strings("LabelIDsRemoved").toSet())
        val flags = j.long("Flags") ?: existing.flags
        return existing.copy(
            subject = j.str("Subject") ?: existing.subject,
            unread = j.int("Unread")?.let { it == 1 } ?: existing.unread,
            labels = labels.joinToString(",", prefix = ",", postfix = ","),
            starred = SystemFolder.STARRED in labels,
            flags = flags,
            isDraft = flags and (MsgFlag.RECEIVED or MsgFlag.SENT) == 0L,
            time = j.long("Time") ?: existing.time,
            numAttachments = j.int("NumAttachments") ?: existing.numAttachments,
            expiresAt = j.long("ExpirationTime") ?: existing.expiresAt,
            snoozeUntil = j.long("SnoozeTime") ?: existing.snoozeUntil,
        )
    }

    // ---- actions (message level and conversation level) ------------------------------------

    private fun ids(list: List<String>) = buildJsonObject { putJsonArray("IDs") { list.forEach { add(JsonPrimitive(it)) } } }
    private fun idsWithLabel(list: List<String>, label: String) = buildJsonObject {
        putJsonArray("IDs") { list.forEach { add(JsonPrimitive(it)) } }
        put("LabelID", label)
    }

    suspend fun markRead(messageIds: List<String>) { chunked(messageIds) { api.put("/mail/v4/messages/read", ids(it)) } }
    suspend fun markUnread(messageIds: List<String>) { chunked(messageIds) { api.put("/mail/v4/messages/unread", ids(it)) } }
    suspend fun label(messageIds: List<String>, labelId: String) { chunked(messageIds) { api.put("/mail/v4/messages/label", idsWithLabel(it, labelId)) } }
    suspend fun unlabel(messageIds: List<String>, labelId: String) { chunked(messageIds) { api.put("/mail/v4/messages/unlabel", idsWithLabel(it, labelId)) } }
    suspend fun deleteForever(messageIds: List<String>) { chunked(messageIds) { api.put("/mail/v4/messages/delete", ids(it)) } }

    suspend fun labelConversations(threadIds: List<String>, labelId: String) { chunked(threadIds) { api.put("/mail/v4/conversations/label", idsWithLabel(it, labelId)) } }
    suspend fun unlabelConversations(threadIds: List<String>, labelId: String) { chunked(threadIds) { api.put("/mail/v4/conversations/unlabel", idsWithLabel(it, labelId)) } }
    suspend fun readConversations(threadIds: List<String>) { chunked(threadIds) { api.put("/mail/v4/conversations/read", ids(it)) } }
    suspend fun unreadConversations(threadIds: List<String>, labelId: String) { chunked(threadIds) { api.put("/mail/v4/conversations/unread", idsWithLabel(it, labelId)) } }
    suspend fun deleteConversations(threadIds: List<String>, labelId: String) { chunked(threadIds) { api.put("/mail/v4/conversations/delete", idsWithLabel(it, labelId)) } }

    suspend fun snoozeConversations(threadIds: List<String>, untilSeconds: Long) {
        chunked(threadIds) {
            api.put("/mail/v4/conversations/snooze", buildJsonObject {
                putJsonArray("IDs") { it.forEach { id -> add(JsonPrimitive(id)) } }
                put("SnoozeTime", untilSeconds)
            })
        }
    }

    suspend fun emptyFolder(labelId: String) { api.delete("/mail/v4/messages/empty", mapOf("LabelID" to labelId)) }

    suspend fun unsubscribe(messageId: String) { api.post("/mail/v4/messages/$messageId/unsubscribe", buildJsonObject { }) }
    suspend fun markHam(messageId: String) { api.put("/mail/v4/messages/$messageId/mark/ham", buildJsonObject { }) }

    private suspend fun chunked(list: List<String>, block: suspend (List<String>) -> Unit) {
        for (c in list.distinct().chunked(150)) block(c)
    }

    // ---- events ---------------------------------------------------------------------------

    suspend fun latestEventId(): String = api.get("/core/v4/events/latest").str("EventID") ?: throw IllegalStateException("No event ID")

    suspend fun events(since: String): ProtonEvents {
        val r = api.get("/core/v4/events/$since")
        val created = ArrayList<MessageEntity>()
        val updated = ArrayList<JsonObject>()
        val deleted = ArrayList<String>()
        for (e in r.arr("Messages")) {
            val id = e.str("ID") ?: continue
            when (e.int("Action")) {
                0 -> deleted += id
                1 -> e.obj("Message")?.let { entity(it) }?.let { created += it }
                else -> e.obj("Message")?.let { m -> updated += if (m.str("ID") == null) JsonObject(m + ("ID" to JsonPrimitive(id))) else m }
            }
        }
        val counts = r.arr("MessageCounts").associate { c -> (c.str("LabelID") ?: "") to ((c.int("Unread") ?: 0) to (c.int("Total") ?: 0)) }
        return ProtonEvents(
            nextEventId = r.str("EventID") ?: since,
            more = (r.int("More") ?: 0) == 1,
            refresh = ((r.int("Refresh") ?: 0) and 1) != 0,
            created = created,
            updated = updated,
            deleted = deleted,
            counts = counts,
            labelsChanged = r.arr("Labels").isNotEmpty(),
            contactsChanged = r.arr("Contacts").isNotEmpty() || r.arr("ContactEmails").isNotEmpty(),
        )
    }

    // ---- reading -------------------------------------------------------------------------------

    /** Downloads, decrypts and cleans one message. */
    suspend fun open(id: String): OpenMessage {
        val j = message(id)
        val headers = parsedHeaders(j)
        val origin = headers["X-Pm-Origin"].orEmpty().lowercase()
        val encryption = headers["X-Pm-Content-Encryption"].orEmpty().lowercase()
        val flags = j.long("Flags") ?: 0
        val senderAddress = j.obj("Sender")?.str("Address").orEmpty()
        val isSent = flags and MsgFlag.SENT != 0L
        // Only end-to-end messages carry the sender's signature worth checking.
        val verifyKeys = if (!isSent && encryption == "end-to-end" && senderAddress.isNotBlank()) {
            runCatching { keyring.publicKeys(senderAddress).keys }.getOrDefault(emptyList())
        } else emptyList()
        val ownKeys = if (isSent) runCatching { keyring.allRings().flatMap { r -> r.keys.map { it.publicKey } } }.getOrDefault(emptyList()) else emptyList()
        val rings = keyring.ringsFor(j.str("AddressID"))
        val opened = runCatching { MailCrypto.openArmored(j.str("Body").orEmpty(), rings, verifyKeys + ownKeys) }
            .recoverCatching { MailCrypto.openArmored(j.str("Body").orEmpty(), keyring.allRings(), verifyKeys) }
            .getOrThrow()
        val mime = j.str("MIMEType").orEmpty().lowercase()
        val attachmentsMeta = j.arr("Attachments").map { a ->
            val h = a.obj("Headers")
            val disposition = (headerValue(h, "content-disposition") ?: "").lowercase()
            val cid = headerValue(h, "content-id")?.trim()?.removePrefix("<")?.removeSuffix(">")
            AttachmentInfo(
                id = a.str("ID").orEmpty(),
                name = a.str("Name").orEmpty().ifBlank { "attachment" },
                size = a.long("Size") ?: 0,
                mimeType = a.str("MIMEType").orEmpty().ifBlank { "application/octet-stream" },
                inline = disposition.startsWith("inline") && cid != null,
                contentId = cid,
                keyPackets = a.str("KeyPackets"),
            )
        }
        val content = if (mime.startsWith("multipart/")) {
            MimeParts.parse(opened.data, File(cacheDir, "att/$accountId/$id"))
        } else {
            val text = String(opened.data, Charsets.UTF_8)
            MimeParts.Content(html = if (mime == "text/plain") null else text, plain = if (mime == "text/plain") text else null, attachments = emptyList())
        }
        val rendered = HtmlCleaner.render(content.html, content.plain)
        val lock = lockFor(origin, encryption, opened.verification, isSent, headers, verifyKeys.isNotEmpty())
        val interesting = headers.filterKeys {
            it.equals("List-Unsubscribe", true) || it.equals("List-Unsubscribe-Post", true) ||
                it.equals("X-Pm-Origin", true) || it.equals("X-Pm-Content-Encryption", true) ||
                it.equals("Authentication-Results", true)
        }
        return OpenMessage(
            accountId = accountId,
            id = id,
            html = rendered.html,
            plain = rendered.text,
            lock = lock,
            attachments = attachmentsMeta + content.attachments,
            headers = interesting,
            hasRemoteContent = rendered.hasRemote,
            hasInlineImages = rendered.hasCid,
        )
    }

    /** Proton's attachment bytes, decrypted. */
    suspend fun attachment(messageAddressId: String?, a: AttachmentInfo): ByteArray {
        a.localPath?.let { return File(it).readBytes() }
        val data = api.bytes("/mail/v4/attachments/${a.id}") ?: throw IllegalStateException("Attachment not found")
        val keyPackets = android.util.Base64.decode(a.keyPackets ?: "", android.util.Base64.DEFAULT)
        val rings = keyring.ringsFor(messageAddressId)
        return runCatching { Pgp.decryptSplit(keyPackets, data, rings).data }
            .recoverCatching { Pgp.decryptSplit(keyPackets, data, keyring.allRings()).data }
            .getOrThrow()
    }

    /** Sender logo (BIMI / brand logos), as Proton's apps show them. */
    suspend fun logo(address: String, dark: Boolean): ByteArray? =
        runCatching {
            api.bytes("/core/v4/images/logo", mapOf("Address" to address, "Size" to 128, "Mode" to if (dark) "dark" else "light", "Format" to "png"))
        }.getOrNull()

    /** A remote image fetched through Proton's anonymizing proxy (hides your IP, strips trackers). */
    suspend fun proxiedImage(url: String): ByteArray? =
        runCatching { api.bytes("/core/v4/images", mapOf("Url" to url, "DryRun" to 0)) }.getOrNull()

    // ---- contacts (names + addresses only; they aren't encrypted) -------------------------------

    suspend fun contactEmails(): List<Triple<String, String, String>> {
        val out = ArrayList<Triple<String, String, String>>()
        var page = 0
        while (page < 40) {
            val list = api.get("/contacts/v4/contacts/emails", mapOf("Page" to page, "PageSize" to 1000)).arr("ContactEmails")
            for (c in list) out += Triple(c.str("ContactID").orEmpty(), c.str("Name").orEmpty(), c.str("Email") ?: continue)
            if (list.size < 1000) break
            page++
        }
        return out
    }

    // ---- helpers -------------------------------------------------------------------------------

    private fun headerValue(h: JsonObject?, name: String): String? {
        if (h == null) return null
        val key = h.keys.firstOrNull { it.equals(name, true) } ?: return null
        return when (val v = h[key]) {
            is JsonPrimitive -> v.content
            is JsonArray -> (v.firstOrNull() as? JsonPrimitive)?.content
            else -> null
        }
    }

    private fun parsedHeaders(j: JsonObject): Map<String, String> {
        val h = j.obj("ParsedHeaders") ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (k in h.keys) headerValue(h, k)?.let { out[k] = it }
        return out
    }

    /** Proton's lock rules (mail-message/helpers/message/icon.ts), without key transparency. */
    private fun lockFor(
        origin: String,
        encryption: String,
        v: Verification,
        isSent: Boolean,
        headers: Map<String, String>,
        hadKeys: Boolean,
    ): LockInfo {
        if (isSent) {
            val map = headers.entries.firstOrNull { it.key.equals("X-Pm-Recipient-Encryption", true) }?.value.orEmpty()
            val values = map.split(';').mapNotNull { it.substringAfter('=', "").trim().takeIf { s -> s.isNotEmpty() } }
            val allEncrypted = values.isNotEmpty() && values.none { it == "none" }
            val anyProton = values.any { it.startsWith("pgp-pm") || it == "pgp-eo" }
            return if (allEncrypted) {
                LockInfo(
                    if (anyProton) "proton" else "pgp", "plain",
                    if (encryption == "end-to-end") "Sent by you with end-to-end encryption" else "Sent by Proton Mail with zero-access encryption",
                    "Only you and the recipients can read this message.",
                )
            } else {
                LockInfo("proton", "plain", "Stored with zero-access encryption", "Some recipients aren't on Proton, so they got it the normal way. Your copy is encrypted on Proton's servers.")
            }
        }
        if (origin == "internal") {
            if (encryption == "end-to-end") {
                return when (v) {
                    Verification.VALID -> LockInfo("proton", "check", "End-to-end encrypted message from verified sender", "Sent between Proton accounts and signed with the sender's key, which matched.")
                    Verification.INVALID -> LockInfo("proton", "warning", "Sender verification failed", "The message is encrypted, but its signature doesn't match the sender's key.")
                    Verification.NOT_VERIFIED -> LockInfo("proton", "plain", "End-to-end encrypted and signed message", if (hadKeys) "Signed with a key that couldn't be checked." else "The sender's keys couldn't be loaded to check the signature.")
                    Verification.NOT_SIGNED -> LockInfo("proton", "plain", "End-to-end encrypted message", "Sent between Proton accounts; only you and the sender can read it.")
                }
            }
            return LockInfo("proton", "plain", "Sent by Proton Mail with zero-access encryption", "Encrypted by Proton when it arrived; Proton can't read it now.")
        }
        if (encryption == "end-to-end") {
            return when (v) {
                Verification.VALID -> LockInfo("pgp", "check", "PGP-encrypted message from verified sender", "Encrypted with PGP by the sender and signed with their key.")
                Verification.INVALID -> LockInfo("pgp", "warning", "Sender verification failed", "PGP-encrypted, but the signature doesn't match the sender's key.")
                Verification.NOT_VERIFIED -> LockInfo("pgp", "sign", "PGP-encrypted and signed message", "Encrypted with PGP; the signature couldn't be checked.")
                Verification.NOT_SIGNED -> LockInfo("pgp", "plain", "PGP-encrypted message", "Encrypted with PGP by the sender.")
            }
        }
        return LockInfo(
            "zero", "plain", "Stored with zero-access encryption",
            "This came from outside Proton without end-to-end encryption. Proton encrypted it on arrival, so only you can read the stored copy.",
        )
    }
}
