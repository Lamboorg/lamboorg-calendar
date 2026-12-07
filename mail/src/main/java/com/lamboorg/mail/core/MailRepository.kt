package com.lamboorg.mail.core

import android.content.Context
import com.lamboorg.mail.data.AccountEntity
import com.lamboorg.mail.data.AccountKind
import com.lamboorg.mail.data.BodyEntity
import com.lamboorg.mail.data.ContactEntity
import com.lamboorg.mail.data.FolderEntity
import com.lamboorg.mail.data.FolderKind
import com.lamboorg.mail.data.MailDb
import com.lamboorg.mail.data.MessageEntity
import com.lamboorg.mail.data.Prefs
import com.lamboorg.mail.data.SecureStore
import com.lamboorg.mail.data.SystemFolder
import com.lamboorg.mail.data.ThreadRow
import com.lamboorg.mail.proton.Keyring
import com.lamboorg.mail.proton.ProtonApi
import com.lamboorg.mail.proton.ProtonSession
import com.lamboorg.mail.proton.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** What to act on: whole conversations or single messages. */
data class Targets(val threadIds: List<String> = emptyList(), val messageIds: List<String> = emptyList())

sealed interface MailAction {
    data class Move(val folderId: String) : MailAction
    data class Star(val on: Boolean) : MailAction
    data class Read(val read: Boolean) : MailAction
    data class Label(val labelId: String, val on: Boolean) : MailAction
    data class Snooze(val untilSeconds: Long) : MailAction
    data object DeleteForever : MailAction
}

/** Accounts, local cache and everything that talks to the servers. */
class MailRepository(private val context: Context, val db: MailDb, val prefs: Prefs, val secure: SecureStore) {
    private val protons = ConcurrentHashMap<String, ProtonMail>()
    private val imaps = ConcurrentHashMap<String, ImapMail>()
    private val lastImapPoll = ConcurrentHashMap<String, Long>()
    private val pollLock = Mutex()
    private val prefetchGate = Semaphore(3)
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    val accounts: Flow<List<AccountEntity>> = db.accounts().observe()

    fun folders(accountId: String): Flow<List<FolderEntity>> = db.folders().observe(accountId)
    fun allFolders(): Flow<List<FolderEntity>> = db.folders().observeAll()

    fun threads(accountId: String, folderId: String, limit: Int, conversations: Boolean): Flow<List<ThreadRow>> {
        val pattern = "%,$folderId,%"
        return if (conversations) db.messages().threads(accountId, pattern, limit) else db.messages().singles(accountId, pattern, limit)
    }

    fun thread(accountId: String, threadId: String): Flow<List<MessageEntity>> = db.messages().thread(accountId, threadId)

    fun unreadInbox(accountId: String): Flow<Int> = db.messages().unreadInbox(accountId)

    // ---- accounts -------------------------------------------------------------------------

    fun proton(accountId: String): ProtonMail = protons.getOrPut(accountId) {
        val store = SessionStore.forAccount(secure, accountId)
        val api = ProtonApi(store)
        ProtonMail(accountId, api, Keyring(api, store), context.cacheDir)
    }

    fun imap(acc: AccountEntity): ImapMail = imaps.getOrPut(acc.id) {
        ImapMail(acc, secure.get("imap_password_${acc.id}").orEmpty(), context.cacheDir)
    }

    fun sender(acc: AccountEntity): MailSender = if (acc.kind == AccountKind.IMAP) {
        ImapSender(
            imap(acc), context.cacheDir,
            sentFolder = { db.folders().all(acc.id).firstOrNull { it.id == SystemFolder.SENT }?.remoteName },
            parentOf = { id -> db.messages().get(acc.id, id) },
        )
    } else ProtonSender(proton(acc.id))

    /** Adds an IMAP/SMTP account after checking that both logins work. */
    suspend fun addImapAccount(template: AccountEntity, password: String): AccountEntity {
        val existing = db.accounts().all()
        val acc = template.copy(
            id = newAccountId(),
            kind = AccountKind.IMAP,
            color = ACCOUNT_COLORS[existing.size % ACCOUNT_COLORS.size],
            position = existing.size,
        )
        val probe = ImapMail(acc, password, context.cacheDir)
        try {
            probe.test()
            probe.testSmtp()
        } finally {
            probe.close()
        }
        secure.put("imap_password_${acc.id}", password)
        val state = runCatching { imap(acc).newSince(null).first }.getOrNull()
        val saved = acc.copy(lastEventId = state)
        db.accounts().upsert(saved)
        prefs.update { it.copy(lastAccount = saved.id) }
        runCatching { syncFolders(saved) }
        return saved
    }

    /** Called after a successful sign-in; [id] is the account the session was stored under. */
    suspend fun addProtonAccount(id: String, session: ProtonSession): AccountEntity {
        val pm = proton(id)
        val addresses = pm.keyring.addresses()
        val email = session.email?.takeIf { it.contains('@') } ?: addresses.firstOrNull()?.email ?: session.email.orEmpty()
        // Signing in again with the same address replaces the old account.
        db.accounts().all().filter { it.email.equals(email, true) && it.id != id }.forEach { removeAccount(it.id, signOut = false) }
        val existing = db.accounts().all()
        val acc = AccountEntity(
            id = id,
            kind = AccountKind.PROTON,
            email = email,
            name = addresses.firstOrNull()?.displayName?.ifBlank { null } ?: email.substringBefore('@'),
            color = ACCOUNT_COLORS[existing.size % ACCOUNT_COLORS.size],
            position = existing.size,
            lastEventId = runCatching { pm.latestEventId() }.getOrNull(),
        )
        db.accounts().upsert(acc)
        prefs.update { it.copy(lastAccount = id) }
        runCatching { syncFolders(acc) }
        runCatching { syncContacts(acc) }
        return acc
    }

    suspend fun removeAccount(id: String, signOut: Boolean = true) {
        val acc = db.accounts().get(id)
        if (acc?.kind == AccountKind.PROTON && signOut) runCatching { proton(id).api.signOut() }
        imaps.remove(id)?.close()
        SessionStore.forAccount(secure, id).set(null)
        secure.put("imap_password_$id", null)
        protons.remove(id)
        db.wipeAccount(id)
        File(context.cacheDir, "att/$id").deleteRecursively()
    }

    suspend fun updateAccount(a: AccountEntity) = db.accounts().upsert(a)

    fun newAccountId(): String = UUID.randomUUID().toString()

    // ---- syncing ------------------------------------------------------------------------------

    suspend fun syncFolders(acc: AccountEntity) {
        if (acc.kind == AccountKind.IMAP) {
            val list = imap(acc).folders()
            db.folders().upsertAll(list)
            db.folders().deleteOthers(acc.id, list.map { it.id })
            return
        }
        val pm = proton(acc.id)
        val list = pm.folders()
        val counts = runCatching { pm.counts() }.getOrDefault(emptyMap())
        val withCounts = list.map { f -> counts[f.id]?.let { (u, t) -> f.copy(unread = u, total = t) } ?: f }
        db.folders().upsertAll(withCounts)
        db.folders().deleteOthers(acc.id, withCounts.map { it.id })
    }

    suspend fun refreshCounts(acc: AccountEntity) {
        if (acc.kind != AccountKind.PROTON) return
        val counts = proton(acc.id).counts()
        for ((id, c) in counts) db.folders().setCounts(acc.id, id, c.first, c.second)
    }

    /** First page of a folder from the server; keeps local snippets. */
    suspend fun refresh(acc: AccountEntity, folderId: String, page: Int = 0) {
        if (acc.kind == AccountKind.IMAP) {
            refreshImap(acc, folderId, page)
            return
        }
        _syncing.value = true
        try {
            val pm = proton(acc.id)
            val list = pm.list(folderId, page)
            store(acc.id, list)
            // Messages we still have in this folder but the server no longer lists in the first page
            // window (moved elsewhere from another device) get fixed by the event loop.
            if (page == 0) runCatching { refreshCounts(acc) }
        } finally {
            _syncing.value = false
        }
    }

    private suspend fun refreshImap(acc: AccountEntity, folderId: String, page: Int) {
        val folders = db.folders().all(acc.id).ifEmpty { syncFolders(acc); db.folders().all(acc.id) }
        val remote = folders.firstOrNull { it.id == folderId }?.remoteName ?: return
        val list = imap(acc).list(folderId, remote, page)
        store(acc.id, list)
        if (page == 0 && list.isNotEmpty()) {
            // Whatever we had in this window but the server no longer has was moved or deleted elsewhere.
            val oldest = list.minOf { it.time }
            val seen = list.map { it.id }.toSet()
            val gone = db.messages().getAll(acc.id, db.messages().idsIn(acc.id, "%,$folderId,%"))
                .filter { it.time >= oldest && it.id !in seen && it.imapFolder == remote }
                .map { it.id }
            if (gone.isNotEmpty()) {
                db.messages().delete(acc.id, gone)
                db.bodies().delete(acc.id, gone)
            }
        }
        if (page == 0) runCatching {
            val unread = list.count { it.unread }
            folders.firstOrNull { it.id == folderId }?.let { f -> if (list.size < 50) db.folders().setCounts(acc.id, f.id, unread, list.size) }
        }
    }

    private suspend fun store(accountId: String, list: List<MessageEntity>) {
        if (list.isEmpty()) return
        val existing = db.messages().getAll(accountId, list.map { it.id }).associateBy { it.id }
        db.messages().upsertAll(list.map { m -> existing[m.id]?.let { e -> m.copy(snippet = e.snippet ?: m.snippet) } ?: m })
    }

    /** All messages of a conversation (the folder view only has the ones in that folder). */
    suspend fun loadThread(acc: AccountEntity, threadId: String) {
        if (acc.kind == AccountKind.IMAP) return
        if (acc.kind != AccountKind.PROTON) return
        store(acc.id, proton(acc.id).conversation(threadId))
    }

    /** Decrypts the newest messages in the background so the list can show previews. */
    suspend fun prefetch(acc: AccountEntity, folderId: String, limit: Int = 25) = withContext(Dispatchers.IO) {
        val missing = db.messages().withoutBody(acc.id, "%,$folderId,%", if (acc.kind == AccountKind.IMAP) minOf(limit, 12) else limit)
        coroutineScope {
            missing.map { m ->
                async { prefetchGate.withPermit { runCatching { open(acc, m.id) } } }
            }.awaitAll()
        }
    }

    // ---- reading ----------------------------------------------------------------------------

    suspend fun open(acc: AccountEntity, messageId: String, force: Boolean = false): OpenMessage = withContext(Dispatchers.IO) {
        if (!force) {
            db.bodies().get(acc.id, messageId)?.let { return@withContext it.toOpen() }
        }
        val opened = if (acc.kind == AccountKind.IMAP) {
            val m = db.messages().get(acc.id, messageId) ?: throw IllegalStateException("Message not found")
            imap(acc).open(m)
        } else proton(acc.id).open(messageId)
        db.bodies().upsert(
            BodyEntity(
                accountId = acc.id,
                messageId = messageId,
                html = opened.html,
                plain = opened.plain,
                lock = opened.lock.toJson(),
                attachments = opened.attachments.toJson(),
                headers = opened.headers.toJson(),
                hasRemoteContent = opened.hasRemoteContent,
                hasInlineImages = opened.hasInlineImages,
                fetchedAt = System.currentTimeMillis(),
            ),
        )
        db.messages().setSnippet(acc.id, messageId, opened.plain.take(200))
        opened
    }

    private fun BodyEntity.toOpen() = OpenMessage(
        accountId, messageId, html, plain, parseLock(lock), parseAttachments(attachments), parseHeaders(headers), hasRemoteContent, hasInlineImages,
    )

    /** Decrypted attachment saved in the cache, ready to open or share. */
    suspend fun attachmentFile(acc: AccountEntity, message: MessageEntity, a: AttachmentInfo): File = withContext(Dispatchers.IO) {
        a.localPath?.let { p -> File(p).takeIf { it.exists() }?.let { return@withContext it } }
        val dir = File(context.cacheDir, "attachments/${acc.id}/${message.id}").apply { mkdirs() }
        val safe = a.name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").take(100).ifBlank { "attachment" }
        val file = File(dir, safe)
        if (!file.exists() || file.length() == 0L) file.writeBytes(proton(acc.id).attachment(message.addressId, a))
        file
    }

    /** Inline image bytes for the viewer (cid: references). */
    suspend fun inlineImage(acc: AccountEntity, message: MessageEntity, contentId: String): Pair<String, ByteArray>? {
        val body = db.bodies().get(acc.id, message.id) ?: return null
        val a = parseAttachments(body.attachments).firstOrNull { it.contentId == contentId } ?: return null
        return a.mimeType to attachmentFile(acc, message, a).readBytes()
    }

    // ---- actions ------------------------------------------------------------------------------

    /**
     * Applies an action locally right away, then on the server. If the server refuses,
     * the folder is reloaded so the screen shows the truth again.
     */
    suspend fun act(acc: AccountEntity, targets: Targets, action: MailAction, currentFolder: String) {
        val dao = db.messages()
        val messages = if (targets.threadIds.isNotEmpty()) dao.inThreads(acc.id, targets.threadIds) else dao.getAll(acc.id, targets.messageIds)
        val customFolders = db.folders().all(acc.id).filter { it.kind == FolderKind.FOLDER }.map { it.id }.toSet()
        val locations = LOCATIONS + customFolders
        // In a folder view, a conversation action only touches its messages in that folder (like Proton).
        val scoped = if (acc.kind == AccountKind.IMAP && targets.threadIds.isNotEmpty() && currentFolder != SystemFolder.STARRED) {
            messages.filter { ",$currentFolder," in it.labels }.ifEmpty { messages }
        } else if (targets.threadIds.isNotEmpty() && action is MailAction.Read && !action.read) {
            messages.filter { ",$currentFolder," in it.labels }.ifEmpty { messages }
        } else messages
        val updated: List<MessageEntity> = when (action) {
            is MailAction.Move -> scoped.map { m ->
                val labels = m.labelSet() - locations + action.folderId
                m.copy(labels = labels.encode(), unread = if (action.folderId == SystemFolder.TRASH) false else m.unread)
            }
            is MailAction.Star -> scoped.map { m ->
                val labels = if (action.on) m.labelSet() + SystemFolder.STARRED else m.labelSet() - SystemFolder.STARRED
                m.copy(labels = labels.encode(), starred = action.on)
            }
            is MailAction.Read -> {
                if (action.read) scoped.map { it.copy(unread = false) }
                else listOfNotNull(scoped.maxByOrNull { it.time }?.copy(unread = true))
            }
            is MailAction.Label -> scoped.map { m ->
                val labels = if (action.on) m.labelSet() + action.labelId else m.labelSet() - action.labelId
                m.copy(labels = labels.encode())
            }
            is MailAction.Snooze -> scoped.map { m ->
                m.copy(labels = (m.labelSet() - SystemFolder.INBOX + SystemFolder.SNOOZED).encode(), snoozeUntil = action.untilSeconds)
            }
            MailAction.DeleteForever -> emptyList()
        }
        if (action == MailAction.DeleteForever) {
            dao.delete(acc.id, scoped.map { it.id })
            db.bodies().delete(acc.id, scoped.map { it.id })
        } else {
            dao.upsertAll(updated)
        }
        try {
            remote(acc, targets, action, currentFolder, scoped)
        } catch (e: Exception) {
            runCatching { refresh(acc, currentFolder) }
            throw e
        }
        runCatching { refreshCounts(acc) }
    }

    private suspend fun remote(acc: AccountEntity, targets: Targets, action: MailAction, currentFolder: String, messages: List<MessageEntity>) {
        if (acc.kind == AccountKind.IMAP) {
            remoteImap(acc, action, messages)
            return
        }
        val pm = proton(acc.id)
        val conv = targets.threadIds.isNotEmpty()
        val ids = if (conv) targets.threadIds else targets.messageIds
        when (action) {
            is MailAction.Move -> if (conv) pm.labelConversations(ids, action.folderId) else pm.label(ids, action.folderId)
            is MailAction.Star -> when {
                conv && action.on -> pm.labelConversations(ids, SystemFolder.STARRED)
                conv -> pm.unlabelConversations(ids, SystemFolder.STARRED)
                action.on -> pm.label(ids, SystemFolder.STARRED)
                else -> pm.unlabel(ids, SystemFolder.STARRED)
            }
            is MailAction.Read -> when {
                conv && action.read -> pm.readConversations(ids)
                conv -> pm.unreadConversations(ids, currentFolder)
                action.read -> pm.markRead(ids)
                else -> pm.markUnread(ids)
            }
            is MailAction.Label -> when {
                conv && action.on -> pm.labelConversations(ids, action.labelId)
                conv -> pm.unlabelConversations(ids, action.labelId)
                action.on -> pm.label(ids, action.labelId)
                else -> pm.unlabel(ids, action.labelId)
            }
            is MailAction.Snooze -> {
                val threads = if (conv) ids else messages.map { it.threadId }.distinct()
                pm.snoozeConversations(threads, action.untilSeconds)
            }
            MailAction.DeleteForever -> if (conv) pm.deleteConversations(ids, currentFolder) else pm.deleteForever(ids)
        }
    }

    private suspend fun remoteImap(acc: AccountEntity, action: MailAction, messages: List<MessageEntity>) {
        val im = imap(acc)
        when (action) {
            is MailAction.Read -> im.setFlag(messages, javax.mail.Flags.Flag.SEEN, action.read)
            is MailAction.Star -> im.setFlag(messages, javax.mail.Flags.Flag.FLAGGED, action.on)
            MailAction.DeleteForever -> im.deleteForever(messages)
            is MailAction.Move -> {
                val target = db.folders().all(acc.id).firstOrNull { it.id == action.folderId }?.remoteName
                    ?: if (action.folderId == SystemFolder.ARCHIVE) "Archive" else throw IllegalStateException("This account has no such folder")
                im.move(messages, target)
                // IMAP gives moved messages new IDs: drop the old copies, the target folder reloads them.
                db.messages().delete(acc.id, messages.map { it.id })
                db.bodies().delete(acc.id, messages.map { it.id })
                if (db.folders().all(acc.id).none { it.id == action.folderId }) runCatching { syncFolders(acc) }
            }
            is MailAction.Label, is MailAction.Snooze -> throw IllegalStateException("Labels and snooze only work with Proton accounts")
        }
    }

    suspend fun emptyFolder(acc: AccountEntity, folderId: String) {
        if (acc.kind == AccountKind.PROTON) proton(acc.id).emptyFolder(folderId)
        if (acc.kind == AccountKind.IMAP) {
            db.folders().all(acc.id).firstOrNull { it.id == folderId }?.remoteName?.let { imap(acc).emptyFolder(it) }
        }
        val gone = db.messages().idsIn(acc.id, "%,$folderId,%")
        if (gone.isNotEmpty()) {
            db.messages().delete(acc.id, gone)
            db.bodies().delete(acc.id, gone)
        }
        runCatching { refreshCounts(acc) }
    }

    suspend fun unsubscribe(acc: AccountEntity, messageId: String) {
        if (acc.kind == AccountKind.PROTON) proton(acc.id).unsubscribe(messageId)
    }

    suspend fun notSpam(acc: AccountEntity, message: MessageEntity) {
        if (acc.kind == AccountKind.PROTON) runCatching { proton(acc.id).markHam(message.id) }
        act(acc, Targets(messageIds = listOf(message.id)), MailAction.Move(SystemFolder.INBOX), SystemFolder.SPAM)
    }

    suspend fun createLabel(acc: AccountEntity, name: String, color: String, folder: Boolean) {
        if (acc.kind == AccountKind.PROTON) {
            proton(acc.id).createLabel(name, color, folder)
            syncFolders(acc)
        }
    }

    suspend fun deleteLabel(acc: AccountEntity, id: String) {
        if (acc.kind == AccountKind.PROTON) {
            proton(acc.id).deleteLabel(id)
            db.folders().delete(acc.id, id)
        }
    }

    // ---- search ---------------------------------------------------------------------------------

    suspend fun search(acc: AccountEntity, query: String): List<ThreadRow> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val serverIds = if (acc.kind == AccountKind.PROTON) {
            runCatching { proton(acc.id).search(q) }.getOrDefault(emptyList()).also { store(acc.id, it) }.map { it.id }
        } else emptyList()
        return db.messages().search(acc.id, "%$q%", serverIds.ifEmpty { listOf("") })
    }

    // ---- new mail ---------------------------------------------------------------------------------

    /**
     * Runs every account's event loop once. Returns the new unread inbox messages per account
     * (for notifications).
     */
    suspend fun poll(): Map<AccountEntity, List<MessageEntity>> = pollLock.withLock {
        val out = LinkedHashMap<AccountEntity, List<MessageEntity>>()
        for (acc in db.accounts().all()) {
            if (acc.needsLogin) continue
            if (acc.kind == AccountKind.IMAP) {
                val fresh = runCatching { pollImap(acc) }.getOrDefault(emptyList())
                if (fresh.isNotEmpty()) out[acc] = fresh
                continue
            }
            val fresh = runCatching { pollProton(acc) }.getOrElse { e ->
                if (e is com.lamboorg.mail.proton.AuthRequiredException) db.accounts().upsert(acc.copy(needsLogin = true))
                emptyList()
            }
            if (fresh.isNotEmpty()) out[acc] = fresh
        }
        out
    }

    private suspend fun pollImap(acc: AccountEntity): List<MessageEntity> {
        // A login every minute is a lot for IMAP servers; every two is plenty.
        val now = System.currentTimeMillis()
        if (now - (lastImapPoll[acc.id] ?: 0) < 110_000) return emptyList()
        lastImapPoll[acc.id] = now
        val (state, list) = imap(acc).newSince(acc.lastEventId)
        db.accounts().setEventId(acc.id, state)
        if (acc.lastEventId == null) return emptyList()
        store(acc.id, list)
        return list.filter { it.unread }
    }

    private suspend fun pollProton(acc: AccountEntity): List<MessageEntity> {
        val pm = proton(acc.id)
        var eventId = acc.lastEventId ?: run {
            db.accounts().setEventId(acc.id, pm.latestEventId())
            refresh(acc, SystemFolder.INBOX)
            return emptyList()
        }
        val fresh = ArrayList<MessageEntity>()
        var rounds = 0
        var labelsChanged = false
        var contactsChanged = false
        while (rounds++ < 20) {
            val ev = pm.events(eventId)
            if (ev.refresh) {
                db.messages().deleteAccount(acc.id)
                db.bodies().deleteAccount(acc.id)
                eventId = pm.latestEventId()
                db.accounts().setEventId(acc.id, eventId)
                syncFolders(acc)
                refresh(acc, SystemFolder.INBOX)
                return emptyList()
            }
            store(acc.id, ev.created)
            if (ev.updated.isNotEmpty()) {
                val ids = ev.updated.mapNotNull { it["ID"]?.let { p -> (p as? kotlinx.serialization.json.JsonPrimitive)?.content } }
                val existing = db.messages().getAll(acc.id, ids).associateBy { it.id }
                val merged = ev.updated.mapNotNull { j ->
                    val id = (j["ID"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
                    pm.merge(existing[id], j)
                }
                db.messages().upsertAll(merged)
            }
            if (ev.deleted.isNotEmpty()) {
                db.messages().delete(acc.id, ev.deleted)
                db.bodies().delete(acc.id, ev.deleted)
            }
            for ((id, c) in ev.counts) db.folders().setCounts(acc.id, id, c.first, c.second)
            labelsChanged = labelsChanged || ev.labelsChanged
            contactsChanged = contactsChanged || ev.contactsChanged
            fresh += ev.created.filter { it.unread && ",${SystemFolder.INBOX}," in it.labels && !it.isDraft && it.flags and MsgFlag.SENT == 0L }
            eventId = ev.nextEventId
            if (!ev.more) break
        }
        db.accounts().setEventId(acc.id, eventId)
        if (labelsChanged) runCatching { syncFolders(acc) }
        if (contactsChanged) {
            runCatching { syncContacts(acc) }
            runCatching { if (com.lamboorg.mail.contacts.PhoneContacts.isOn(context, acc.email)) com.lamboorg.mail.contacts.PhoneContacts.syncNow(acc.email) }
        }
        return fresh
    }

    // ---- contacts ------------------------------------------------------------------------------------

    suspend fun syncContacts(acc: AccountEntity) {
        if (acc.kind != AccountKind.PROTON) return
        val list = proton(acc.id).contactEmails()
        db.contacts().clearSynced(acc.id)
        db.contacts().putAll(list.map { (cid, name, email) ->
            ContactEntity(key = "${acc.id}:${email.lowercase()}", accountId = acc.id, contactId = cid, name = name, email = email)
        })
    }

    suspend fun suggest(q: String): List<ContactEntity> = if (q.isBlank()) emptyList() else db.contacts().suggest("%${q.trim()}%")

    suspend fun rememberRecipients(accountId: String, list: List<MailAddress>) {
        val now = System.currentTimeMillis()
        for (a in list) {
            if (db.contacts().markUsed(a.address, now) == 0) {
                db.contacts().putAll(listOf(ContactEntity("$accountId:${a.address.lowercase()}", accountId, null, a.name, a.address, now, 1)))
            }
        }
    }

    companion object {
        /** Folders a message can only be in one of ("locations" in Proton). */
        val LOCATIONS = setOf(
            SystemFolder.INBOX, SystemFolder.TRASH, SystemFolder.SPAM, SystemFolder.ARCHIVE,
            SystemFolder.SENT, SystemFolder.DRAFTS, SystemFolder.SNOOZED,
        )

        val ACCOUNT_COLORS = listOf(
            0xFF6D4AFF.toInt(), 0xFF1EA885.toInt(), 0xFFE8643C.toInt(), 0xFF2F80ED.toInt(),
            0xFFD6336C.toInt(), 0xFFB98900.toInt(),
        )
    }
}

fun MessageEntity.labelSet(): Set<String> = labels.trim(',').split(',').filter { it.isNotEmpty() }.toSet()
fun Set<String>.encode(): String = joinToString(",", prefix = ",", postfix = ",")
