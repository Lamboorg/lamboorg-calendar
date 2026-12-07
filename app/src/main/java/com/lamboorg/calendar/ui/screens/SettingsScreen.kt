@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.lamboorg.calendar.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.calendar.BuildConfig
import com.lamboorg.calendar.data.ThemeMode
import com.lamboorg.calendar.data.VoiceEngine
import com.lamboorg.calendar.data.VoiceLang
import com.lamboorg.calendar.data.db.Source
import com.lamboorg.calendar.reminders.Notifications
import com.lamboorg.calendar.reminders.ReminderItem
import com.lamboorg.calendar.speech.VoskModels
import com.lamboorg.calendar.ui.AppViewModel
import com.lamboorg.calendar.ui.Fmt
import com.lamboorg.calendar.ui.SignInState
import com.lamboorg.calendar.ui.components.Card
import com.lamboorg.calendar.ui.components.ColorDot
import com.lamboorg.calendar.ui.components.Divider
import com.lamboorg.calendar.ui.components.LSwitch
import com.lamboorg.calendar.ui.components.OledButton
import com.lamboorg.calendar.ui.components.SectionTitle
import com.lamboorg.calendar.ui.components.Segmented
import com.lamboorg.calendar.ui.components.SettingRow
import com.lamboorg.calendar.ui.components.Chip
import com.lamboorg.calendar.ui.components.SoftButton
import com.lamboorg.calendar.ui.components.TextAction
import com.lamboorg.calendar.ui.theme.L
import com.lamboorg.calendar.update.UpdateState

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val c = L.colors
    val ctx = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val synced by vm.synced.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val signIn by vm.signIn.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val calendars by vm.calendars.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val models by vm.voiceModel.collectAsStateWithLifecycle()
    var refresh by remember { mutableIntStateOf(0) } // re-read permission states after returning
    var addLink by remember { mutableStateOf(false) }
    val phoneStatus by vm.g.phone.status.collectAsStateWithLifecycle()

    fun open(url: String) = runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { vm.toast("No browser found to open the Proton sign-in page") }

    val calendarPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) vm.updateSettings { it.copy(mirrorToPhone = true) } else vm.toast("Calendar permission is needed to show events in the phone calendar")
    }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 40.dp)) {
        Text("SETTINGS", fontFamily = com.lamboorg.calendar.ui.theme.Michroma, fontSize = 17.sp, letterSpacing = 1.sp, color = c.text, modifier = Modifier.padding(start = 4.dp, top = 8.dp))

        // ---- Proton
        SectionTitle("Proton account")
        Card {
            val s = session
            if (s == null) ProtonSignIn(vm, signIn)
            else {
                SettingRow(s.email ?: "Signed in", "Last sync: " + Fmt.ago(sync.lastSync) + (sync.error?.let { "\n$it" } ?: ""))
                Divider()
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SoftButton(if (sync.running) "Syncing…" else "Sync now", { vm.syncNow() }, icon = Icons.Rounded.Sync)
                    SoftButton("Sign out", { vm.signOut() }, color = c.danger)
                }
            }
        }

        if (calendars.isNotEmpty()) {
            SectionTitle("Calendars")
            Card {
                calendars.forEachIndexed { i, cal ->
                    if (i > 0) Divider()
                    SettingRow(
                        cal.name,
                        when {
                            cal.source == Source.LOCAL -> "On this phone only"
                            cal.source == Source.ICS -> "Calendar link · read-only"
                            cal.writable -> "Proton · end-to-end encrypted"
                            else -> "Proton · read-only"
                        },
                        leading = { ColorDot(Color(cal.color), 12.dp) },
                        trailing = {
                            if (cal.source == Source.ICS) TextAction("Remove", { vm.removeCalendarLink(cal.id) }, color = c.danger)
                            LSwitch(cal.visible, { vm.setCalendarVisible(cal.id, it) })
                        },
                    )
                }
                Divider()
                SettingRow(
                    "Add calendar link",
                    "Read-only, no sign-in. Works with Proton Calendar's share link or any iCal/ICS link.",
                    onClick = { addLink = true },
                )
            }
        }

        // ---- phone calendar
        SectionTitle("Phone calendar")
        Card {
            SettingRow(
                "Show events in the phone's calendar",
                "All visible calendars here (Proton, calendar links, on this phone) are copied into Android's calendar, so the phone's calendar app and widgets show them. Read-only there; reminders still come from Lamboorg." +
                    (if (settings.mirrorToPhone) phoneStatus?.let { "\n$it" }.orEmpty() else ""),
                trailing = {
                    LSwitch(settings.mirrorToPhone, { on ->
                        if (!on) vm.updateSettings { it.copy(mirrorToPhone = false) }
                        else if (vm.g.phone.hasPermission()) vm.updateSettings { it.copy(mirrorToPhone = true) }
                        else calendarPerm.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                    })
                },
            )
        }

        // ---- reminders
        SectionTitle("Reminders")
        Card {
            val notifOk = refresh.let { Notifications.canPost(ctx) }
            val exactOk = vm.g.reminders.exactAlarmsAllowed()
            SettingRow(
                "Notifications",
                if (notifOk) "Allowed. Reminders are scheduled on the phone itself, so they work without Google services." else "Blocked: reminders can't show",
                trailing = {
                    if (!notifOk) TextAction("Allow", {
                        if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else ctx.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, ctx.packageName))
                    })
                },
            )
            if (!exactOk && Build.VERSION.SDK_INT >= 31) {
                Divider()
                SettingRow("Exact alarms", "Off: reminders may be a few minutes late", trailing = {
                    TextAction("Fix", {
                        runCatching { ctx.startActivity(Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}"))) }
                    })
                })
            }
            if (!Notifications.canUseFullScreen(ctx)) {
                Divider()
                SettingRow("Full-screen alarms", "Off: Urgent reminders only show as a notification", trailing = {
                    TextAction("Allow", {
                        runCatching {
                            ctx.startActivity(Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT", Uri.parse("package:${ctx.packageName}")))
                        }
                    })
                })
            }
        }

        // ---- default reminders (shared with the PC)
        SectionTitle("Default reminders · synced")
        Card {
            val opts = listOf<Pair<Int?, String>>(null to "None", 0 to "At due time", 5 to "5 min", 10 to "10 min", 15 to "15 min", 30 to "30 min", 60 to "1 h", 1440 to "1 day")
            SettingRow("New tasks", "Every task with a due date gets this. Date-only tasks count from 9:00.")
            FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((m, label) in opts) Chip(label, synced.defaultTaskReminder == m, { vm.updateSynced { it.copy(defaultTaskReminder = m) } })
            }
            Divider()
            SettingRow("New events", "“Calendar's” uses the calendar's own default.")
            FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Calendar's", synced.defaultEventReminder == null, { vm.updateSynced { it.copy(defaultEventReminder = null) } })
                Chip("None", synced.defaultEventReminder?.isEmpty() == true, { vm.updateSynced { it.copy(defaultEventReminder = emptyList()) } })
                for ((m, label) in opts.drop(1)) {
                    val minutes = m ?: continue
                    val on = synced.defaultEventReminder?.contains(minutes) == true
                    Chip(if (minutes == 0) "At start" else label, on, {
                        vm.updateSynced { s ->
                            val cur = s.defaultEventReminder.orEmpty()
                            s.copy(defaultEventReminder = if (on) cur - minutes else (cur + minutes).sorted())
                        }
                    })
                }
            }
            Divider()
            SettingRow("Snooze length", "For urgent alarms (you can still pick 5 or 10 on the alarm)", trailing = {
                Segmented(listOf(5 to "5", 10 to "10", 15 to "15"), synced.snoozeMinutes, { v -> vm.updateSynced { it.copy(snoozeMinutes = v) } })
            })
            Divider()
            SettingRow("Try the urgent alarm", "Mark a task or event as Urgent and its reminder fills the screen until you swipe it", onClick = { vm.testUrgentAlarm() })
            Divider()
            SettingRow("Send a test notification", null, onClick = {
                Notifications.show(ctx, ReminderItem("test:${System.currentTimeMillis()}", System.currentTimeMillis(), ReminderItem.KIND_EVENT, "", "Lamboorg Calendar", "Reminders work."))
            })
        }

        // ---- voice
        SectionTitle("Voice input")
        Card {
            SettingRow("Language", "English or Japanese", trailing = {
                Segmented(listOf(VoiceLang.EN to "EN", VoiceLang.JA to "日本語"), settings.voiceLang, { v -> vm.updateSettings { it.copy(voiceLang = v) } })
            })
            Divider()
            val systemOk = vm.speech.systemAvailable()
            SettingRow(
                "Recognition",
                when {
                    !systemOk -> "No phone speech service. Uses offline recognition."
                    vm.g.prefs.systemSpeechBroken -> "Auto: offline recognition (phone speech failed)"
                    else -> "Auto: phone speech, offline as fallback"
                },
            )
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                Segmented(
                    listOf(VoiceEngine.AUTO to "Auto", VoiceEngine.SYSTEM to "Phone", VoiceEngine.OFFLINE to "Offline"),
                    settings.voiceEngine, { v -> vm.updateSettings { it.copy(voiceEngine = v) } },
                )
            }
            for (lang in VoiceLang.entries) {
                Divider()
                val info = VoskModels.models.getValue(lang)
                val p = models[lang]
                val installed = vm.voiceModelInstalled(lang)
                SettingRow(
                    "Offline model · ${if (lang == VoiceLang.EN) "English" else "Japanese"}",
                    when {
                        p != null -> "Downloading… ${(p * 100).toInt()}%"
                        installed -> "Installed"
                        else -> "${info.sizeMb} MB download"
                    },
                    trailing = {
                        when {
                            p != null -> {}
                            installed -> TextAction("Delete", { vm.deleteModel(lang) }, color = c.danger)
                            else -> TextAction("Download", { vm.downloadModel(lang) })
                        }
                    },
                )
                if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), color = c.accent, trackColor = c.btnBg)
            }
        }

        // ---- appearance
        SectionTitle("Appearance")
        Card {
            SettingRow("Theme", null, trailing = {
                Segmented(listOf(ThemeMode.SYSTEM to "Auto", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark"), settings.theme, { v -> vm.updateSettings { it.copy(theme = v) } })
            })
            Divider()
            SettingRow("Week starts on Monday", null, trailing = {
                LSwitch(settings.weekStartsMonday, { v -> vm.updateSettings { it.copy(weekStartsMonday = v) } })
            })
            Divider()
            SettingRow("Sound when a task is done", "A short ding when you tick something off", trailing = {
                LSwitch(settings.completionSound, { v -> vm.updateSettings { it.copy(completionSound = v) } })
            })
        }

        // ---- to-do sync (next)
        SectionTitle("To-do sync")
        TaskSyncCard(vm)

        // ---- updates
        SectionTitle("Updates")
        Card {
            SettingRow("Lamboorg Calendar ${BuildConfig.VERSION_NAME}", "Updates come from github.com/${BuildConfig.GITHUB_REPO}")
            Divider()
            SettingRow("Update automatically", "Checks twice a day on Wi-Fi and installs new versions", trailing = {
                LSwitch(settings.autoUpdate, { v -> vm.updateSettings { it.copy(autoUpdate = v) } })
            })
            Divider()
            val needPermission = {
                vm.toast("Allow Lamboorg to install updates, then tap Install again")
                vm.g.updater.openInstallPermissionSettings(ctx)
            }
            Column(Modifier.padding(16.dp)) {
                when (val u = update) {
                    UpdateState.Idle, UpdateState.UpToDate -> {
                        if (u == UpdateState.UpToDate) Text("You're up to date.", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
                        SoftButton("Check for updates", { vm.checkUpdate() }, icon = Icons.Rounded.Sync)
                    }
                    UpdateState.Checking -> Text("Checking…", color = c.text3)
                    is UpdateState.Available -> {
                        Text("Version ${u.release.version} is available", color = c.text, fontSize = 15.sp)
                        if (u.release.notes.isNotBlank()) Text(u.release.notes.take(400), color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                        Spacer(Modifier.height(10.dp))
                        OledButton("Download and install", { vm.downloadAndInstall(u.release, needPermission) }, icon = Icons.Rounded.Download)
                    }
                    is UpdateState.Downloading -> {
                        Text("Downloading ${u.release.version}… ${(u.progress * 100).toInt()}%", color = c.text2)
                        LinearProgressIndicator(progress = { u.progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = c.accent, trackColor = c.btnBg)
                    }
                    is UpdateState.ReadyToInstall -> {
                        Text("Version ${u.release.version} is downloaded", color = c.text)
                        Spacer(Modifier.height(10.dp))
                        OledButton("Install", { vm.installDownloaded(u.file, needPermission) }, icon = Icons.Rounded.Download)
                    }
                    UpdateState.Installing -> Text("Installing… Android may ask you to confirm.", color = c.text2)
                    is UpdateState.Failed -> {
                        Text(u.message, color = c.danger, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
                        SoftButton("Try again", { vm.checkUpdate() }, icon = Icons.Rounded.Sync)
                    }
                }
            }
        }

        // ---- advanced
        SectionTitle("Advanced")
        Card {
            SettingRow("Proton API", settings.apiBase)
            Divider()
            SettingRow("Open releases page", null, onClick = { open("https://github.com/${BuildConfig.GITHUB_REPO}/releases") })
        }
        Spacer(Modifier.height(24.dp))
    }

    if (addLink) AddCalendarLinkDialog(onAdd = { name, url -> vm.addCalendarLink(name, url); addLink = false }, onDismiss = { addLink = false })
}

@Composable
private fun AddCalendarLinkDialog(onAdd: (String, String) -> Unit, onDismiss: () -> Unit) {
    val c = L.colors
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.page,
        title = { Text("Add calendar link") },
        text = {
            Column {
                Text(
                    "Proton Calendar on the web: Settings → Calendars → your calendar → Share → Share with anyone, pick Full view, create the link and paste it here.",
                    color = c.text3, fontSize = 13.sp,
                )
                Text(
                    "Read-only: you still create events in Proton. Proton decrypts the calendar when the link is opened, so keep the link private.",
                    color = c.text3, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
                )
                com.lamboorg.calendar.ui.components.PlainField(name, { name = it }, "Name (e.g. Personal)")
                com.lamboorg.calendar.ui.components.PlainField(url, { url = it }, "https://calendar.proton.me/api/calendar/v1/url/…")
            }
        },
        confirmButton = { TextAction("Add", { if (url.isNotBlank()) onAdd(name, url) }) },
        dismissButton = { TextAction("Cancel", onDismiss) },
    )
}
