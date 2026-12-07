@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.lamboorg.mail.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forward
import androidx.compose.material.icons.rounded.HideImage
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Label
import androidx.compose.material.icons.rounded.MarkEmailUnread
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Reply
import androidx.compose.material.icons.rounded.ReplyAll
import androidx.compose.material.icons.rounded.Report
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Unsubscribe
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.mail.core.AttachmentInfo
import com.lamboorg.mail.core.ComposeMode
import com.lamboorg.mail.core.LockInfo
import com.lamboorg.mail.core.MailAction
import com.lamboorg.mail.core.MailAddress
import com.lamboorg.mail.core.MsgFlag
import com.lamboorg.mail.core.OpenMessage
import com.lamboorg.mail.core.parseAddresses
import com.lamboorg.mail.data.FolderKind
import com.lamboorg.mail.data.MessageEntity
import com.lamboorg.mail.data.SystemFolder
import com.lamboorg.mail.ui.EmailBody
import com.lamboorg.mail.ui.MailViewModel
import com.lamboorg.mail.ui.Screen
import com.lamboorg.mail.ui.components.Avatar
import com.lamboorg.mail.ui.components.IconBtn
import com.lamboorg.mail.ui.components.LockIcon
import com.lamboorg.mail.ui.components.fileIcon
import com.lamboorg.mail.ui.components.formatSize
import com.lamboorg.mail.ui.components.lockColor
import com.lamboorg.mail.ui.components.longTime
import com.lamboorg.mail.ui.components.shortTime
import com.lamboorg.mail.ui.theme.L
import kotlinx.coroutines.launch

@Composable
fun ReaderScreen(vm: MailViewModel, screen: Screen.Reader) {
    val c = L.colors
    val messages by remember(screen) { vm.threadMessages(screen.accountId, screen.threadId) }.collectAsState(emptyList())
    val folders by vm.allFolders.collectAsStateWithLifecycle()
    val accountFolders = remember(folders, screen.accountId) { folders.filter { it.accountId == screen.accountId } }
    val settings by vm.settings.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var moveSheet by remember { mutableStateOf(false) }
    var labelSheet by remember { mutableStateOf(false) }
    var snoozeSheet by remember { mutableStateOf(false) }
    var confirmLink by remember { mutableStateOf<Uri?>(null) }
    val ctx = LocalContext.current

    LaunchedEffect(screen) { vm.onThreadShown(screen.accountId, screen.threadId) }

    // In a folder view only show what belongs there (Trash vs. the rest), like Proton.
    val visible = remember(messages, screen.folderId) {
        val inTrash = screen.folderId == SystemFolder.TRASH
        messages.filter { m ->
            val trashed = ",${SystemFolder.TRASH}," in m.labels
            if (inTrash) trashed else !trashed || messages.all { ",${SystemFolder.TRASH}," in it.labels }
        }.ifEmpty { messages }
    }
    val latest = visible.lastOrNull()
    val starred = visible.any { it.starred }
    val inSpam = screen.folderId == SystemFolder.SPAM
    val inTrash = screen.folderId == SystemFolder.TRASH

    val openLink: (Uri) -> Unit = { uri ->
        when {
            uri.scheme == "mailto" -> vm.compose(to = listOf(MailAddress("", uri.schemeSpecificPart.substringBefore('?'))))
            settings.confirmLinks -> confirmLink = uri
            else -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        }
    }

    Column(Modifier.fillMaxSize().background(c.page)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(Icons.Rounded.ArrowBack, "Back", { vm.back() }, tint = c.text)
            Spacer(Modifier.weight(1f))
            if (inSpam && latest != null) {
                IconBtn(Icons.Rounded.Inbox, "Not spam", { vm.notSpam(latest); vm.back() }, tint = c.text)
            } else if (screen.folderId != SystemFolder.ARCHIVE) {
                IconBtn(Icons.Rounded.Archive, "Archive", { vm.actOnThread(screen.accountId, screen.threadId, MailAction.Move(SystemFolder.ARCHIVE), screen.folderId, true) }, tint = c.text)
            }
            IconBtn(
                if (inTrash) Icons.Rounded.DeleteForever else Icons.Rounded.Delete,
                if (inTrash) "Delete forever" else "Trash",
                {
                    vm.actOnThread(screen.accountId, screen.threadId, if (inTrash) MailAction.DeleteForever else MailAction.Move(SystemFolder.TRASH), screen.folderId, true)
                },
                tint = c.text,
            )
            IconBtn(Icons.Rounded.MarkEmailUnread, "Mark unread", {
                vm.actOnThread(screen.accountId, screen.threadId, MailAction.Read(false), screen.folderId, true)
            }, tint = c.text)
            Box {
                IconBtn(Icons.Rounded.MoreVert, "More", { menu = true }, tint = c.text)
                DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = c.surface) {
                    DropdownMenuItem(text = { Text("Move to…") }, leadingIcon = { Icon(Icons.Rounded.DriveFileMove, null) }, onClick = { menu = false; moveSheet = true })
                    DropdownMenuItem(text = { Text("Label as…") }, leadingIcon = { Icon(Icons.Rounded.Label, null) }, onClick = { menu = false; labelSheet = true })
                    DropdownMenuItem(text = { Text("Snooze") }, leadingIcon = { Icon(Icons.Rounded.Snooze, null) }, onClick = { menu = false; snoozeSheet = true })
                    if (!inSpam) DropdownMenuItem(text = { Text("Report spam") }, leadingIcon = { Icon(Icons.Rounded.Report, null) }, onClick = {
                        menu = false
                        vm.actOnThread(screen.accountId, screen.threadId, MailAction.Move(SystemFolder.SPAM), screen.folderId, true)
                    })
                }
            }
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            // Subject
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.Top) {
                Text(
                    latest?.subject?.ifBlank { "(no subject)" } ?: "",
                    color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp,
                    modifier = Modifier.weight(1f).padding(top = 6.dp),
                )
                IconBtn(
                    if (starred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    if (starred) "Unstar" else "Star",
                    { vm.actOnThread(screen.accountId, screen.threadId, MailAction.Star(!starred), screen.folderId, false) },
                    tint = if (starred) c.star else c.text3,
                )
            }
            val labelIds = visible.flatMap { it.labels.trim(',').split(',') }.toSet()
            val labels = accountFolders.filter { it.kind == FolderKind.LABEL && it.id in labelIds }
            if (labels.isNotEmpty()) {
                FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (l in labels) LabelChip(l)
                }
            }
            Spacer(Modifier.height(8.dp))

            val expanded = remember(screen.threadId) { mutableStateOf<Set<String>>(emptySet()) }
            LaunchedEffect(visible.map { it.id }) {
                if (expanded.value.isEmpty() && visible.isNotEmpty()) {
                    val focus = screen.focusMessageId?.let { id -> visible.firstOrNull { it.id == id } }
                    expanded.value = setOfNotNull(focus?.id ?: visible.last().id) + visible.filter { it.unread }.map { it.id }
                }
            }
            for ((i, m) in visible.withIndex()) {
                val isOpen = m.id in expanded.value
                if (isOpen) {
                    LaunchedEffect(m.id) { vm.loadBody(m.accountId, m.id) }
                    MessageCard(
                        vm = vm,
                        m = m,
                        folderId = screen.folderId,
                        onCollapse = { if (visible.size > 1) expanded.value = expanded.value - m.id },
                        onLink = openLink,
                    )
                } else {
                    CollapsedCard(vm, m) { expanded.value = expanded.value + m.id }
                }
                if (i < visible.lastIndex) Spacer(Modifier.height(1.dp).fillMaxWidth().background(c.border))
            }
            Spacer(Modifier.height(24.dp))
        }

        if (latest != null) {
            Row(
                Modifier.fillMaxWidth().background(c.page).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ReplyButton(Icons.Rounded.Reply, "Reply", Modifier.weight(1f)) { vm.compose(ComposeMode.REPLY, latest) }
                val many = (parseAddresses(latest.toList) + parseAddresses(latest.ccList)).size > 1
                if (many) ReplyButton(Icons.Rounded.ReplyAll, "Reply all", Modifier.weight(1f)) { vm.compose(ComposeMode.REPLY_ALL, latest) }
                ReplyButton(Icons.Rounded.Forward, "Forward", Modifier.weight(1f)) { vm.compose(ComposeMode.FORWARD, latest) }
            }
        }
    }

    if (moveSheet) {
        PickFolderSheet(
            title = "Move to",
            folders = accountFolders.filter { (it.kind == FolderKind.FOLDER || it.id in setOf(SystemFolder.INBOX, SystemFolder.ARCHIVE, SystemFolder.SPAM, SystemFolder.TRASH)) && it.id != screen.folderId },
            selected = emptySet(),
            onPick = { f -> moveSheet = false; vm.actOnThread(screen.accountId, screen.threadId, MailAction.Move(f.id), screen.folderId, true) },
            onDismiss = { moveSheet = false },
        )
    }
    if (labelSheet) {
        val labelIds = visible.flatMap { it.labels.trim(',').split(',') }.toSet()
        PickFolderSheet(
            title = "Label as",
            folders = accountFolders.filter { it.kind == FolderKind.LABEL },
            selected = labelIds,
            emptyText = "No labels yet. Create one from the side menu.",
            onPick = { f -> labelSheet = false; vm.actOnThread(screen.accountId, screen.threadId, MailAction.Label(f.id, f.id !in labelIds), screen.folderId, false) },
            onDismiss = { labelSheet = false },
        )
    }
    if (snoozeSheet) {
        SnoozeSheet(onPick = { t -> snoozeSheet = false; vm.actOnThread(screen.accountId, screen.threadId, MailAction.Snooze(t), screen.folderId, true) }, onDismiss = { snoozeSheet = false })
    }
    confirmLink?.let { uri ->
        AlertDialog(
            onDismissRequest = { confirmLink = null },
            containerColor = c.surface,
            title = { Text("Open this link?", color = c.text) },
            text = {
                Column {
                    Text(uri.host ?: "", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text(uri.toString().take(300), color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmLink = null
                    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: ActivityNotFoundException) { vm.toast("No app can open this link") }
                }) { Text("Open", color = c.text, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { confirmLink = null }) { Text("Cancel", color = c.text2) } },
        )
    }
}

@Composable
private fun ReplyButton(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    val c = L.colors
    Row(
        modifier.clip(RoundedCornerShape(14.dp)).border(1.dp, c.borderStrong, RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = c.text, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

@Composable
private fun CollapsedCard(vm: MailViewModel, m: MessageEntity, onExpand: () -> Unit) {
    val c = L.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onExpand).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(m.fromName, m.fromAddress, vm.images, size = 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.fromName.ifBlank { m.fromAddress }, color = c.text, fontWeight = if (m.unread) FontWeight.Bold else FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(shortTime(m.time), color = c.text3, fontSize = 12.sp)
            }
            Text(m.snippet ?: "", color = c.text3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageCard(vm: MailViewModel, m: MessageEntity, folderId: String, onCollapse: () -> Unit, onLink: (Uri) -> Unit) {
    val c = L.colors
    val bodies by vm.bodies.collectAsStateWithLifecycle()
    val errors by vm.bodyErrors.collectAsStateWithLifecycle()
    val remoteAllowed by vm.remoteAllowed.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val body: OpenMessage? = bodies[m.id]
    var details by remember { mutableStateOf(false) }
    var lockSheet by remember { mutableStateOf<LockInfo?>(null) }
    var moreMenu by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxWidth().animateContentSize().padding(bottom = 8.dp)) {
        // Header
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onCollapse).padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Avatar(m.fromName, m.fromAddress, vm.images, size = 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(m.fromName.ifBlank { m.fromAddress }, color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(4.dp))
                    if (body != null) {
                        Box(Modifier.clip(CircleShape).clickable { lockSheet = body.lock }) { LockIcon(body.lock, 15.dp) }
                    } else if (MailViewModel.isE2E(m)) {
                        LockIcon(LockInfo("proton", "plain", ""), 15.dp)
                    }
                    Spacer(Modifier.weight(1f))
                    Text(shortTime(m.time), color = c.text3, fontSize = 12.sp)
                }
                val to = parseAddresses(m.toList) + parseAddresses(m.ccList)
                Row(Modifier.clip(RoundedCornerShape(6.dp)).clickable { details = !details }, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "to " + to.joinToString(", ") { it.firstName }.ifBlank { "undisclosed recipients" },
                        color = c.text3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(if (details) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, "Details", tint = c.text3, modifier = Modifier.size(18.dp))
                }
            }
            Box {
                IconBtn(Icons.Rounded.MoreVert, "More", { moreMenu = true }, size = 36.dp)
                DropdownMenu(moreMenu, onDismissRequest = { moreMenu = false }, containerColor = c.surface) {
                    DropdownMenuItem(text = { Text("Reply") }, leadingIcon = { Icon(Icons.Rounded.Reply, null) }, onClick = { moreMenu = false; vm.compose(ComposeMode.REPLY, m) })
                    DropdownMenuItem(text = { Text("Reply all") }, leadingIcon = { Icon(Icons.Rounded.ReplyAll, null) }, onClick = { moreMenu = false; vm.compose(ComposeMode.REPLY_ALL, m) })
                    DropdownMenuItem(text = { Text("Forward") }, leadingIcon = { Icon(Icons.Rounded.Forward, null) }, onClick = { moreMenu = false; vm.compose(ComposeMode.FORWARD, m) })
                    DropdownMenuItem(text = { Text("Mark unread") }, leadingIcon = { Icon(Icons.Rounded.MarkEmailUnread, null) }, onClick = { moreMenu = false; vm.actOnMessage(m, MailAction.Read(false), folderId) })
                    DropdownMenuItem(text = { Text("Move to trash") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) }, onClick = { moreMenu = false; vm.actOnMessage(m, MailAction.Move(SystemFolder.TRASH), folderId) })
                    if (body != null && body.headers.keys.any { it.equals("List-Unsubscribe", true) }) {
                        DropdownMenuItem(text = { Text("Unsubscribe") }, leadingIcon = { Icon(Icons.Rounded.Unsubscribe, null) }, onClick = { moreMenu = false; vm.unsubscribe(m) })
                    }
                }
            }
        }

        if (details) Details(m, body)

        // Warnings
        val phishing = m.flags and MsgFlag.PHISHING_AUTO != 0L
        val dmarc = m.flags and MsgFlag.DMARC_FAIL != 0L
        if (phishing) Banner(Icons.Rounded.Warning, "This message looks like phishing. Don't click links or share passwords.", c.danger, c.danger.copy(alpha = 0.12f))
        else if (dmarc && folderId != SystemFolder.SENT) Banner(Icons.Rounded.Warning, "Proton couldn't confirm this really comes from ${m.fromAddress.substringAfter('@')}.", c.warnFg, c.warnBg)
        if (folderId == SystemFolder.SPAM) Banner(Icons.Rounded.Report, "In spam. Links and images are blocked until you move it to the inbox.", c.warnFg, c.warnBg, "Not spam") { vm.notSpam(m) }
        if (m.expiresAt > 0) Banner(Icons.Rounded.Timer, "This message deletes itself ${longTime(m.expiresAt)}.", c.text2, c.sunken)

        when {
            body != null -> {
                val allowRemote = (settings.remoteImages || m.id in remoteAllowed) && folderId != SystemFolder.SPAM
                if (body.hasRemoteContent && !allowRemote && folderId != SystemFolder.SPAM) {
                    Banner(Icons.Rounded.HideImage, "Remote images blocked so senders can't track you.", c.text2, c.sunken, "Load") { vm.allowRemote(m.id) }
                }
                if (body.headers.keys.any { it.equals("List-Unsubscribe", true) } && folderId != SystemFolder.SPAM) {
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 2.dp)) {
                        Text(
                            "Unsubscribe", color = c.text2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.borderStrong, RoundedCornerShape(50)).clickable { vm.unsubscribe(m) }.padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                }
                EmailBody(
                    html = body.html,
                    dark = c.isDark,
                    darken = settings.darkEmails,
                    allowRemote = allowRemote,
                    allowEmbedded = settings.embeddedImages && folderId != SystemFolder.SPAM,
                    loadInline = { cid -> vm.inlineImage(m, cid) },
                    loadRemote = { url -> vm.proxiedImage(m.accountId, url) },
                    onLink = { if (folderId != SystemFolder.SPAM) onLink(it) else vm.toast("Links are off in spam") },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                val files = body.attachments.filter { !it.inline || !body.hasInlineImages }
                if (files.isNotEmpty()) {
                    Text(
                        "${files.size} attachment${if (files.size > 1) "s" else ""} · ${formatSize(files.sumOf { it.size })}",
                        color = c.text3, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 8.dp),
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (a in files) {
                            AttachmentCard(
                                a,
                                onOpen = { scope.launch { vm.attachmentFile(m, a)?.let { openFile(ctx, it, a.mimeType, share = false) } } },
                                onShare = { scope.launch { vm.attachmentFile(m, a)?.let { openFile(ctx, it, a.mimeType, share = true) } } },
                            )
                        }
                    }
                }
            }
            errors[m.id] != null -> {
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text(errors[m.id]!!, color = c.danger, fontSize = 14.sp)
                    Text(
                        "Try again", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                        modifier = Modifier.padding(top = 8.dp).clip(RoundedCornerShape(10.dp)).background(c.btnBg).clickable { vm.loadBody(m.accountId, m.id, force = true) }.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
            else -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = c.text3, strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
            }
        }
    }

    lockSheet?.let { lock ->
        ModalBottomSheet(onDismissRequest = { lockSheet = null }, containerColor = c.surface) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(52.dp).clip(CircleShape).background(lockColor(lock, c).copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                        LockIcon(lock, 26.dp)
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(lock.text, color = c.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                if (lock.detail.isNotBlank()) Text(lock.detail, color = c.text2, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 14.dp))
                Spacer(Modifier.height(16.dp))
                LockLegend()
            }
        }
    }
}

@Composable
private fun LockLegend() {
    val c = L.colors
    val rows = listOf(
        LockInfo("proton", "plain", "Blue lock: end-to-end encrypted between Proton users"),
        LockInfo("proton", "check", "With a check: the sender's signature was verified"),
        LockInfo("pgp", "plain", "Green lock: PGP-encrypted from outside Proton"),
        LockInfo("zero", "plain", "Gray lock: came in unencrypted, stored encrypted (zero-access)"),
        LockInfo("proton", "warning", "Warning: the signature didn't match. Be careful."),
    )
    Column(Modifier.clip(RoundedCornerShape(14.dp)).background(c.sunken).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (r in rows) Row(verticalAlignment = Alignment.CenterVertically) {
            LockIcon(r, 15.dp)
            Spacer(Modifier.width(10.dp))
            Text(r.text, color = c.text2, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Details(m: MessageEntity, body: OpenMessage?) {
    val c = L.colors
    Column(
        Modifier.padding(horizontal = 20.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.sunken).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DetailRow("From", "${m.fromName} <${m.fromAddress}>")
        val to = parseAddresses(m.toList)
        if (to.isNotEmpty()) DetailRow("To", to.joinToString(", ") { if (it.name.isBlank()) it.address else "${it.name} <${it.address}>" })
        val cc = parseAddresses(m.ccList)
        if (cc.isNotEmpty()) DetailRow("Cc", cc.joinToString(", ") { it.address })
        val bcc = parseAddresses(m.bccList)
        if (bcc.isNotEmpty()) DetailRow("Bcc", bcc.joinToString(", ") { it.address })
        DetailRow("Date", longTime(m.time))
        if (body != null && body.lock.text.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Security", color = c.text3, fontSize = 13.sp, modifier = Modifier.width(64.dp))
                LockIcon(body.lock, 14.dp)
                Spacer(Modifier.width(6.dp))
                Text(body.lock.text, color = lockColor(body.lock, c), fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
        DetailRow("Size", formatSize(m.size))
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    val c = L.colors
    Row {
        Text(label, color = c.text3, fontSize = 13.sp, modifier = Modifier.width(64.dp))
        Text(value, color = c.text, fontSize = 13.sp)
    }
}

@Composable
private fun Banner(icon: ImageVector, text: String, fg: Color, bg: Color, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg).padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, color = fg, fontSize = 13.sp, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) {
            Text(
                action, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onAction).padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AttachmentCard(a: AttachmentInfo, onOpen: () -> Unit, onShare: () -> Unit) {
    val c = L.colors
    Row(
        Modifier
            .widthIn(min = 170.dp, max = 240.dp)
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, c.borderStrong, RoundedCornerShape(14.dp))
            .combinedClickable(onClick = onOpen, onLongClick = onShare)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(c.sunken), contentAlignment = Alignment.Center) {
            Icon(fileIcon(a.mimeType, a.name), null, tint = c.text2, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(a.name, color = c.text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(formatSize(a.size), color = c.text3, fontSize = 12.sp)
        }
        IconBtn(Icons.Rounded.Share, "Share", onShare, size = 32.dp)
    }
}

private fun openFile(ctx: android.content.Context, file: java.io.File, mime: String, share: Boolean) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    val intent = if (share) {
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), file.name)
    } else {
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        ctx.startActivity(
            Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), file.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
