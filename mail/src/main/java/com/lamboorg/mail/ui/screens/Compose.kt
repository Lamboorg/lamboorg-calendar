@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.lamboorg.mail.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AutoAwesome
import com.lamboorg.mail.assistant.AssistTask
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.mail.core.DraftState
import com.lamboorg.mail.core.HtmlCleaner
import com.lamboorg.mail.core.MailAddress
import com.lamboorg.mail.core.RecipientSecurity
import com.lamboorg.mail.data.ContactEntity
import com.lamboorg.mail.ui.MailViewModel
import com.lamboorg.mail.ui.components.Avatar
import com.lamboorg.mail.ui.components.IconBtn
import com.lamboorg.mail.ui.components.fileIcon
import com.lamboorg.mail.ui.components.formatSize
import com.lamboorg.mail.ui.theme.Inter
import com.lamboorg.mail.ui.theme.L
import java.util.Calendar

@Composable
fun ComposeScreen(vm: MailViewModel) {
    val c = L.colors
    val draft by vm.draft.collectAsStateWithLifecycle()
    val d = draft ?: return
    val fromOptions by vm.fromOptions.collectAsStateWithLifecycle()
    val security by vm.security.collectAsStateWithLifecycle()
    val uploading by vm.uploading.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val isProton = accounts.firstOrNull { it.id == d.accountId }?.kind != com.lamboorg.mail.data.AccountKind.IMAP
    var showCc by remember { mutableStateOf(d.cc.isNotEmpty() || d.bcc.isNotEmpty()) }
    var showQuote by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var scheduleSheet by remember { mutableStateOf(false) }
    var expirySheet by remember { mutableStateOf(false) }
    var assistSheet by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) vm.addAttachments(uris) }

    Column(Modifier.fillMaxSize().background(c.page).imePadding()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(Icons.Rounded.Close, "Close (keeps the draft)", { vm.back() }, tint = c.text)
            Text(
                when (d.action) { 0, 1 -> "Reply"; 2 -> "Forward"; else -> "New message" },
                color = c.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            IconBtn(Icons.Rounded.AutoAwesome, "Writing assistant", { assistSheet = true }, tint = c.text)
            IconBtn(Icons.Rounded.AttachFile, "Attach files", { picker.launch(arrayOf("*/*")) }, tint = c.text)
            Box {
                IconBtn(Icons.Rounded.MoreVert, "More", { menu = true }, tint = c.text)
                DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = c.surface) {
                    if (isProton) {
                        DropdownMenuItem(text = { Text("Schedule send") }, leadingIcon = { Icon(Icons.Rounded.Schedule, null) }, onClick = { menu = false; scheduleSheet = true })
                        DropdownMenuItem(text = { Text("Self-destruct") }, leadingIcon = { Icon(Icons.Rounded.Timer, null) }, onClick = { menu = false; expirySheet = true })
                    }
                    DropdownMenuItem(text = { Text("Discard draft", color = c.danger) }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = c.danger) }, onClick = { menu = false; vm.discardDraft() })
                }
            }
            SendButton(enabled = d.recipients.isNotEmpty() && uploading == 0, scheduled = d.scheduleAt > 0) { vm.send() }
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            // From
            if (fromOptions.size > 1) {
                var fromMenu by remember { mutableStateOf(false) }
                FieldRow("From") {
                    Box {
                        Row(
                            Modifier.clip(RoundedCornerShape(10.dp)).clickable { fromMenu = true }.padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(d.from?.email.orEmpty(), color = c.text, fontSize = 15.sp)
                            Icon(Icons.Rounded.ExpandMore, null, tint = c.text3, modifier = Modifier.size(18.dp))
                        }
                        DropdownMenu(fromMenu, onDismissRequest = { fromMenu = false }, containerColor = c.surface) {
                            for (a in fromOptions) DropdownMenuItem(
                                text = { Column { Text(a.email, color = c.text); if (a.displayName.isNotBlank()) Text(a.displayName, color = c.text3, fontSize = 12.sp) } },
                                onClick = { fromMenu = false; vm.updateDraft { it.copy(from = a) } },
                            )
                        }
                    }
                }
            } else if (d.from != null) {
                FieldRow("From") { Text(d.from.email, color = c.text2, fontSize = 15.sp, modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp)) }
            }
            RecipientField("To", d.to, security, vm, onAdd = { vm.addRecipient(0, it) }, onRemove = { vm.removeRecipient(0, it) }) {
                Icon(if (showCc) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, "Cc / Bcc", tint = c.text3, modifier = Modifier.size(32.dp).clip(CircleShape).clickable { showCc = !showCc }.padding(6.dp))
            }
            if (showCc) {
                RecipientField("Cc", d.cc, security, vm, onAdd = { vm.addRecipient(1, it) }, onRemove = { vm.removeRecipient(1, it) })
                RecipientField("Bcc", d.bcc, security, vm, onAdd = { vm.addRecipient(2, it) }, onRemove = { vm.removeRecipient(2, it) })
            }
            FieldRow("Subject") {
                BasicTextField(
                    value = d.subject,
                    onValueChange = { s -> vm.updateDraft { it.copy(subject = s) } },
                    singleLine = true,
                    textStyle = TextStyle(color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = Inter),
                    cursorBrush = SolidColor(c.text),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 4.dp),
                )
            }
            SecuritySummary(d, security)
            if (d.scheduleAt > 0 || d.expiresInSeconds > 0) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (d.scheduleAt > 0) OptionChip(Icons.Rounded.Schedule, "Sends ${MailViewModel.formatWhen(d.scheduleAt)}") { vm.updateDraft { it.copy(scheduleAt = 0) } }
                    if (d.expiresInSeconds > 0) OptionChip(Icons.Rounded.Timer, "Deletes after ${expiryLabel(d.expiresInSeconds)}") { vm.updateDraft { it.copy(expiresInSeconds = 0) } }
                }
            }
            if (d.attachments.isNotEmpty() || uploading > 0) {
                FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (a in d.attachments) {
                        Row(
                            Modifier.widthIn(max = 260.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, c.borderStrong, RoundedCornerShape(12.dp)).padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(fileIcon(a.mimeType, a.name), null, tint = c.text2, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f, fill = false)) {
                                Text(a.name, color = c.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(formatSize(a.size), color = c.text3, fontSize = 11.sp)
                            }
                            IconBtn(Icons.Rounded.Close, "Remove", { vm.removeAttachment(a) }, size = 30.dp)
                        }
                    }
                    if (uploading > 0) {
                        Row(Modifier.clip(RoundedCornerShape(12.dp)).background(c.sunken).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = c.text2, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Encrypting & uploading…", color = c.text2, fontSize = 13.sp)
                        }
                    }
                }
            }
            BasicTextField(
                value = d.text,
                onValueChange = { s -> vm.updateDraft { it.copy(text = s) } },
                textStyle = TextStyle(color = c.text, fontSize = 16.sp, lineHeight = 24.sp, fontFamily = Inter),
                cursorBrush = SolidColor(c.text),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp).padding(horizontal = 20.dp, vertical = 14.dp),
                decorationBox = { inner ->
                    if (d.text.isEmpty()) Text("Write your message…", color = c.text3, fontSize = 16.sp)
                    inner()
                },
            )
            if (d.signatureHtml.isNotBlank()) {
                Text(
                    HtmlCleaner.toText(d.signatureHtml), color = c.text3, fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            if (d.quoteHtml.isNotBlank()) {
                Text(
                    if (showQuote) "Hide quoted text" else "•••  Show quoted text",
                    color = c.text2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(10.dp)).background(c.sunken).clickable { showQuote = !showQuote }.padding(horizontal = 12.dp, vertical = 6.dp),
                )
                if (showQuote) {
                    val quoted = remember(d.quoteHtml) { HtmlCleaner.toText(d.quoteHtml) }
                    Text(quoted, color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                }
            }
            Spacer(Modifier.height(60.dp))
        }
    }

    if (assistSheet) AssistantSheet(vm, isReply = d.quoteHtml.isNotBlank() && d.action in 0..1, hasDraft = d.text.isNotBlank()) { assistSheet = false }
    if (scheduleSheet) {
        ScheduleSheet(onPick = { t -> scheduleSheet = false; vm.updateDraft { it.copy(scheduleAt = t) } }, onDismiss = { scheduleSheet = false })
    }
    if (expirySheet) {
        ModalBottomSheet(onDismissRequest = { expirySheet = false }, containerColor = c.surface) {
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                Text("Self-destruct after…", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 4.dp))
                Text("The message is deleted from everyone's mailbox after this time.", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
                for (s in listOf(3600L, 86_400L, 3 * 86_400L, 7 * 86_400L, 28 * 86_400L)) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { expirySheet = false; vm.updateDraft { it.copy(expiresInSeconds = s) } }.padding(horizontal = 10.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Timer, null, tint = c.text2, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(14.dp))
                        Text(expiryLabel(s), color = c.text, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}

private fun expiryLabel(s: Long): String = when {
    s < 86_400 -> "${s / 3600} hour${if (s / 3600 > 1) "s" else ""}"
    s % (7 * 86_400) == 0L -> "${s / (7 * 86_400)} week${if (s / (7 * 86_400) > 1) "s" else ""}"
    else -> "${s / 86_400} day${if (s / 86_400 > 1) "s" else ""}"
}

@Composable
private fun SendButton(enabled: Boolean, scheduled: Boolean, onClick: () -> Unit) {
    val c = L.colors
    Row(
        Modifier
            .padding(start = 4.dp, end = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) c.accent else c.btnBg)
            .background(Brush.verticalGradient(0f to Color.White.copy(alpha = if (c.isDark) 0.3f else 0.14f), 0.5f to Color.Transparent))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (scheduled) Icons.Rounded.Schedule else Icons.Rounded.Send, null, tint = if (enabled) c.onAccent else c.text3, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (scheduled) "Schedule" else "Send", color = if (enabled) c.onAccent else c.text3, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
private fun FieldRow(label: String, content: @Composable () -> Unit) {
    val c = L.colors
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = c.text3, fontSize = 14.sp, modifier = Modifier.width(62.dp))
            Box(Modifier.weight(1f)) { content() }
        }
        Box(Modifier.fillMaxWidth().padding(start = 20.dp).height(1.dp).background(c.border))
    }
}

@Composable
private fun RecipientField(
    label: String,
    list: List<MailAddress>,
    security: Map<String, RecipientSecurity>,
    vm: MailViewModel,
    onAdd: (MailAddress) -> Unit,
    onRemove: (MailAddress) -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = L.colors
    var input by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<ContactEntity>>(emptyList()) }
    LaunchedEffect(input) {
        suggestions = if (input.length >= 1) vm.suggest(input).filter { s -> list.none { it.address.equals(s.email, true) } } else emptyList()
    }
    fun commit(raw: String) {
        val t = raw.trim().trim(',', ';')
        if (t.isEmpty()) return
        val m = Regex("^(.*)<([^>]+)>$").find(t)
        val a = if (m != null) MailAddress(m.groupValues[1].trim().trim('"'), m.groupValues[2].trim()) else MailAddress("", t)
        onAdd(a)
        input = ""
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = c.text3, fontSize = 14.sp, modifier = Modifier.width(62.dp))
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (a in list) RecipientChip(a, security[a.address.lowercase()]) { onRemove(a) }
                BasicTextField(
                    value = input,
                    onValueChange = { v ->
                        if (v.endsWith(",") || v.endsWith(";") || (v.endsWith(" ") && v.trim().contains('@') && !v.contains('<'))) commit(v) else input = v
                    },
                    singleLine = true,
                    textStyle = TextStyle(color = c.text, fontSize = 15.sp, fontFamily = Inter),
                    cursorBrush = SolidColor(c.text),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { commit(input) }, onDone = { commit(input) }),
                    modifier = Modifier.widthIn(min = 120.dp).padding(vertical = 8.dp, horizontal = 4.dp),
                )
            }
            trailing?.invoke()
        }
        if (suggestions.isNotEmpty() && input.isNotEmpty()) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(14.dp)),
            ) {
                for (s in suggestions.take(5)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { onAdd(MailAddress(s.name, s.email)); input = "" }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(s.name, s.email, vm.images, size = 32.dp)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(s.name.ifBlank { s.email }, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            if (s.name.isNotBlank()) Text(s.email, color = c.text3, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(start = 20.dp).height(1.dp).background(c.border))
    }
}

@Composable
private fun RecipientChip(a: MailAddress, sec: RecipientSecurity?, onRemove: () -> Unit) {
    val c = L.colors
    val bad = sec?.error != null
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (bad) c.danger.copy(alpha = 0.12f) else c.sunken)
            .clickable(onClick = onRemove)
            .padding(start = 8.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            bad -> Icon(Icons.Rounded.Warning, sec?.error, tint = c.danger, modifier = Modifier.size(14.dp))
            sec?.endToEnd == true -> Icon(Icons.Rounded.Lock, "End-to-end encrypted", tint = c.lockProton, modifier = Modifier.size(14.dp))
            sec != null -> Icon(Icons.Rounded.LockOpen, "Not end-to-end encrypted", tint = c.text3, modifier = Modifier.size(14.dp))
            else -> CircularProgressIndicator(Modifier.size(12.dp), color = c.text3, strokeWidth = 1.5.dp)
        }
        Spacer(Modifier.width(5.dp))
        Text(a.name.ifBlank { a.address }, color = if (bad) c.danger else c.text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun SecuritySummary(d: DraftState, security: Map<String, RecipientSecurity>) {
    val c = L.colors
    val all = d.recipients
    if (all.isEmpty()) return
    val known = all.mapNotNull { security[it.address.lowercase()] }
    if (known.size < all.size) return
    val e2e = known.count { it.endToEnd }
    val (icon, color, text) = when {
        known.any { it.error != null } -> Triple(Icons.Rounded.Warning, c.danger, known.first { it.error != null }.let { "${it.address}: ${it.error}" })
        e2e == all.size -> Triple(Icons.Rounded.Lock, c.lockProton, "End-to-end encrypted. Only the recipients can read it.")
        e2e == 0 -> Triple(Icons.Rounded.LockOpen, c.text3, "Not end-to-end encrypted: they aren't on Proton. Your copy stays encrypted.")
        else -> Triple(Icons.Rounded.Lock, c.text2, "End-to-end encrypted for $e2e of ${all.size}. The others get it the normal way.")
    }
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.10f)).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun OptionChip(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClear: () -> Unit) {
    val c = L.colors
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(c.sunken).clickable(onClick = onClear).padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = c.text2, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, color = c.text2, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.width(4.dp))
        Icon(Icons.Rounded.Close, "Remove", tint = c.text3, modifier = Modifier.size(14.dp))
    }
}

@Composable
private fun ScheduleSheet(onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val c = L.colors
    fun at(days: Int, hour: Int, weekday: Int? = null): Long {
        val cal = Calendar.getInstance()
        if (weekday != null) { do { cal.add(Calendar.DAY_OF_YEAR, 1) } while (cal.get(Calendar.DAY_OF_WEEK) != weekday) } else cal.add(Calendar.DAY_OF_YEAR, days)
        cal.set(Calendar.HOUR_OF_DAY, hour); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0)
        return cal.timeInMillis / 1000
    }
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val options = buildList {
        if (hour < 17) add("This evening" to at(0, 18))
        add("Tomorrow morning" to at(1, 8))
        add("Tomorrow afternoon" to at(1, 13))
        add("Monday morning" to at(0, 8, Calendar.MONDAY))
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("Send later", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
            for ((label, t) in options) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(t) }.padding(horizontal = 10.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Schedule, null, tint = c.text2, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(label, color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text(MailViewModel.formatWhen(t), color = c.text3, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun AssistantSheet(vm: MailViewModel, isReply: Boolean, hasDraft: Boolean, onDismiss: () -> Unit) {
    val c = L.colors
    val state by vm.assistantState.collectAsStateWithLifecycle()
    val text by vm.assistText.collectAsStateWithLifecycle()
    val busy by vm.assistBusy.collectAsStateWithLifecycle()
    var instruction by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = { vm.stopAssist(); onDismiss() }, containerColor = c.surface) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(listOf(Color(0xFF7B5CFF), Color(0xFF2F6FED)))),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(20.dp)) }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Writing assistant", color = c.text, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("Runs on your phone. Nothing leaves it.", color = c.text3, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(16.dp))
            when (val st = state) {
                com.lamboorg.mail.assistant.ModelState.Unsupported -> Text("The assistant needs a 64-bit ARM phone.", color = c.text2)
                com.lamboorg.mail.assistant.ModelState.Missing, is com.lamboorg.mail.assistant.ModelState.Failed -> {
                    Text(
                        "It writes and rewrites in Italian, German, English, Japanese and many more languages. It needs a one-time download of ${com.lamboorg.mail.assistant.Assistant.MODEL_SIZE_LABEL} (Qwen3, an open model). Use Wi-Fi.",
                        color = c.text2, fontSize = 14.sp, lineHeight = 20.sp,
                    )
                    if (st is com.lamboorg.mail.assistant.ModelState.Failed) Text(st.message, color = c.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    Spacer(Modifier.height(14.dp))
                    com.lamboorg.mail.ui.components.OledButton("Download the assistant", { vm.downloadAssistant() }, modifier = Modifier.fillMaxWidth())
                }
                is com.lamboorg.mail.assistant.ModelState.Downloading -> {
                    val frac = if (st.total > 0) st.done.toFloat() / st.total else 0f
                    Text("Downloading… ${formatSize(st.done)} of ${formatSize(st.total)}", color = c.text2, fontSize = 14.sp)
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { frac }, color = c.accent, trackColor = c.sunken,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).height(6.dp).clip(RoundedCornerShape(3.dp)),
                    )
                    Text("You can close this; it keeps going while the app is open.", color = c.text3, fontSize = 12.sp)
                    com.lamboorg.mail.ui.components.TextAction("Cancel", { vm.cancelAssistantDownload() }, color = c.text2)
                }
                com.lamboorg.mail.assistant.ModelState.Ready -> {
                    BasicTextField(
                        value = instruction,
                        onValueChange = { instruction = it },
                        textStyle = TextStyle(color = c.text, fontSize = 15.sp, fontFamily = Inter),
                        cursorBrush = SolidColor(c.text),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.sunken).padding(14.dp).heightIn(min = 44.dp),
                        decorationBox = { inner ->
                            if (instruction.isEmpty()) Text(if (isReply) "What should the reply say? (any language)" else "What should it write? (any language)", color = c.text3, fontSize = 15.sp)
                            inner()
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isReply) AssistChip("Write the reply", primary = true, enabled = !busy) { vm.assist(AssistTask.REPLY, instruction, null) }
                        if (instruction.isNotBlank()) AssistChip("Write it", primary = !isReply, enabled = !busy) { vm.assist(AssistTask.CUSTOM, instruction, null) }
                        if (hasDraft) {
                            AssistChip("Improve", enabled = !busy) { vm.assist(AssistTask.IMPROVE, instruction, null) }
                            AssistChip("Shorter", enabled = !busy) { vm.assist(AssistTask.SHORTER, instruction, null) }
                            AssistChip("More formal", enabled = !busy) { vm.assist(AssistTask.FORMAL, instruction, null) }
                            AssistChip("Friendlier", enabled = !busy) { vm.assist(AssistTask.FRIENDLY, instruction, null) }
                            AssistChip("Fix spelling", enabled = !busy) { vm.assist(AssistTask.FIX, instruction, null) }
                        }
                    }
                    if (hasDraft) {
                        Text("Translate to", color = c.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((label, lang) in listOf("English" to "English", "Italiano" to "Italian", "Deutsch" to "German", "日本語" to "Japanese (polite, natural)")) {
                                AssistChip(label, enabled = !busy) { vm.assist(AssistTask.TRANSLATE, instruction, lang) }
                            }
                        }
                    }
                    if (busy || text.isNotBlank()) {
                        Column(
                            Modifier.padding(top = 16.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, c.borderStrong, RoundedCornerShape(14.dp)).padding(14.dp),
                        ) {
                            if (text.isBlank() && busy) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(Modifier.size(16.dp), color = c.text2, strokeWidth = 2.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Text("Thinking…", color = c.text2, fontSize = 14.sp)
                                }
                            } else {
                                Text(text, color = c.text, fontSize = 15.sp, lineHeight = 22.sp)
                            }
                        }
                        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (busy) {
                                com.lamboorg.mail.ui.components.SoftButton("Stop", { vm.stopAssist() })
                            } else {
                                com.lamboorg.mail.ui.components.OledButton("Use it", { vm.useAssist(replace = true); onDismiss() })
                                if (hasDraft) com.lamboorg.mail.ui.components.SoftButton("Add below", { vm.useAssist(replace = false); onDismiss() })
                                com.lamboorg.mail.ui.components.SoftButton("Discard", { vm.clearAssist() })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistChip(label: String, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = L.colors
    Text(
        label,
        color = if (primary) c.onAccent else c.text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (primary) c.accent else c.btnBg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}
