package com.lamboorg.calendar.ui

import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.calendar.R
import com.lamboorg.calendar.ui.components.Labeled
import com.lamboorg.calendar.ui.screens.CalendarScreen
import com.lamboorg.calendar.ui.screens.ProjectsScreen
import com.lamboorg.calendar.ui.screens.SettingsScreen
import com.lamboorg.calendar.ui.screens.TasksScreen
import com.lamboorg.calendar.ui.theme.BrandStyle
import com.lamboorg.calendar.ui.theme.L
import kotlinx.coroutines.flow.MutableStateFlow

sealed interface OpenRequest {
    data class Date(val date: java.time.LocalDate) : OpenRequest
    data object Tasks : OpenRequest
    data object Update : OpenRequest
}

enum class Tab(val label: String, val icon: ImageVector) {
    PROJECTS("Projects", Icons.Rounded.Dashboard),
    TASKS("To-do", Icons.Rounded.TaskAlt),
    CALENDAR("Calendar", Icons.Rounded.CalendarMonth),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

@Composable
fun Root(vm: AppViewModel, openRequest: MutableStateFlow<OpenRequest?>) {
    val c = L.colors
    // Projects is the home screen.
    var tab by rememberSaveable { mutableStateOf(Tab.PROJECTS) }
    val snackbar = remember { SnackbarHostState() }
    val request by openRequest.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val taskSync by vm.taskSyncState.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    var showStats by rememberSaveable { mutableStateOf(false) }
    val entries by vm.timeEntries.collectAsStateWithLifecycle()
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    val running = entries.firstOrNull { it.endUtc == null }

    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(request) {
        when (val r = request) {
            is OpenRequest.Date -> { tab = Tab.CALENDAR; vm.selectedDate.value = r.date; vm.visibleMonth.value = java.time.YearMonth.from(r.date) }
            OpenRequest.Tasks -> tab = Tab.TASKS
            OpenRequest.Update -> tab = Tab.SETTINGS
            null -> {}
        }
        openRequest.value = null
    }

    // Ask for notification permission once (Android 13+), reminders need it.
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && vm.g.prefs.getInt("askedNotif", 0) == 0) {
            vm.g.prefs.putInt("askedNotif", 1)
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Box(Modifier.fillMaxSize().background(c.page)) {
        Column(Modifier.fillMaxSize()) {
            // ---- top bar
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painterResource(R.drawable.ic_notification), null,
                    colorFilter = ColorFilter.tint(c.text),
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("LAMBOORG", style = BrandStyle, color = c.text)
                Spacer(Modifier.weight(1f))
                // Stats live up here, not in the bottom bar.
                Labeled("Stats") {
                    Box(Modifier.size(40.dp).clip(CircleShape).clickable { showStats = true }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Insights, "Stats", tint = c.text2, modifier = Modifier.size(21.dp))
                    }
                }
                SyncButton(sync.running || taskSync.running, session != null && sync.error != null, taskSync.error != null) { vm.syncNow() }
            }
            // The task you're working on, on every screen.
            if (running != null) {
                val now = com.lamboorg.calendar.ui.screens.rememberNow()
                val title = tasks.firstOrNull { it.uuid == running.taskUuid }?.title ?: "Task"
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
                        .background(c.ok.copy(alpha = 0.14f)).clickable { tab = Tab.TASKS }.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(c.ok))
                    Spacer(Modifier.width(10.dp))
                    Text(title, color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(com.lamboorg.calendar.ui.screens.clockDuration(now - running.startUtc), color = c.ok, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Box(Modifier.size(40.dp).clip(CircleShape).clickable { vm.stopTimer() }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Pause, "Stop timer", tint = c.ok, modifier = Modifier.size(20.dp))
                    }
                }
            }
            Box(Modifier.weight(1f)) {
                when (tab) {
                    Tab.PROJECTS -> ProjectsScreen(vm, snackbar, onOpenAll = { tab = Tab.TASKS })
                    Tab.CALENDAR -> CalendarScreen(vm)
                    Tab.TASKS -> TasksScreen(vm, snackbar)
                    Tab.SETTINGS -> SettingsScreen(vm)
                }
            }
            BottomNav(tab) { tab = it }
        }
        if (showStats) com.lamboorg.calendar.ui.screens.StatsScreen(vm, onBack = { showStats = false })
        // Messages show at the top, short (2 s, 3 s with Undo), and swipe away.
        SnackbarHost(snackbar, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 48.dp)) { data ->
            ShortSnackbar(data)
        }
    }
}

@Composable
private fun ShortSnackbar(data: SnackbarData) {
    val c = L.colors
    LaunchedEffect(data) {
        kotlinx.coroutines.delay(if (data.visuals.actionLabel != null) 3000 else 2000)
        data.dismiss()
    }
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        if (v != SwipeToDismissBoxValue.Settled) { data.dismiss(); true } else false
    })
    SwipeToDismissBox(state, backgroundContent = {}, modifier = Modifier.padding(horizontal = 12.dp)) {
        Snackbar(data, containerColor = c.tooltipBg, contentColor = c.tooltipFg, actionColor = c.tooltipFg, shape = RoundedCornerShape(12.dp))
    }
}

@Composable
private fun SyncButton(running: Boolean, calendarError: Boolean, todoError: Boolean, onClick: () -> Unit) {
    val error = calendarError || todoError
    val c = L.colors
    val angle = if (running) {
        val t = rememberInfiniteTransition(label = "sync")
        t.animateFloat(0f, -360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "spin").value
    } else 0f
    Labeled(if (todoError && !calendarError) "To-do sync problem: tap to retry" else if (error) "Sync problem: tap to retry" else if (running) "Syncing…" else "Sync with Proton") {
        Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Icon(
                if (error) Icons.Rounded.SyncProblem else Icons.Rounded.Sync, "Sync",
                tint = if (error) c.danger else c.text2,
                modifier = Modifier.size(21.dp).rotate(angle),
            )
        }
    }
}

@Composable
private fun BottomNav(selected: Tab, onSelect: (Tab) -> Unit) {
    val c = L.colors
    Column(Modifier.fillMaxWidth().background(c.chrome)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (t in Tab.entries) {
                val on = t == selected
                Labeled(t.label) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (on) c.navActiveBg else androidx.compose.ui.graphics.Color.Transparent)
                            .clickable { onSelect(t) }
                            .padding(horizontal = 22.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(t.icon, t.label, tint = if (on) c.navActiveFg else c.navFg, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
    }
}
