package com.lamboorg.mail.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.mail.core.MailAddress
import com.lamboorg.mail.ui.MailViewModel
import com.lamboorg.mail.ui.components.Avatar
import com.lamboorg.mail.ui.components.IconBtn
import com.lamboorg.mail.ui.theme.Inter
import com.lamboorg.mail.ui.theme.L
import kotlinx.coroutines.flow.flowOf
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.lamboorg.mail.contacts.PhoneContacts
import com.lamboorg.mail.graph
import com.lamboorg.mail.ui.components.LSwitch

@Composable
fun ContactsScreen(vm: MailViewModel) {
    val c = L.colors
    val account by vm.account.collectAsStateWithLifecycle()
    val contacts by remember(account?.id) { account?.let { vm.contacts(it.id) } ?: flowOf(emptyList()) }.collectAsState(emptyList())
    var q by rememberSaveable { mutableStateOf("") }
    val shown = remember(contacts, q) {
        val list = contacts.filter { it.contactId != null || it.timesUsed > 0 }
        if (q.isBlank()) list else list.filter { it.name.contains(q, true) || it.email.contains(q, true) }
    }
    Column(Modifier.fillMaxSize().background(c.page)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Rounded.ArrowBack, "Back", { vm.back() }, tint = c.text)
            Text("Contacts", color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 6.dp).weight(1f))
            IconBtn(Icons.Rounded.Refresh, "Sync contacts", { vm.syncContacts(); vm.toast("Syncing contacts…") }, tint = c.text)
        }
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().height(46.dp).clip(RoundedCornerShape(23.dp)).background(c.sunken).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, tint = c.text3, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                q, { q = it }, singleLine = true,
                textStyle = TextStyle(color = c.text, fontSize = 15.sp, fontFamily = Inter),
                cursorBrush = SolidColor(c.text),
                modifier = Modifier.weight(1f),
                decorationBox = { inner -> if (q.isEmpty()) Text("Search contacts", color = c.text3, fontSize = 15.sp); inner() },
            )
        }
        account?.takeIf { it.kind == com.lamboorg.mail.data.AccountKind.PROTON }?.let { acc -> PhoneSyncCard(vm, acc.email, acc.id) }
        Text(
            "${shown.size} contacts from Proton",
            color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(start = 20.dp, top = 6.dp, bottom = 4.dp),
        )
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 40.dp)) {
            items(shown, key = { it.key }) { ct ->
                Row(
                    Modifier.fillMaxWidth().clickable { vm.compose(to = listOf(MailAddress(ct.name, ct.email))) }.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(ct.name, ct.email, vm.images, size = 42.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(ct.name.ifBlank { ct.email }, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        if (ct.name.isNotBlank()) Text(ct.email, color = c.text3, fontSize = 13.sp)
                    }
                    Box(Modifier.clip(RoundedCornerShape(50)).background(c.btnBg).padding(8.dp)) {
                        Icon(Icons.Rounded.Edit, "Write", tint = c.text2, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneSyncCard(vm: MailViewModel, email: String, accountId: String) {
    val c = L.colors
    val ctx = LocalContext.current
    var on by remember(email) { mutableStateOf(PhoneContacts.isOn(ctx, email)) }
    val status = remember(on) { ctx.graph.prefs.getString("contactsSync_$accountId") }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) {
            PhoneContacts.enable(ctx, email)
            on = true
            vm.toast("Syncing contacts with your phone…")
        } else vm.toast("Contacts permission is needed for this")
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.sunken).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Sync, null, tint = c.text, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Sync with phone contacts", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Both ways: edits on the phone go back to Proton (encrypted).", color = c.text3, fontSize = 12.sp)
            }
            LSwitch(on, { v ->
                if (v) {
                    val granted = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
                        .all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
                    if (granted) { PhoneContacts.enable(ctx, email); on = true; vm.toast("Syncing contacts with your phone…") }
                    else perms.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
                } else {
                    PhoneContacts.disable(ctx, email)
                    on = false
                    vm.toast("Removed the synced copies from your phone")
                }
            })
        }
        if (on) {
            val parts = status?.split('|')
            val text = when {
                parts == null -> "Waiting for the first sync…"
                parts.getOrNull(1) == "ok" -> "Last synced ${com.lamboorg.mail.ui.components.shortTime((parts[0].toLongOrNull() ?: 0) / 1000)}"
                else -> "Last sync failed: ${parts.getOrNull(1)}"
            }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(text, color = c.text3, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(
                    "Sync now", color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { PhoneContacts.syncNow(email); vm.toast("Syncing…") }.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}
