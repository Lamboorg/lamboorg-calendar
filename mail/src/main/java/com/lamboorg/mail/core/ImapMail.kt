package com.lamboorg.mail.core

import com.lamboorg.mail.data.AccountEntity
import com.lamboorg.mail.data.FolderEntity
import com.lamboorg.mail.data.FolderKind
import com.lamboorg.mail.data.MessageEntity
import com.lamboorg.mail.data.SystemFolder
import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date
import java.util.Properties
import javax.activation.DataHandler
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.FolderClosedException
import javax.mail.Message
import javax.mail.Session
import javax.mail.StoreClosedException
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.util.ByteArrayDataSource

/** Server settings for a non-Proton account. */
data class ImapPreset(val label: String, val imapHost: String, val imapPort: Int, val imapSecurity: String, val smtpHost: String, val smtpPort: Int, val smtpSecurity: String, val hint: String = "")

object ImapPresets {
    val GOOGLE = ImapPreset(
        "Gmail / Google Workspace", "imap.gmail.com", 993, "ssl", "smtp.gmail.com", 465, "ssl",
        "Use an app password: Google Account › Security › 2-Step Verification › App passwords. School accounts sometimes turn this off; then forward that mail to Proton instead.",
    )
    val ALL = listOf(
        GOOGLE,
        ImapPreset("Yahoo", "imap.mail.yahoo.com", 993, "ssl", "smtp.mail.yahoo.com", 465, "ssl", "Use an app password from Yahoo's account security page."),
        ImapPreset("iCloud", "imap.mail.me.com", 993, "ssl", "smtp.mail.me.com", 587, "starttls", "Use an app-specific password from appleid.apple.com."),
        ImapPreset("GMX", "imap.gmx.net", 993, "ssl", "mail.gmx.net", 465, "ssl", "Turn on IMAP access in GMX's settings first."),
        ImapPreset("Fastmail", "imap.fastmail.com", 993, "ssl", "smtp.fastmail.com", 465, "ssl", "Use an app password."),
        ImapPreset("Other", "", 993, "ssl", "", 465, "ssl"),
    )

    fun guess(email: String): ImapPreset {
        val domain = email.substringAfter('@').lowercase()
        return when {
            domain == "gmail.com" || domain == "googlemail.com" -> GOOGLE
            domain.startsWith("yahoo.") || domain == "ymail.com" -> ALL[1]
            domain == "icloud.com" || domain == "me.com" || domain == "mac.com" -> ALL[2]
            domain.startsWith("gmx.") -> ALL[3]
            domain == "fastmail.com" -> ALL[4]
            // University and company domains usually run on Google Workspace or a custom server.
            domain.endsWith(".ac.jp") || domain.endsWith(".edu") -> GOOGLE
            else -> ALL.last().copy(imapHost = "imap.$domain", smtpHost = "smtp.$domain")
        }
    }
}

/** IMAP (reading) and SMTP (sending) for one account, with one kept-open connection. */
class ImapMail(val acc: AccountEntity, private val password: String, private val cacheDir: File) {
    private val lock = Mutex()
    private var store: IMAPStore? = null

    private val imapProtocol get() = if (acc.imapSecurity == "ssl") "imaps" else "imap"
    private val smtpProtocol get() = if (acc.smtpSecurity == "ssl") "smtps" else "smtp"
    val isGmail get() = acc.imapHost.orEmpty().contains("gmail", true)

    private fun props(): Properties = Properties().apply {
        val p = imapProtocol
        put("mail.$p.connectiontimeout", "20000")
        put("mail.$p.timeout", "60000")
        put("mail.$p.writetimeout", "60000")
        put("mail.$p.ssl.checkserveridentity", "true")
        put("mail.$p.partialfetch", "false")
        put("mail.$p.peek", "true")
        if (acc.imapSecurity == "starttls") {
            put("mail.imap.starttls.enable", "true")
            put("mail.imap.starttls.required", "true")
        }
        val s = smtpProtocol
        put("mail.$s.auth", "true")
        put("mail.$s.connectiontimeout", "20000")
        put("mail.$s.timeout", "60000")
        put("mail.$s.ssl.checkserveridentity", "true")
        if (acc.smtpSecurity == "starttls") {
            put("mail.smtp.starttls.enable", "true")
            put("mail.smtp.starttls.required", "true")
        }
    }

    private val session: Session by lazy { Session.getInstance(props()) }

    private fun connect(): IMAPStore {
        store?.takeIf { it.isConnected }?.let { return it }
        val s = session.getStore(imapProtocol) as IMAPStore
        s.connect(acc.imapHost, acc.imapPort, acc.username ?: acc.email, password)
        store = s
        return s
    }

    suspend fun <T> withStore(block: (IMAPStore) -> T): T = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                block(connect())
            } catch (e: Exception) {
                if (e is StoreClosedException || e is FolderClosedException || e is IllegalStateException) {
                    runCatching { store?.close() }
                    store = null
                    block(connect())
                } else throw e
            }
        }
    }

    fun close() { runCatching { store?.close() }; store = null }

    /** Checks the login (used when the account is added). */
    suspend fun test() = withStore { it.defaultFolder.list("%").size }

    suspend fun testSmtp() = withContext(Dispatchers.IO) {
        val t = session.getTransport(smtpProtocol)
        t.connect(acc.smtpHost, acc.smtpPort, acc.username ?: acc.email, password)
        t.close()
    }

    // ---- folders ------------------------------------------------------------------------

    suspend fun folders(): List<FolderEntity> = withStore { s ->
        val out = ArrayList<FolderEntity>()
        val taken = HashSet<String>()
        var pos = 0
        val all = s.defaultFolder.list("*").filterIsInstance<IMAPFolder>()
        // First pass: special-use flags (RFC 6154); second pass: common names.
        fun roleOf(f: IMAPFolder, byName: Boolean): String? {
            if (f.fullName.equals("INBOX", true)) return SystemFolder.INBOX
            val attrs = runCatching { f.attributes.map { it.lowercase() } }.getOrDefault(emptyList())
            if (!byName) return when {
                "\\drafts" in attrs -> SystemFolder.DRAFTS
                "\\sent" in attrs -> SystemFolder.SENT
                "\\trash" in attrs -> SystemFolder.TRASH
                "\\junk" in attrs -> SystemFolder.SPAM
                "\\archive" in attrs -> SystemFolder.ARCHIVE
                "\\all" in attrs -> SystemFolder.ALL_MAIL
                else -> null
            }
            return when (f.name.lowercase()) {
                "drafts", "draft" -> SystemFolder.DRAFTS
                "sent", "sent items", "sent messages", "sent mail" -> SystemFolder.SENT
                "trash", "deleted", "deleted items", "deleted messages", "bin" -> SystemFolder.TRASH
                "junk", "spam", "junk e-mail", "bulk mail" -> SystemFolder.SPAM
                "archive", "archives" -> SystemFolder.ARCHIVE
                else -> null
            }
        }
        val names = mapOf(
            SystemFolder.INBOX to "Inbox", SystemFolder.DRAFTS to "Drafts", SystemFolder.SENT to "Sent",
            SystemFolder.TRASH to "Trash", SystemFolder.SPAM to "Spam", SystemFolder.ARCHIVE to "Archive", SystemFolder.ALL_MAIL to "All mail",
        )
        val roles = HashMap<String, IMAPFolder>()
        for (byName in listOf(false, true)) for (f in all) {
            val selectable = runCatching { f.type and Folder.HOLDS_MESSAGES != 0 && f.attributes.none { it.equals("\\Noselect", true) } }.getOrDefault(false)
            if (!selectable) continue
            val role = roleOf(f, byName) ?: continue
            if (role !in roles && roles.values.none { it.fullName == f.fullName }) roles[role] = f
        }
        val order = listOf(SystemFolder.INBOX, SystemFolder.DRAFTS, SystemFolder.SENT, SystemFolder.STARRED, SystemFolder.ARCHIVE, SystemFolder.SPAM, SystemFolder.TRASH, SystemFolder.ALL_MAIL)
        for (id in order) {
            if (id == SystemFolder.STARRED) {
                out += FolderEntity(acc.id, id, "Starred", FolderKind.SYSTEM, position = pos++)
                continue
            }
            val f = roles[id] ?: continue
            out += FolderEntity(acc.id, id, names[id] ?: f.name, FolderKind.SYSTEM, position = pos++, remoteName = f.fullName, unread = runCatching { f.unreadMessageCount }.getOrDefault(0))
            taken += f.fullName
        }
        for (f in all) {
            if (f.fullName in taken) continue
            val selectable = runCatching { f.type and Folder.HOLDS_MESSAGES != 0 && f.attributes.none { it.equals("\\Noselect", true) || it.equals("\\Flagged", true) || it.equals("\\Important", true) } }.getOrDefault(false)
            if (!selectable) continue
            out += FolderEntity(acc.id, "f:" + f.fullName, f.fullName.removePrefix("[Gmail]/").replace(f.separator.toString(), " / "), FolderKind.FOLDER, position = pos++, remoteName = f.fullName)
        }
        out
    }

    // ---- listing ----------------------------------------------------------------------------

    private val profile = FetchProfile().apply {
        add(FetchProfile.Item.ENVELOPE)
        add(FetchProfile.Item.FLAGS)
        add(FetchProfile.Item.CONTENT_INFO)
        add(FetchProfile.Item.SIZE)
        add(UIDFolder.FetchProfileItem.UID)
        add("References")
        add("In-Reply-To")
        add("Message-ID")
    }

    suspend fun list(folderId: String, remote: String, page: Int, pageSize: Int = 50): List<MessageEntity> = withStore { s ->
        val f = s.getFolder(remote) as IMAPFolder
        f.open(Folder.READ_ONLY)
        try {
            val n = f.messageCount
            val end = n - page * pageSize
            if (end < 1) return@withStore emptyList()
            val start = maxOf(1, end - pageSize + 1)
            val msgs = f.getMessages(start, end)
            f.fetch(msgs, profile)
            msgs.mapNotNull { runCatching { entity(f, folderId, it) }.getOrNull() }
        } finally {
            runCatching { f.close(false) }
        }
    }

    /** New inbox messages since the last check; returns (state, new messages). */
    suspend fun newSince(state: String?): Pair<String, List<MessageEntity>> = withStore { s ->
        val f = s.getFolder("INBOX") as IMAPFolder
        f.open(Folder.READ_ONLY)
        try {
            val validity = f.uidValidity
            val next = f.uidNext
            val now = "$validity:$next"
            val (oldValidity, oldNext) = state?.split(':')?.takeIf { it.size == 2 }?.let { it[0].toLongOrNull() to it[1].toLongOrNull() } ?: (null to null)
            if (oldValidity != validity || oldNext == null || next <= oldNext) return@withStore now to emptyList()
            val msgs = f.getMessagesByUID(oldNext, UIDFolder.LASTUID).filterNotNull().toTypedArray()
            f.fetch(msgs, profile)
            now to msgs.mapNotNull { runCatching { entity(f, SystemFolder.INBOX, it) }.getOrNull() }
        } finally {
            runCatching { f.close(false) }
        }
    }

    private fun entity(f: IMAPFolder, folderId: String, m: Message): MessageEntity {
        val uid = f.getUID(m)
        val mm = m as MimeMessage
        val from = (mm.from?.firstOrNull() as? InternetAddress)
        fun addrs(type: Message.RecipientType) = (mm.getRecipients(type) ?: emptyArray()).mapNotNull { a ->
            (a as? InternetAddress)?.let { MailAddress(it.personal.orEmpty(), it.address.orEmpty()) }
        }
        val replyTo = (mm.replyTo ?: emptyArray()).mapNotNull { a -> (a as? InternetAddress)?.let { MailAddress(it.personal.orEmpty(), it.address.orEmpty()) } }
            .filter { it.address != from?.address }
        val messageId = mm.messageID
        val refs = mm.getHeader("References")?.firstOrNull()?.split(Regex("\\s+"))?.filter { it.startsWith("<") }.orEmpty()
        val inReplyTo = mm.getHeader("In-Reply-To")?.firstOrNull()?.trim()
        val root = refs.firstOrNull() ?: inReplyTo ?: messageId ?: "${f.fullName}:$uid"
        val flagged = m.isSet(Flags.Flag.FLAGGED)
        val labels = buildSet {
            add(folderId)
            if (flagged) add(SystemFolder.STARRED)
        }
        val ct = runCatching { mm.contentType.lowercase() }.getOrDefault("")
        return MessageEntity(
            accountId = acc.id,
            id = "${f.fullName}:${f.uidValidity}:$uid",
            threadId = "t:" + root.lowercase(),
            subject = mm.subject.orEmpty(),
            fromName = from?.personal.orEmpty(),
            fromAddress = from?.address.orEmpty(),
            toList = addrs(Message.RecipientType.TO).toJson(),
            ccList = addrs(Message.RecipientType.CC).toJson(),
            bccList = addrs(Message.RecipientType.BCC).toJson(),
            replyTo = replyTo.toJson(),
            time = ((mm.receivedDate ?: mm.sentDate ?: Date()).time / 1000),
            size = mm.size.toLong().coerceAtLeast(0),
            unread = !m.isSet(Flags.Flag.SEEN),
            starred = flagged,
            labels = labels.encode(),
            flags = if (folderId == SystemFolder.SENT) MsgFlag.SENT else MsgFlag.RECEIVED,
            numAttachments = if (ct.startsWith("multipart/mixed")) 1 else 0,
            addressId = null,
            isDraft = folderId == SystemFolder.DRAFTS || m.isSet(Flags.Flag.DRAFT),
            externalId = messageId,
            imapFolder = f.fullName,
            imapUid = uid,
        )
    }

    // ---- reading ------------------------------------------------------------------------------

    suspend fun open(m: MessageEntity): OpenMessage = withStore { s ->
        val f = s.getFolder(m.imapFolder ?: "INBOX") as IMAPFolder
        f.open(Folder.READ_ONLY)
        try {
            val msg = f.getMessageByUID(m.imapUid) ?: throw IllegalStateException("This message was moved or deleted on the server")
            val content = MimeParts.parse(msg, File(cacheDir, "att/${acc.id}/${m.id.hashCode()}"))
            val rendered = HtmlCleaner.render(content.html, content.plain)
            val headers = buildMap {
                msg.getHeader("List-Unsubscribe")?.firstOrNull()?.let { put("List-Unsubscribe", it) }
                msg.getHeader("List-Unsubscribe-Post")?.firstOrNull()?.let { put("List-Unsubscribe-Post", it) }
            }
            val ct = runCatching { msg.contentType.lowercase() }.getOrDefault("")
            val lock = if (ct.startsWith("multipart/encrypted")) {
                LockInfo("pgp", "warning", "PGP-encrypted for a key this app doesn't have", "Open it with the app that has your PGP key.")
            } else {
                LockInfo("open", "open", "Not end-to-end encrypted", "Delivered over TLS by ${acc.imapHost}, and stored on that server as is.")
            }
            OpenMessage(acc.id, m.id, rendered.html, rendered.text, lock, content.attachments, headers, rendered.hasRemote, rendered.hasCid)
        } finally {
            runCatching { f.close(false) }
        }
    }

    // ---- actions ---------------------------------------------------------------------------------

    private fun <T> inFolder(s: IMAPStore, remote: String, block: (IMAPFolder) -> T): T {
        val f = s.getFolder(remote) as IMAPFolder
        f.open(Folder.READ_WRITE)
        try { return block(f) } finally { runCatching { f.close(true) } }
    }

    suspend fun setFlag(messages: List<MessageEntity>, flag: Flags.Flag, on: Boolean) = withStore { s ->
        for ((folder, list) in messages.groupBy { it.imapFolder ?: "INBOX" }) {
            inFolder(s, folder) { f ->
                val msgs = f.getMessagesByUID(list.map { it.imapUid }.toLongArray()).filterNotNull().toTypedArray()
                if (msgs.isNotEmpty()) f.setFlags(msgs, Flags(flag), on)
            }
        }
    }

    suspend fun move(messages: List<MessageEntity>, targetRemote: String) = withStore { s ->
        val target = s.getFolder(targetRemote)
        if (!target.exists()) target.create(Folder.HOLDS_MESSAGES)
        for ((folder, list) in messages.groupBy { it.imapFolder ?: "INBOX" }) {
            if (folder == targetRemote) continue
            inFolder(s, folder) { f ->
                val msgs = f.getMessagesByUID(list.map { it.imapUid }.toLongArray()).filterNotNull().toTypedArray()
                if (msgs.isEmpty()) return@inFolder
                if (s.hasCapability("MOVE")) f.moveMessages(msgs, target)
                else {
                    f.copyMessages(msgs, target)
                    f.setFlags(msgs, Flags(Flags.Flag.DELETED), true)
                    f.expunge(msgs)
                }
            }
        }
    }

    suspend fun deleteForever(messages: List<MessageEntity>) = withStore { s ->
        for ((folder, list) in messages.groupBy { it.imapFolder ?: "INBOX" }) {
            inFolder(s, folder) { f ->
                val msgs = f.getMessagesByUID(list.map { it.imapUid }.toLongArray()).filterNotNull().toTypedArray()
                if (msgs.isEmpty()) return@inFolder
                f.setFlags(msgs, Flags(Flags.Flag.DELETED), true)
                f.expunge(msgs)
            }
        }
    }

    suspend fun emptyFolder(remote: String) = withStore { s ->
        inFolder(s, remote) { f ->
            val msgs = f.messages
            if (msgs.isNotEmpty()) {
                f.setFlags(msgs, Flags(Flags.Flag.DELETED), true)
                f.expunge()
            }
        }
    }

    // ---- sending --------------------------------------------------------------------------------

    suspend fun send(d: DraftState, attachments: List<Pair<DraftAttachment, ByteArray>>, sentRemote: String?, parent: MessageEntity?) = withContext(Dispatchers.IO) {
        val msg = MimeMessage(session)
        msg.setFrom(InternetAddress(acc.email, acc.name.ifBlank { null }, "UTF-8"))
        fun list(a: List<MailAddress>) = a.map { InternetAddress(it.address, it.name.ifBlank { null }, "UTF-8") }.toTypedArray()
        if (d.to.isNotEmpty()) msg.setRecipients(Message.RecipientType.TO, list(d.to))
        if (d.cc.isNotEmpty()) msg.setRecipients(Message.RecipientType.CC, list(d.cc))
        if (d.bcc.isNotEmpty()) msg.setRecipients(Message.RecipientType.BCC, list(d.bcc))
        msg.setSubject(d.subject, "UTF-8")
        msg.sentDate = Date()
        parent?.externalId?.let { id ->
            msg.setHeader("In-Reply-To", id)
            msg.setHeader("References", id)
        }
        val html = d.html()
        val alt = MimeMultipart("alternative").apply {
            addBodyPart(MimeBodyPart().apply { setText(HtmlCleaner.toText(html), "UTF-8") })
            addBodyPart(MimeBodyPart().apply { setContent(html, "text/html; charset=UTF-8") })
        }
        if (attachments.isEmpty()) {
            msg.setContent(alt)
        } else {
            val mixed = MimeMultipart("mixed")
            mixed.addBodyPart(MimeBodyPart().apply { setContent(alt) })
            for ((a, bytes) in attachments) {
                mixed.addBodyPart(MimeBodyPart().apply {
                    dataHandler = DataHandler(ByteArrayDataSource(bytes, a.mimeType))
                    fileName = a.name
                    disposition = MimeBodyPart.ATTACHMENT
                })
            }
            msg.setContent(mixed)
        }
        msg.saveChanges()
        val t = session.getTransport(smtpProtocol)
        t.connect(acc.smtpHost, acc.smtpPort, acc.username ?: acc.email, password)
        try { t.sendMessage(msg, msg.allRecipients) } finally { runCatching { t.close() } }
        // Gmail files sent mail by itself; other servers need a copy in Sent.
        if (!isGmail && sentRemote != null) {
            runCatching {
                withStore { s ->
                    val sent = s.getFolder(sentRemote)
                    msg.setFlag(Flags.Flag.SEEN, true)
                    sent.appendMessages(arrayOf(msg))
                }
            }
        }
        if (parent != null) runCatching { setFlag(listOf(parent), Flags.Flag.ANSWERED, true) }
    }
}
