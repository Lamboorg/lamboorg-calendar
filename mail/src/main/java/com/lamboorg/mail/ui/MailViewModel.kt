package com.lamboorg.mail.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lamboorg.mail.core.ComposeMode
import com.lamboorg.mail.core.DraftAttachment
import com.lamboorg.mail.core.DraftState
import com.lamboorg.mail.core.HtmlCleaner
import com.lamboorg.mail.core.MailAction
import com.lamboorg.mail.core.MailAddress
import com.lamboorg.mail.core.MsgFlag
import com.lamboorg.mail.core.OpenMessage
import com.lamboorg.mail.core.MailSender
import com.lamboorg.mail.core.RecipientSecurity
import com.lamboorg.mail.core.Targets
import com.lamboorg.mail.core.parseAddresses
import com.lamboorg.mail.data.AccountEntity
import com.lamboorg.mail.data.AccountKind
import com.lamboorg.mail.data.ContactEntity
import com.lamboorg.mail.data.FolderEntity
import com.lamboorg.mail.data.MessageEntity
import com.lamboorg.mail.data.Settings
import com.lamboorg.mail.data.SystemFolder
import com.lamboorg.mail.data.ThreadRow
import com.lamboorg.mail.graph
import com.lamboorg.mail.notify.Poller
import com.lamboorg.mail.proton.AuthRequiredException
import com.lamboorg.mail.proton.OwnAddress
import com.lamboorg.mail.proton.ProtonApi
import com.lamboorg.mail.proton.ProtonLogin
import com.lamboorg.mail.proton.SessionStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface Screen {
    data object Mailbox : Screen
    data class Reader(val accountId: String, val threadId: String, val folderId: String, val focusMessageId: String? = null) : Screen
    data object Compose : Screen
    data object Settings : Screen
    data object AddAccount : Screen
    data object Contacts : Screen
}

sealed interface SignInState {
    data object Idle : SignInState
    data object Working : SignInState
    data class HumanVerification(val url: String) : SignInState
    data object TwoFactor : SignInState
    data object MailboxPassword : SignInState
    data class Error(val message: String) : SignInState
}

data class Toast(val text: String, val actionLabel: String? = null, val action: (() -> Unit)? = null, val long: Boolean = false)

@OptIn(ExperimentalCoroutinesApi::class)
class MailViewModel(app: Application) : AndroidViewModel(app) {
    private val g = app.graph
    val repo = g.repo
    val images = g.images

    val settings: StateFlow<Settings> = g.prefs.settings

    private val _toasts = MutableSharedFlow<Toast>(extraBufferCapacity = 8)
    val toasts: SharedFlow<Toast> = _toasts.asSharedFlow()
    fun toast(text: String, actionLabel: String? = null, long: Boolean = false, action: (() -> Unit)? = null) {
        _toasts.tryEmit(Toast(text, actionLabel, action, long))
    }

    // ---- navigation ----------------------------------------------------------------------------

    private val _stack = MutableStateFlow<List<Screen>>(listOf(Screen.Mailbox))
    val stack: StateFlow<List<Screen>> = _stack.asStateFlow()
    fun push(s: Screen) { _stack.value = _stack.value + s }
    fun back(): Boolean {
        val s = _stack.value
        if (s.size <= 1) return false
        if (s.last() == Screen.Compose) closeComposer(save = true)
        _stack.value = s.dropLast(1)
        return true
    }
    private fun replaceTop(s: Screen) { _stack.value = _stack.value.dropLast(1) + s }

    // ---- accounts & mailbox ----------------------------------------------------------------------

    val accounts: StateFlow<List<AccountEntity>> = repo.accounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val _accountId = MutableStateFlow(g.prefs.current.lastAccount)
    val accountId: StateFlow<String?> = _accountId.asStateFlow()
    val account: StateFlow<AccountEntity?> = combine(accounts, _accountId) { list, id ->
        list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _folderId = MutableStateFlow(SystemFolder.INBOX)
    val folderId: StateFlow<String> = _folderId.asStateFlow()
    private val limit = MutableStateFlow(60)

    val folders: StateFlow<List<FolderEntity>> = account.flatMapLatest { a -> if (a == null) flowOf(emptyList()) else repo.folders(a.id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val allFolders: StateFlow<List<FolderEntity>> = repo.allFolders().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val threads: StateFlow<List<ThreadRow>> = combine(account, _folderId, limit, settings.map { it.conversations }) { a, f, l, conv -> Quad(a, f, l, conv) }
        .flatMapLatest { (a, f, l, conv) -> if (a == null) flowOf(emptyList()) else repo.threads(a.id, f, l, conv && !isNonConversationFolder(f)) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private data class Quad(val a: AccountEntity?, val f: String, val l: Int, val conv: Boolean)

    private fun isNonConversationFolder(f: String) = f == SystemFolder.DRAFTS || f == SystemFolder.SCHEDULED

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()

    private var foregroundLoop: Job? = null

    init {
        viewModelScope.launch {
            account.collect { a ->
                if (a != null && a.id != _accountId.value) _accountId.value = a.id
            }
        }
        viewModelScope.launch {
            var last: Pair<String?, String>? = null
            combine(account, _folderId) { a, f -> a to f }.collect { (a, f) ->
                val key = a?.id to f
                if (a != null && key != last) {
                    last = key
                    refresh(quiet = true)
                }
            }
        }
    }

    /** While the app is open, check for new mail every 30 s. */
    fun onForeground() {
        foregroundLoop?.cancel()
        foregroundLoop = viewModelScope.launch {
            while (isActive) {
                // New mail found while the app is open still gets a notification (like Gmail).
                runCatching { Poller.runOnce(getApplication()) }
                delay(30_000)
            }
        }
    }

    fun onBackground() { foregroundLoop?.cancel() }

    fun selectAccount(id: String) {
        _accountId.value = id
        g.prefs.update { it.copy(lastAccount = id) }
        _folderId.value = SystemFolder.INBOX
        _selection.value = emptySet()
        limit.value = 60
    }

    fun selectFolder(id: String) {
        _folderId.value = id
        _selection.value = emptySet()
        limit.value = 60
    }

    fun refresh(quiet: Boolean = false) = viewModelScope.launch {
        val a = account.value ?: return@launch
        if (!quiet) _refreshing.value = true
        try {
            if (folders.value.isEmpty()) repo.syncFolders(a)
            repo.refresh(a, _folderId.value)
            runCatching { repo.poll() }
            launch { repo.prefetch(a, _folderId.value) }
        } catch (e: AuthRequiredException) {
            repo.updateAccount(a.copy(needsLogin = true))
            toast("${a.email}: sign in again", "Sign in") { push(Screen.AddAccount) }
        } catch (e: Exception) {
            if (!quiet) toast(e.message ?: "Couldn't refresh")
        } finally {
            _refreshing.value = false
        }
    }

    fun loadMore() = viewModelScope.launch {
        val a = account.value ?: return@launch
        val current = threads.value.size
        limit.value = limit.value + 50
        runCatching { repo.refresh(a, _folderId.value, page = current / 50) }
    }

    private fun conversationsOn() = settings.value.conversations && !isNonConversationFolder(_folderId.value)

    private fun targetsOf(keys: Collection<String>) =
        if (conversationsOn()) Targets(threadIds = keys.toList()) else Targets(messageIds = keys.toList())

    fun keyOf(row: ThreadRow) = if (conversationsOn()) row.m.threadId else row.m.id

    fun toggleSelect(key: String) {
        val s = _selection.value
        _selection.value = if (key in s) s - key else s + key
    }

    fun clearSelection() { _selection.value = emptySet() }

    fun selectAll() { _selection.value = threads.value.map { keyOf(it) }.toSet() }

    /** Runs an action on threads (or messages) of the current folder, with Undo for moves. */
    fun act(keys: Collection<String>, action: MailAction, undoable: Boolean = true) {
        val a = account.value ?: return
        val folder = _folderId.value
        val targets = targetsOf(keys)
        _selection.value = emptySet()
        viewModelScope.launch {
            try {
                repo.act(a, targets, action, folder)
                val n = keys.size
                val what = if (n == 1) "Conversation" else "$n conversations"
                val label = when (action) {
                    is MailAction.Move -> when (action.folderId) {
                        SystemFolder.ARCHIVE -> "$what archived"
                        SystemFolder.TRASH -> "$what moved to trash"
                        SystemFolder.SPAM -> "$what moved to spam"
                        SystemFolder.INBOX -> "$what moved to inbox"
                        else -> "$what moved to ${folderName(action.folderId)}"
                    }
                    is MailAction.Snooze -> "Snoozed until ${formatWhen(action.untilSeconds)}"
                    MailAction.DeleteForever -> "Deleted forever"
                    else -> null
                }
                if (label != null) {
                    if (undoable && action is MailAction.Move && folder != action.folderId) {
                        toast(label, "Undo") { viewModelScope.launch { runCatching { repo.act(a, targets, MailAction.Move(folder), action.folderId) } } }
                    } else toast(label)
                }
            } catch (e: Exception) {
                toast(e.message ?: "That didn't work")
            }
        }
    }

    fun folderName(id: String): String = folders.value.firstOrNull { it.id == id }?.name ?: id

    fun emptyFolder() = viewModelScope.launch {
        val a = account.value ?: return@launch
        runCatching { repo.emptyFolder(a, _folderId.value) }
            .onSuccess { toast("Emptied") }
            .onFailure { toast(it.message ?: "Couldn't empty the folder") }
    }

    // ---- search -----------------------------------------------------------------------------------

    private val _searchResults = MutableStateFlow<List<ThreadRow>?>(null)
    val searchResults: StateFlow<List<ThreadRow>?> = _searchResults.asStateFlow()
    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()
    private var searchJob: Job? = null

    fun search(q: String) {
        searchJob?.cancel()
        if (q.isBlank()) { _searchResults.value = null; return }
        searchJob = viewModelScope.launch {
            delay(350)
            val a = account.value ?: return@launch
            _searching.value = true
            try { _searchResults.value = repo.search(a, q) } finally { _searching.value = false }
        }
    }

    fun closeSearch() { searchJob?.cancel(); _searchResults.value = null }

    // ---- reader -----------------------------------------------------------------------------------

    private val _bodies = MutableStateFlow<Map<String, OpenMessage>>(emptyMap())
    val bodies: StateFlow<Map<String, OpenMessage>> = _bodies.asStateFlow()
    private val _bodyErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val bodyErrors: StateFlow<Map<String, String>> = _bodyErrors.asStateFlow()
    private val _remoteAllowed = MutableStateFlow<Set<String>>(emptySet())
    val remoteAllowed: StateFlow<Set<String>> = _remoteAllowed.asStateFlow()

    fun threadMessages(accountId: String, threadId: String) = repo.thread(accountId, threadId)

    fun openThread(row: ThreadRow) {
        val folder = _folderId.value
        if (row.m.isDraft && folder == SystemFolder.DRAFTS) { editDraft(row.m); return }
        push(Screen.Reader(row.m.accountId, if (conversationsOn()) row.m.threadId else row.m.threadId, folder, if (conversationsOn()) null else row.m.id))
    }

    fun openFromNotification(accountId: String, threadId: String, messageId: String?) {
        if (_accountId.value != accountId) selectAccount(accountId)
        g.notifier.cancelAll(accountId)
        _stack.value = listOf(Screen.Mailbox, Screen.Reader(accountId, threadId, SystemFolder.INBOX, messageId))
    }

    fun onThreadShown(accountId: String, threadId: String) = viewModelScope.launch {
        val a = accounts.value.firstOrNull { it.id == accountId } ?: return@launch
        runCatching { repo.loadThread(a, threadId) }
        val msgs = repo.db.messages().threadNow(accountId, threadId)
        if (msgs.any { it.unread }) {
            runCatching { repo.act(a, Targets(threadIds = listOf(threadId)), MailAction.Read(true), _folderId.value) }
        }
        g.notifier.cancelAll(accountId)
    }

    fun loadBody(accountId: String, messageId: String, force: Boolean = false) = viewModelScope.launch {
        if (!force && _bodies.value.containsKey(messageId)) return@launch
        val a = accounts.value.firstOrNull { it.id == accountId } ?: return@launch
        try {
            val open = repo.open(a, messageId, force)
            _bodies.value = _bodies.value + (messageId to open)
            _bodyErrors.value = _bodyErrors.value - messageId
        } catch (e: Exception) {
            _bodyErrors.value = _bodyErrors.value + (messageId to (e.message ?: "Couldn't open this message"))
        }
    }

    fun allowRemote(messageId: String) { _remoteAllowed.value = _remoteAllowed.value + messageId }

    fun actOnMessage(m: MessageEntity, action: MailAction, folderForContext: String) {
        val a = accounts.value.firstOrNull { it.id == m.accountId } ?: return
        viewModelScope.launch {
            runCatching { repo.act(a, Targets(messageIds = listOf(m.id)), action, folderForContext) }
                .onFailure { toast(it.message ?: "That didn't work") }
        }
    }

    fun actOnThread(accountId: String, threadId: String, action: MailAction, folder: String, closeAfter: Boolean) {
        val a = accounts.value.firstOrNull { it.id == accountId } ?: return
        if (closeAfter) back()
        viewModelScope.launch {
            try {
                repo.act(a, Targets(threadIds = listOf(threadId)), action, folder)
                if (action is MailAction.Move && action.folderId != folder) {
                    val text = when (action.folderId) {
                        SystemFolder.ARCHIVE -> "Archived"
                        SystemFolder.TRASH -> "Moved to trash"
                        SystemFolder.SPAM -> "Moved to spam"
                        else -> "Moved to ${folderName(action.folderId)}"
                    }
                    toast(text, "Undo") { viewModelScope.launch { runCatching { repo.act(a, Targets(threadIds = listOf(threadId)), MailAction.Move(folder), action.folderId) } } }
                } else if (action is MailAction.Snooze) {
                    toast("Snoozed until ${formatWhen(action.untilSeconds)}")
                }
            } catch (e: Exception) {
                toast(e.message ?: "That didn't work")
            }
        }
    }

    fun unsubscribe(m: MessageEntity) = viewModelScope.launch {
        val a = accounts.value.firstOrNull { it.id == m.accountId } ?: return@launch
        runCatching { repo.unsubscribe(a, m.id) }
            .onSuccess { toast("Unsubscribed") }
            .onFailure { toast(it.message ?: "Couldn't unsubscribe") }
    }

    fun notSpam(m: MessageEntity) = viewModelScope.launch {
        val a = accounts.value.firstOrNull { it.id == m.accountId } ?: return@launch
        runCatching { repo.notSpam(a, m) }.onSuccess { toast("Moved to inbox") }
    }

    suspend fun attachmentFile(m: MessageEntity, att: com.lamboorg.mail.core.AttachmentInfo): java.io.File? {
        val a = accounts.value.firstOrNull { it.id == m.accountId } ?: return null
        return runCatching { repo.attachmentFile(a, m, att) }.onFailure { toast(it.message ?: "Couldn't download it") }.getOrNull()
    }

    suspend fun inlineImage(m: MessageEntity, cid: String): Pair<String, ByteArray>? {
        val a = accounts.value.firstOrNull { it.id == m.accountId } ?: return null
        return runCatching { repo.inlineImage(a, m, cid) }.getOrNull()
    }

    suspend fun proxiedImage(accountId: String, url: String): ByteArray? =
        runCatching { repo.proton(accountId).proxiedImage(url) }.getOrNull()

    // ---- composer -----------------------------------------------------------------------------------

    private val _draft = MutableStateFlow<DraftState?>(null)
    val draft: StateFlow<DraftState?> = _draft.asStateFlow()
    private val _fromOptions = MutableStateFlow<List<OwnAddress>>(emptyList())
    val fromOptions: StateFlow<List<OwnAddress>> = _fromOptions.asStateFlow()
    private val _security = MutableStateFlow<Map<String, RecipientSecurity>>(emptyMap())
    val security: StateFlow<Map<String, RecipientSecurity>> = _security.asStateFlow()
    private val _uploading = MutableStateFlow(0)
    val uploading: StateFlow<Int> = _uploading.asStateFlow()
    private var autosave: Job? = null
    private var savedHash = 0
    private var sendJob: Job? = null

    private fun sender(accountId: String): MailSender = repo.sender(accounts.value.first { it.id == accountId })

    /** Your sending addresses: Proton addresses, or the IMAP account's own address. */
    private suspend fun ownAddresses(a: AccountEntity): List<OwnAddress> =
        if (a.kind == AccountKind.IMAP) listOf(OwnAddress("imap", a.email, a.name, a.signature.orEmpty().let { HtmlCleaner.plainToHtml(it).takeIf { _ -> it.isNotBlank() } ?: "" }, true, 0))
        else runCatching { repo.proton(a.id).keyring.addresses().filter { it.enabled } }.getOrDefault(emptyList())

    fun compose(mode: ComposeMode = ComposeMode.NEW, source: MessageEntity? = null, to: List<MailAddress> = emptyList()) {
        val a = (source?.let { s -> accounts.value.firstOrNull { it.id == s.accountId } }) ?: account.value ?: run { push(Screen.AddAccount); return }
        viewModelScope.launch {
            val addresses = ownAddresses(a)
            _fromOptions.value = addresses
            val own = addresses.map { it.email.lowercase() }.toSet()
            val from = source?.addressId?.let { id -> addresses.firstOrNull { it.id == id } } ?: addresses.firstOrNull()
            val signature = from?.signature.orEmpty()
            var d = DraftState(accountId = a.id, from = from, to = to, signatureHtml = signature)
            if (source != null && mode != ComposeMode.NEW) {
                val body = runCatching { repo.open(a, source.id) }.getOrNull()
                val quote = quoteHtml(source, body, mode == ComposeMode.FORWARD)
                val subj = source.subject
                when (mode) {
                    ComposeMode.REPLY, ComposeMode.REPLY_ALL -> {
                        val replyTo = parseAddresses(source.replyTo).ifEmpty { listOf(MailAddress(source.fromName, source.fromAddress)) }
                        val isOwn = source.fromAddress.lowercase() in own
                        val toList = if (isOwn) parseAddresses(source.toList) else replyTo
                        val ccList = if (mode == ComposeMode.REPLY_ALL) {
                            (parseAddresses(source.toList) + parseAddresses(source.ccList))
                                .filter { it.address.lowercase() !in own && toList.none { t -> t.address.equals(it.address, true) } }
                        } else emptyList()
                        d = d.copy(
                            to = toList.filter { it.address.lowercase() !in own || isOwn },
                            cc = ccList.distinctBy { it.address.lowercase() },
                            subject = if (subj.startsWith("Re:", true)) subj else "Re: $subj",
                            quoteHtml = quote,
                            parentId = source.id,
                            action = if (mode == ComposeMode.REPLY) 0 else 1,
                        )
                    }
                    ComposeMode.FORWARD -> d = d.copy(
                        subject = if (subj.startsWith("Fwd:", true) || subj.startsWith("Fw:", true)) subj else "Fwd: $subj",
                        quoteHtml = quote,
                        parentId = source.id,
                        action = 2,
                    )
                    else -> {}
                }
            }
            _draft.value = d
            savedHash = 0
            _security.value = emptyMap()
            push(Screen.Compose)
            d.recipients.forEach { checkSecurity(a.id, it.address) }
            if (mode == ComposeMode.FORWARD && source != null) forwardAttachments(a, source)
        }
    }

    private suspend fun forwardAttachments(a: AccountEntity, source: MessageEntity) {
        val body = runCatching { repo.open(a, source.id) }.getOrNull() ?: return
        val atts = body.attachments.filter { !it.inline }
        if (atts.isEmpty()) return
        for (att in atts) {
            val file = runCatching { repo.attachmentFile(a, source, att) }.getOrNull() ?: continue
            addAttachmentBytes(att.name, att.mimeType, file.readBytes())
        }
    }

    private fun editDraft(m: MessageEntity) {
        val a = accounts.value.firstOrNull { it.id == m.accountId } ?: return
        viewModelScope.launch {
            val addresses = ownAddresses(a)
            _fromOptions.value = addresses
            val body = runCatching { repo.open(a, m.id, force = true) }.getOrNull()
            val text = body?.let { HtmlCleaner.toText(it.html) }.orEmpty()
            _draft.value = DraftState(
                accountId = a.id,
                draftId = m.id,
                from = addresses.firstOrNull { it.id == m.addressId } ?: addresses.firstOrNull(),
                to = parseAddresses(m.toList),
                cc = parseAddresses(m.ccList),
                bcc = parseAddresses(m.bccList),
                subject = m.subject,
                text = text,
                attachments = body?.attachments.orEmpty().filter { it.keyPackets != null && a.kind == AccountKind.PROTON }.map {
                    DraftAttachment(it.id, it.name, it.size, it.mimeType, keyPackets = it.keyPackets!!)
                },
            )
            savedHash = _draft.value.hashCode()
            push(Screen.Compose)
        }
    }

    private fun quoteHtml(m: MessageEntity, body: OpenMessage?, forward: Boolean): String {
        val date = SimpleDateFormat("EEE, MMM d, yyyy 'at' HH:mm", Locale.getDefault()).format(Date(m.time * 1000))
        val who = HtmlCleaner.plainToHtml("${m.fromName.ifBlank { m.fromAddress }} <${m.fromAddress}>").removePrefix("""<div class="lm-plain">""").removeSuffix("<br></div>")
        val original = body?.html?.let { HtmlCleaner.unfold(it) } ?: HtmlCleaner.plainToHtml(m.snippet.orEmpty())
        return if (forward) {
            val to = parseAddresses(m.toList).joinToString(", ") { it.address }
            """<div class="protonmail_quote"><br>------- Forwarded Message -------<br>From: $who<br>Date: $date<br>Subject: ${org.jsoup.nodes.Entities.escape(m.subject)}<br>To: ${org.jsoup.nodes.Entities.escape(to)}<br><br><blockquote class="protonmail_quote" type="cite">$original</blockquote></div>"""
        } else {
            """<div class="protonmail_quote"><br>On $date, $who wrote:<br><blockquote class="protonmail_quote" type="cite">$original</blockquote></div>"""
        }
    }

    fun updateDraft(block: (DraftState) -> DraftState) {
        val d = _draft.value ?: return
        val next = block(d)
        if (next.from?.id != d.from?.id && next.signatureHtml == d.signatureHtml) {
            _draft.value = next.copy(signatureHtml = next.from?.signature.orEmpty())
        } else _draft.value = next
        scheduleAutosave()
    }

    fun addRecipient(field: Int, a: MailAddress) {
        updateDraft { d ->
            when (field) {
                0 -> d.copy(to = (d.to + a).distinctBy { it.address.lowercase() })
                1 -> d.copy(cc = (d.cc + a).distinctBy { it.address.lowercase() })
                else -> d.copy(bcc = (d.bcc + a).distinctBy { it.address.lowercase() })
            }
        }
        checkSecurity(_draft.value?.accountId ?: return, a.address)
    }

    fun removeRecipient(field: Int, a: MailAddress) = updateDraft { d ->
        when (field) {
            0 -> d.copy(to = d.to - a)
            1 -> d.copy(cc = d.cc - a)
            else -> d.copy(bcc = d.bcc - a)
        }
    }

    private fun checkSecurity(accountId: String, address: String) = viewModelScope.launch {
        val key = address.lowercase()
        if (_security.value.containsKey(key)) return@launch
        val s = runCatching { sender(accountId).security(address) }.getOrNull() ?: return@launch
        _security.value = _security.value + (key to s)
    }

    suspend fun suggest(q: String): List<ContactEntity> = repo.suggest(q)

    private fun scheduleAutosave() {
        autosave?.cancel()
        autosave = viewModelScope.launch {
            delay(4000)
            saveDraft(quiet = true)
        }
    }

    private suspend fun saveDraft(quiet: Boolean): String? {
        val d = _draft.value ?: return null
        val empty = d.text.isBlank() && d.subject.isBlank() && d.recipients.isEmpty() && d.attachments.isEmpty()
        if (empty && d.draftId == null) return null
        if (d.hashCode() == savedHash && d.draftId != null) return d.draftId
        return try {
            val id = sender(d.accountId).save(d)
            val now = _draft.value
            if (now != null) _draft.value = now.copy(draftId = id)
            savedHash = _draft.value.hashCode()
            id
        } catch (e: Exception) {
            if (!quiet) toast(e.message ?: "Couldn't save the draft")
            null
        }
    }

    fun addAttachments(uris: List<Uri>) = viewModelScope.launch {
        val cr = getApplication<Application>().contentResolver
        for (uri in uris) {
            val (name, size) = cr.query(uri, null, null, null, null)?.use { c ->
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (c.moveToFirst()) (if (ni >= 0) c.getString(ni) else null) to (if (si >= 0) c.getLong(si) else 0L) else null to 0L
            } ?: (null to 0L)
            if (size > 25L * 1024 * 1024) { toast("${name ?: "File"} is over 25 MB"); continue }
            val bytes = runCatching { cr.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() ?: continue
            addAttachmentBytes(name ?: "attachment", cr.getType(uri) ?: "application/octet-stream", bytes)
        }
    }

    private suspend fun addAttachmentBytes(name: String, mime: String, bytes: ByteArray) {
        _uploading.value++
        try {
            val id = saveDraft(quiet = false) ?: run {
                // Empty draft: save it anyway so the file has somewhere to go.
                val d = _draft.value ?: return
                val newId = sender(d.accountId).save(d)
                _draft.value = _draft.value?.copy(draftId = newId)
                newId
            }
            val d = _draft.value ?: return
            val att = sender(d.accountId).upload(d, id, name, mime, bytes)
            _draft.value = _draft.value?.let { it.copy(attachments = it.attachments + att) }
        } catch (e: Exception) {
            toast("$name: ${e.message ?: "upload failed"}")
        } finally {
            _uploading.value--
        }
    }

    fun removeAttachment(att: DraftAttachment) {
        val d = _draft.value ?: return
        _draft.value = d.copy(attachments = d.attachments - att)
        viewModelScope.launch { runCatching { sender(d.accountId).removeAttachment(att.id) } }
    }

    fun discardDraft() {
        val d = _draft.value ?: return
        autosave?.cancel()
        _draft.value = null
        if (_stack.value.lastOrNull() == Screen.Compose) _stack.value = _stack.value.dropLast(1)
        if (d.draftId != null) viewModelScope.launch { runCatching { sender(d.accountId).deleteDraft(d.draftId) } }
        toast("Draft discarded")
    }

    private fun closeComposer(save: Boolean) {
        autosave?.cancel()
        val d = _draft.value
        _draft.value = null
        if (save && d != null) {
            viewModelScope.launch {
                val empty = d.text.isBlank() && d.subject.isBlank() && d.recipients.isEmpty() && d.attachments.isEmpty()
                if (empty) {
                    d.draftId?.let { runCatching { sender(d.accountId).deleteDraft(it) } }
                    return@launch
                }
                runCatching { sender(d.accountId).save(d) }
                    .onSuccess { toast("Saved to drafts") }
                    .onFailure { toast("Couldn't save the draft: ${it.message}") }
            }
        }
    }

    fun send() {
        val d = _draft.value ?: return
        if (d.recipients.isEmpty()) { toast("Add a recipient first"); return }
        if (_uploading.value > 0) { toast("Wait for the attachments to finish uploading"); return }
        val bad = d.recipients.firstOrNull { !it.address.matches(Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) }
        if (bad != null) { toast("${bad.address} isn't a valid address"); return }
        autosave?.cancel()
        _draft.value = null
        _stack.value = _stack.value.dropLast(1)
        val seconds = settings.value.undoSendSeconds
        var cancelled = false
        sendJob = viewModelScope.launch {
            val id = try {
                sender(d.accountId).save(d)
            } catch (e: Exception) {
                toast("Couldn't send: ${e.message}", "Edit", long = true) { reopen(d) }
                return@launch
            }
            if (seconds > 0) {
                toast(if (d.scheduleAt > 0) "Scheduling…" else "Sending…", "Undo") {
                    cancelled = true
                    reopen(d.copy(draftId = id))
                }
                delay(seconds * 1000L)
            }
            if (cancelled) return@launch
            try {
                sender(d.accountId).send(d.copy(draftId = id), id)
                repo.rememberRecipients(d.accountId, d.recipients)
                toast(if (d.scheduleAt > 0) "Scheduled for ${formatWhen(d.scheduleAt)}" else "Sent")
                accounts.value.firstOrNull { it.id == d.accountId }?.let { a -> runCatching { repo.poll() }; runCatching { repo.refreshCounts(a) } }
            } catch (e: Exception) {
                toast("Couldn't send: ${e.message}", "Edit", long = true) { reopen(d.copy(draftId = id)) }
            }
        }
    }

    private fun reopen(d: DraftState) {
        _draft.value = d
        savedHash = 0
        push(Screen.Compose)
    }

    // ---- writing assistant --------------------------------------------------------------------------

    val assistantState = g.assistant.state
    private val _assistText = MutableStateFlow("")
    val assistText: StateFlow<String> = _assistText.asStateFlow()
    private val _assistBusy = MutableStateFlow(false)
    val assistBusy: StateFlow<Boolean> = _assistBusy.asStateFlow()
    private var assistJob: Job? = null

    fun downloadAssistant() = g.assistant.download()
    fun cancelAssistantDownload() = g.assistant.cancelDownload()
    fun deleteAssistant() { g.assistant.delete(); toast("Assistant model deleted") }

    fun assist(task: com.lamboorg.mail.assistant.AssistTask, instruction: String, language: String?) {
        val d = _draft.value ?: return
        assistJob?.cancel()
        val original = d.quoteHtml.takeIf { it.isNotBlank() }?.let { HtmlCleaner.toText(it) }
        val sender = d.from?.displayName?.ifBlank { null } ?: accounts.value.firstOrNull { it.id == d.accountId }?.name.orEmpty()
        assistJob = viewModelScope.launch {
            _assistBusy.value = true
            _assistText.value = ""
            try {
                val out = g.assistant.write(task, d.text, original, instruction, language, sender) { _assistText.value = it }
                _assistText.value = out
                if (out.isBlank()) toast("The assistant had nothing to say. Try different words.")
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) toast(e.message ?: "The assistant failed")
            } finally {
                _assistBusy.value = false
            }
        }
    }

    fun stopAssist() { g.assistant.stop() }

    fun useAssist(replace: Boolean) {
        val out = _assistText.value.trim()
        if (out.isEmpty()) return
        updateDraft { it.copy(text = if (replace || it.text.isBlank()) out else it.text.trimEnd() + "\n\n" + out) }
        _assistText.value = ""
    }

    fun clearAssist() { _assistText.value = "" }

    // ---- sign-in ---------------------------------------------------------------------------------------

    private val _signIn = MutableStateFlow<SignInState>(SignInState.Idle)
    val signIn: StateFlow<SignInState> = _signIn.asStateFlow()
    private var loginAccountId: String? = null
    private var login: ProtonLogin? = null
    private var loginUser = ""
    private var loginPassword = ""

    private fun loginFor(): ProtonLogin {
        login?.let { return it }
        val id = repo.newAccountId().also { loginAccountId = it }
        val store = SessionStore.forAccount(repo.secure, id)
        return ProtonLogin(ProtonApi(store), store).also { login = it }
    }

    private fun runLogin(block: suspend (ProtonLogin) -> ProtonLogin.Step) {
        _signIn.value = SignInState.Working
        viewModelScope.launch {
            try {
                when (val step = block(loginFor())) {
                    is ProtonLogin.Step.HumanVerification -> _signIn.value = SignInState.HumanVerification(step.url)
                    ProtonLogin.Step.TwoFactor -> _signIn.value = SignInState.TwoFactor
                    ProtonLogin.Step.MailboxPassword -> _signIn.value = SignInState.MailboxPassword
                    is ProtonLogin.Step.Done -> {
                        val id = loginAccountId ?: return@launch
                        val acc = repo.addProtonAccount(id, step.session)
                        loginPassword = ""
                        login = null
                        loginAccountId = null
                        _signIn.value = SignInState.Idle
                        selectAccount(acc.id)
                        _stack.value = listOf(Screen.Mailbox)
                        toast("Signed in as ${acc.email}")
                        Poller.schedule(getApplication())
                        refresh()
                    }
                }
            } catch (e: Exception) {
                _signIn.value = SignInState.Error(e.message ?: "Sign-in failed")
            }
        }
    }

    fun signIn(user: String, password: String) {
        loginUser = user
        loginPassword = password
        login?.reset()
        runLogin { it.start(user, password) }
    }

    fun submitVerification(token: String, type: String) = runLogin { it.withVerification(token, type, loginUser, loginPassword) }
    fun submitTwoFactor(code: String) = runLogin { it.submitTwoFactor(code) }
    fun submitMailboxPassword(pw: String) = runLogin { it.submitMailboxPassword(pw) }
    fun cancelSignIn() {
        login = null
        loginAccountId?.let { SessionStore.forAccount(repo.secure, it).set(null) }
        loginAccountId = null
        _signIn.value = SignInState.Idle
    }

    // ---- IMAP accounts -----------------------------------------------------------------------------

    private val _imapBusy = MutableStateFlow(false)
    val imapBusy: StateFlow<Boolean> = _imapBusy.asStateFlow()
    private val _imapError = MutableStateFlow<String?>(null)
    val imapError: StateFlow<String?> = _imapError.asStateFlow()

    fun addImap(template: AccountEntity, password: String) {
        _imapBusy.value = true
        _imapError.value = null
        viewModelScope.launch {
            try {
                val acc = repo.addImapAccount(template, password)
                selectAccount(acc.id)
                _stack.value = listOf(Screen.Mailbox)
                toast("Added ${acc.email}")
                Poller.schedule(getApplication())
                refresh()
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                _imapError.value = when {
                    msg.contains("AUTHENTICATIONFAILED", true) || msg.contains("Invalid credentials", true) || msg.contains("535") ->
                        "The server refused the login. Check the password (Gmail needs an app password)."
                    msg.contains("UnknownHost", true) || e is java.net.UnknownHostException -> "Can't find that server. Check the host name."
                    msg.isBlank() -> e.javaClass.simpleName
                    else -> msg
                }
            } finally {
                _imapBusy.value = false
            }
        }
    }

    fun removeAccount(a: AccountEntity) = viewModelScope.launch {
        repo.removeAccount(a.id)
        toast("Removed ${a.email}")
        if (_accountId.value == a.id) {
            val next = accounts.value.firstOrNull { it.id != a.id }
            if (next != null) selectAccount(next.id) else _accountId.value = null
        }
    }

    fun setAccountNotify(a: AccountEntity, on: Boolean) = viewModelScope.launch { repo.updateAccount(a.copy(notify = on)) }

    fun updateSettings(block: (Settings) -> Settings) {
        val before = settings.value.pollMinutes
        g.prefs.update(block)
        if (settings.value.pollMinutes != before) Poller.schedule(getApplication())
    }

    fun notificationProblems(): List<String> = accounts.value.flatMap { g.notifier.problems(it) }.distinct()

    fun testNotification() = viewModelScope.launch {
        val a = account.value ?: return@launch
        val m = threads.value.firstOrNull()?.m ?: run { toast("Nothing in this folder to show"); return@launch }
        g.notifier.show(mapOf(a to listOf(m)))
    }

    fun createLabel(name: String, color: String, folder: Boolean) = viewModelScope.launch {
        val a = account.value ?: return@launch
        runCatching { repo.createLabel(a, name, color, folder) }
            .onSuccess { toast(if (folder) "Folder created" else "Label created") }
            .onFailure { toast(it.message ?: "Couldn't create it") }
    }

    fun syncContacts() = viewModelScope.launch {
        for (a in accounts.value) runCatching { repo.syncContacts(a) }
    }

    fun contacts(accountId: String) = repo.db.contacts().observe(accountId)

    companion object {
        fun formatWhen(seconds: Long): String =
            SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(seconds * 1000))

        fun isE2E(m: MessageEntity) = m.flags and MsgFlag.E2E != 0L && m.flags and MsgFlag.INTERNAL != 0L
    }
}
