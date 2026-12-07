package com.lamboorg.mail.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.mail.BuildConfig
import com.lamboorg.mail.data.AccountEntity
import com.lamboorg.mail.data.SwipeAction
import com.lamboorg.mail.data.ThemeMode
import com.lamboorg.mail.ui.MailViewModel
import com.lamboorg.mail.ui.Screen
import com.lamboorg.mail.ui.canDarkenEmails
import com.lamboorg.mail.ui.components.Card
import com.lamboorg.mail.ui.components.Chip
import com.lamboorg.mail.ui.components.Divider
import com.lamboorg.mail.ui.components.IconBtn
import com.lamboorg.mail.ui.components.LSwitch
import com.lamboorg.mail.ui.components.SectionTitle
import com.lamboorg.mail.ui.components.Segmented
import com.lamboorg.mail.ui.components.SettingRow
import com.lamboorg.mail.ui.theme.L

@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen(vm: MailViewModel) {
    val c = L.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var removing by remember { mutableStateOf<AccountEntity?>(null) }
    val pm = ctx.getSystemService(PowerManager::class.java)
    var unrestricted by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }

    Column(Modifier.fillMaxSize().background(c.page)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Rounded.ArrowBack, "Back", { vm.back() }, tint = c.text)
            Text("Settings", color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 6.dp))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding()) {
            SectionTitle("Accounts")
            Card {
                for ((i, a) in accounts.withIndex()) {
                    if (i > 0) Divider()
                    SettingRow(
                        a.email,
                        if (a.needsLogin) "Signed out. Tap to sign in again." else if (a.notify) "Notifications on" else "Notifications off",
                        onClick = if (a.needsLogin) ({ vm.push(Screen.AddAccount) }) else null,
                        leading = { AccountDot(a, 34) },
                    ) {
                        LSwitch(a.notify, { vm.setAccountNotify(a, it) })
                        IconBtn(Icons.Rounded.Delete, "Remove account", { removing = a }, size = 36.dp)
                    }
                }
                if (accounts.isNotEmpty()) Divider()
                SettingRow("Add account", null, onClick = { vm.push(Screen.AddAccount) }, leading = { Icon(Icons.Rounded.Add, null, tint = c.text) })
            }

            SectionTitle("New mail")
            Card {
                Column(Modifier.padding(16.dp)) {
                    Text("Check for new mail", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Works without Google: the phone wakes up briefly and asks Proton what's new. More often = faster notifications, a little more battery.",
                        color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
                    )
                    Segmented(
                        listOf(1 to "1 min", 2 to "2 min", 5 to "5 min", 15 to "15 min", 0 to "Off"),
                        s.pollMinutes,
                        { m -> vm.updateSettings { it.copy(pollMinutes = m) } },
                    )
                }
                Divider()
                if (!unrestricted) {
                    SettingRow(
                        "Allow running in the background",
                        "Without this, Android may hold back checks while the phone sleeps. Tap and choose Allow.",
                        onClick = {
                            runCatching {
                                ctx.startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                            }
                            unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName)
                        },
                        leading = { Icon(Icons.Rounded.BatteryAlert, null, tint = c.warnFg) },
                    )
                    Divider()
                }
                var check by remember { mutableStateOf(0) }
                androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { check++; onPauseOrDispose { } }
                val problems = remember(check, accounts) { vm.notificationProblems() }
                if (problems.isEmpty()) {
                    SettingRow("Notifications make sound and pop up", "All set", leading = { Icon(Icons.Rounded.Notifications, null, tint = c.ok) })
                } else {
                    for (p in problems) {
                        SettingRow(
                            p,
                            if (p.startsWith("Do Not Disturb")) "Allow Lamboorg Mail as an exception in Do Not Disturb, or turn it off" else "Tap to fix: turn on sound and Pop on screen",
                            onClick = {
                                ctx.startActivity(
                                    if (p.startsWith("Do Not Disturb")) Intent(AndroidSettings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)
                                    else Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, ctx.packageName),
                                )
                            },
                            leading = { Icon(Icons.Rounded.BatteryAlert, null, tint = c.warnFg) },
                        )
                        Divider()
                    }
                }
                Divider()
                SettingRow("Show message preview", "The first lines of the message in the notification") {
                    LSwitch(s.notificationPreview, { v -> vm.updateSettings { it.copy(notificationPreview = v) } })
                }
                Divider()
                SettingRow("Sound and vibration", "Per account, in Android's notification settings", onClick = {
                    ctx.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, ctx.packageName))
                }, leading = { Icon(Icons.Rounded.Notifications, null, tint = c.text2) })
                Divider()
                SettingRow("Send a test notification", null, onClick = { vm.testNotification() })
            }

            SectionTitle("Reading")
            Card {
                SettingRow("Group into conversations", "Replies stay together with the message they answer") {
                    LSwitch(s.conversations, { v -> vm.updateSettings { it.copy(conversations = v) } })
                }
                Divider()
                SettingRow("Preview lines", "Show the start of each message in the list") {
                    LSwitch(s.previews, { v -> vm.updateSettings { it.copy(previews = v) } })
                }
                Divider()
                SettingRow("Load remote images automatically", "Through Proton's proxy, which hides your IP and blocks trackers") {
                    LSwitch(s.remoteImages, { v -> vm.updateSettings { it.copy(remoteImages = v) } })
                }
                Divider()
                SettingRow("Show embedded images", "Pictures that are inside the message itself") {
                    LSwitch(s.embeddedImages, { v -> vm.updateSettings { it.copy(embeddedImages = v) } })
                }
                Divider()
                SettingRow(
                    "Dark e-mails in dark mode",
                    if (canDarkenEmails()) "Darkens bright newsletters to match the app" else "Not supported by this phone's WebView",
                ) {
                    LSwitch(s.darkEmails, { v -> vm.updateSettings { it.copy(darkEmails = v) } }, enabled = canDarkenEmails())
                }
                Divider()
                SettingRow("Ask before opening links", "Shows where a link really goes") {
                    LSwitch(s.confirmLinks, { v -> vm.updateSettings { it.copy(confirmLinks = v) } })
                }
            }

            SectionTitle("Swipe actions")
            Card {
                Column(Modifier.padding(16.dp)) {
                    Text("Swipe right", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    SwipePicker(s.swipeRight) { a -> vm.updateSettings { it.copy(swipeRight = a) } }
                    Spacer(Modifier.height(14.dp))
                    Text("Swipe left", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    SwipePicker(s.swipeLeft) { a -> vm.updateSettings { it.copy(swipeLeft = a) } }
                }
            }

            SectionTitle("Sending")
            Card {
                Column(Modifier.padding(16.dp)) {
                    Text("Undo send", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("How long you have to take a message back", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
                    Segmented(listOf(0 to "Off", 5 to "5 s", 10 to "10 s", 20 to "20 s"), s.undoSendSeconds, { v -> vm.updateSettings { it.copy(undoSendSeconds = v) } })
                }
            }

            SectionTitle("Writing assistant")
            Card {
                val st by vm.assistantState.collectAsStateWithLifecycle()
                when (val m = st) {
                    com.lamboorg.mail.assistant.ModelState.Ready -> SettingRow(
                        "Qwen3 1.7B on this phone",
                        "${com.lamboorg.mail.assistant.Assistant.MODEL_SIZE_LABEL} · offline · tap the sparkle in the composer",
                    ) { com.lamboorg.mail.ui.components.TextAction("Delete", { vm.deleteAssistant() }, color = c.danger) }
                    is com.lamboorg.mail.assistant.ModelState.Downloading -> SettingRow("Downloading…", "${(m.done * 100 / m.total.coerceAtLeast(1))}%")
                    com.lamboorg.mail.assistant.ModelState.Unsupported -> SettingRow("Not available", "Needs a 64-bit ARM phone")
                    else -> SettingRow("Not downloaded", "${com.lamboorg.mail.assistant.Assistant.MODEL_SIZE_LABEL}, one time. Works offline after that.", onClick = { vm.downloadAssistant() }) {
                        com.lamboorg.mail.ui.components.TextAction("Download", { vm.downloadAssistant() })
                    }
                }
            }

            SectionTitle("Appearance")
            Card {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Theme", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Segmented(ThemeMode.entries.map { it to it.label }, s.theme, { t -> vm.updateSettings { it.copy(theme = t) } })
                }
            }

            SectionTitle("About")
            Card {
                SettingRow("Lamboorg Mail ${BuildConfig.VERSION_NAME}", "Updates: Obtainium, GitHub releases tagged mail-v…")
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            containerColor = c.surface,
            title = { Text("Remove ${a.email}?", color = c.text) },
            text = { Text("Signs this phone out and deletes the mail stored on it. Nothing is deleted on Proton.", color = c.text2) },
            confirmButton = { TextButton(onClick = { removing = null; vm.removeAccount(a) }) { Text("Remove", color = c.danger, fontWeight = FontWeight.SemiBold) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel", color = c.text2) } },
        )
    }
}

@Composable
private fun SwipePicker(selected: SwipeAction, onPick: (SwipeAction) -> Unit) {
    Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (a in SwipeAction.entries) Chip(a.label, a == selected, { onPick(a) })
    }
}
