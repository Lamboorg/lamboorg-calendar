@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.lamboorg.calendar.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.produceState
import kotlin.math.roundToInt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.calendar.data.VoiceLang
import com.lamboorg.calendar.data.db.TaskEntity
import com.lamboorg.calendar.speech.Listening
import com.lamboorg.calendar.speech.TaskParser
import com.lamboorg.calendar.speech.VoskModels
import com.lamboorg.calendar.ui.AppViewModel
import com.lamboorg.calendar.ui.Fmt
import com.lamboorg.calendar.ui.components.Chip
import com.lamboorg.calendar.ui.components.OledButton
import com.lamboorg.calendar.ui.components.PlainField
import com.lamboorg.calendar.ui.components.SoftButton
import com.lamboorg.calendar.ui.components.TextAction
import com.lamboorg.calendar.ui.theme.L
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

@Composable
fun TasksScreen(vm: AppViewModel, snackbar: SnackbarHostState, taskScope: TaskScope = TaskScope.All, onBack: (() -> Unit)? = null) {
    val c = L.colors
    val allTasks by vm.tasks.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()
    val projectMap = projects.associateBy { it.uuid }
    val tasks = when (taskScope) {
        TaskScope.All -> allTasks
        TaskScope.Inbox -> allTasks.filter { it.projectId == null || it.projectId !in projectMap }
        is TaskScope.Project -> allTasks.filter { it.projectId == taskScope.id }
    }
    val newTaskProject = (taskScope as? TaskScope.Project)?.id
    val label: (TaskEntity) -> Pair<String, Int>? = { t ->
        if (taskScope == TaskScope.All) t.projectId?.let { projectMap[it] }?.let { it.name to it.color } else null
    }
    val listening by vm.listening.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val entries by vm.timeEntries.collectAsStateWithLifecycle()
    val runningEntry = entries.firstOrNull { it.endUtc == null }
    val spentByTask = remember(entries) {
        entries.filter { it.endUtc != null }.groupBy { it.taskUuid }.mapValues { (_, l) -> l.sumOf { it.endUtc!! - it.startUtc } }
    }
    val timer: (TaskEntity) -> TimerInfo = { t ->
        TimerInfo(running = runningEntry?.takeIf { it.taskUuid == t.uuid }?.startUtc, spent = spentByTask[t.uuid] ?: 0L)
    }
    val onTimer: (TaskEntity) -> Unit = { t -> if (runningEntry?.taskUuid == t.uuid) vm.stopTimer() else vm.startTimer(t.uuid) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var editing by remember { mutableStateOf<TaskEntity?>(null) }
    var creating by remember { mutableStateOf(false) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    var askModel by remember { mutableStateOf<VoiceLang?>(null) }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) vm.toast("Microphone permission is needed for voice input") else vm.toast("Hold the button and talk")
    }

    // Final transcript -> task.
    LaunchedEffect(listening) {
        when (val l = listening) {
            is Listening.Done -> {
                vm.speech.reset()
                scope.launch {
                    val parsed = TaskParser.parse(l.text)
                    if (parsed.title.isBlank()) { vm.toast("Couldn't find a task in “${l.text}”"); return@launch }
                    val t = vm.addParsedNow(parsed, newTaskProject)
                    val whenText = t.dueUtc?.let { " · " + Fmt.relative(it, t.dueHasTime) }.orEmpty()
                    val r = snackbar.showSnackbar("Added “${t.title}”$whenText", actionLabel = "Undo", duration = SnackbarDuration.Short)
                    if (r == SnackbarResult.ActionPerformed) vm.deleteTask(t.uuid)
                }
            }
            is Listening.Error -> { vm.toast(l.message); vm.speech.reset() }
            is Listening.NeedsModel -> { askModel = l.lang; vm.speech.reset() }
            else -> {}
        }
    }

    val now = System.currentTimeMillis()
    val startOfToday = LocalDate.now().atStartOfDay(Fmt.zone).toInstant().toEpochMilli()
    val endOfToday = startOfToday + 86_400_000L
    val open = tasks.filter { !it.done }
    val overdue = open.filter { t -> t.dueUtc != null && (if (t.dueHasTime) t.dueUtc < now else t.dueUtc < startOfToday) }
    val today = open.filter { t -> t !in overdue && t.dueUtc != null && t.dueUtc < endOfToday }
    val upcoming = open.filter { t -> t.dueUtc != null && t.dueUtc >= endOfToday }
    val someday = open.filter { it.dueUtc == null }
    val done = tasks.filter { it.done }.sortedByDescending { it.doneAt ?: it.doneChangedAt }

    fun delete(t: TaskEntity) {
        vm.deleteTask(t.uuid)
        scope.launch {
            if (snackbar.showSnackbar("Deleted “${t.title}”", actionLabel = "Undo") == SnackbarResult.ActionPerformed) vm.restoreTask(t.uuid)
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 120.dp)) {
            item {
                val title = when (taskScope) {
                    TaskScope.All -> "TO-DO"
                    TaskScope.Inbox -> "INBOX"
                    is TaskScope.Project -> projectMap[taskScope.id]?.name?.uppercase() ?: "PROJECT"
                }
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (onBack != null) com.lamboorg.calendar.ui.components.IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
                    Text(title, fontFamily = com.lamboorg.calendar.ui.theme.Michroma, fontSize = 17.sp, letterSpacing = 1.sp, color = c.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${open.size} open", color = c.text3, fontSize = 13.sp)
                }
                if (taskScope != TaskScope.All && tasks.isNotEmpty()) {
                    val color = (taskScope as? TaskScope.Project)?.let { projectMap[it.id]?.color }?.let { Color(it) } ?: c.accent
                    ProgressLine(done.size, tasks.size, color, Modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp))
                }
            }
            if (open.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("All clear", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("Hold the red button and say something like\n“call mom tomorrow at 5pm” or “明日の15時に歯医者”", color = c.text3, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
            section("Overdue", overdue, c.danger, label, { editing = it }, { t, d -> vm.setDone(t.uuid, d) }, ::delete, timer, onTimer)
            section("Today", today, c.text2, label, { editing = it }, { t, d -> vm.setDone(t.uuid, d) }, ::delete, timer, onTimer)
            section("Upcoming", upcoming, c.text2, label, { editing = it }, { t, d -> vm.setDone(t.uuid, d) }, ::delete, timer, onTimer)
            section("Someday", someday, c.text2, label, { editing = it }, { t, d -> vm.setDone(t.uuid, d) }, ::delete, timer, onTimer)
            if (done.isNotEmpty()) {
                item(key = "done-header") {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 18.dp).clip(RoundedCornerShape(8.dp)).clickable { showDone = !showDone }.padding(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("DONE · ${done.size}", color = c.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
                        Icon(if (showDone) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = c.text3)
                    }
                }
                if (showDone) items(done.take(100), key = { it.uuid }) { t -> TaskRow(t, label(t), { editing = t }, { d -> vm.setDone(t.uuid, d) }, { delete(t) }, timer(t), {}) }
            }
        }

        // ---- listening overlay
        AnimatedVisibility(
            visible = listening is Listening.Active,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp, start = 20.dp, end = 20.dp),
        ) {
            val partial = (listening as? Listening.Active)?.partial.orEmpty()
            val engine = (listening as? Listening.Active)?.engine.orEmpty()
            val pulse = rememberInfiniteTransition(label = "pulse").animateFloat(0.7f, 1.15f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "p").value
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.tooltipBg).padding(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).scale(pulse).clip(CircleShape).background(c.red))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Listening · ${settings.voiceLang.label}" + if (engine == "offline") " · offline" else "",
                        color = c.tooltipFg.copy(alpha = 0.7f), fontSize = 13.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(partial.ifBlank { "Say the task, the day and the time…" }, color = c.tooltipFg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Text("Release to add", color = c.tooltipFg.copy(alpha = 0.5f), fontSize = 12.sp)
            }
        }

        // ---- red add button (tap = type, hold = talk)
        val onHoldStart = rememberUpdatedState {
            when {
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> {
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO); false
                }
                vm.needsModel() -> { askModel = settings.voiceLang; false }
                else -> {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.startListening(); true
                }
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                settings.voiceLang.label,
                color = c.btnFg, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.btnBg)
                    .clickable { vm.updateSettings { it.copy(voiceLang = if (it.voiceLang == VoiceLang.EN) VoiceLang.JA else VoiceLang.EN) } }
                    .padding(horizontal = 14.dp, vertical = 17.dp),
            )
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier
                    .weight(1f)
                    .height(56.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(c.red)
                    .background(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.22f), 0.5f to Color.Transparent))
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = {
                                var started = false
                                val job = scope.launch {
                                    delay(220)
                                    started = onHoldStart.value()
                                }
                                val released = tryAwaitRelease()
                                val wasHold = job.isCompleted
                                job.cancel()
                                if (started) {
                                    if (released) vm.stopListening() else vm.cancelListening()
                                } else if (released && !wasHold) {
                                    creating = true
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Mic, null, tint = c.onRed)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (listening is Listening.Active) "Listening…" else "Add task",
                        color = c.onRed, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                    )
                }
            }
        }
    }

    askModel?.let { lang ->
        val info = VoskModels.models.getValue(lang)
        val progress by vm.voiceModel.collectAsStateWithLifecycle()
        val p = progress[lang]
        AlertDialog(
            onDismissRequest = { askModel = null },
            containerColor = c.page,
            title = { Text("Offline voice (${lang.label})") },
            text = {
                Text(
                    if (p != null) "Downloading… ${(p * 100).toInt()}%"
                    else "This phone has no speech service, so voice input runs fully offline with Vosk. " +
                        "That needs a one-time ${info.sizeMb} MB download for ${if (lang == VoiceLang.EN) "English" else "Japanese"}.",
                )
            },
            confirmButton = {
                if (p == null) TextAction("Download", { vm.downloadModel(lang) })
                else TextAction("Hide", { askModel = null })
            },
            dismissButton = { TextAction("Cancel", { askModel = null }) },
        )
        if (vm.voiceModelInstalled(lang) && p == null) askModel = null
    }

    if (creating) TaskEditor(vm, null, onDismiss = { creating = false }, defaultProject = newTaskProject)
    editing?.let { t -> TaskEditor(vm, t, onDismiss = { editing = null }) }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(
    title: String,
    list: List<TaskEntity>,
    color: Color,
    label: (TaskEntity) -> Pair<String, Int>?,
    onEdit: (TaskEntity) -> Unit,
    onDone: (TaskEntity, Boolean) -> Unit,
    onDelete: (TaskEntity) -> Unit,
    timer: (TaskEntity) -> TimerInfo,
    onTimer: (TaskEntity) -> Unit,
) {
    if (list.isEmpty()) return
    item(key = "h-$title") {
        Text(title.uppercase(), color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp))
    }
    items(list, key = { it.uuid }) { t -> TaskRow(t, label(t), { onEdit(t) }, { d -> onDone(t, d) }, { onDelete(t) }, timer(t), { onTimer(t) }) }
}

/** running = start of the live timer on this task, spent = finished time on it. */
data class TimerInfo(val running: Long?, val spent: Long)

/** Current time, ticking every [ms] while shown. */
@Composable
fun rememberNow(ms: Long = 1000): Long {
    val now by produceState(System.currentTimeMillis(), ms) {
        while (true) {
            delay(ms)
            value = System.currentTimeMillis()
        }
    }
    return now
}

fun clockDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun humanDuration(ms: Long): String {
    val min = (ms / 60_000.0).roundToInt()
    return when {
        min < 1 -> "< 1 min"
        min < 60 -> "$min min"
        else -> "${min / 60} h %02d min".format(min % 60)
    }
}

@Composable
private fun TaskRow(t: TaskEntity, project: Pair<String, Int>?, onClick: () -> Unit, onDone: (Boolean) -> Unit, onDelete: () -> Unit, timer: TimerInfo, onTimer: () -> Unit) {
    val c = L.colors
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        if (v != SwipeToDismissBoxValue.Settled) { onDelete(); true } else false
    })
    SwipeToDismissBox(
        state = state,
        backgroundContent = {
            // Only while actually swiping, so it never shows through the row.
            if (state.dismissDirection != SwipeToDismissBoxValue.Settled) Box(
                Modifier.fillMaxSize().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(c.danger).padding(horizontal = 20.dp),
                contentAlignment = if (state.dismissDirection == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) { Icon(Icons.Rounded.Delete, "Delete", tint = c.onDanger) }
        },
    ) {
        val now = System.currentTimeMillis()
        val overdue = !t.done && t.dueUtc != null && (if (t.dueHasTime) t.dueUtc < now else t.dueUtc < LocalDate.now().atStartOfDay(Fmt.zone).toInstant().toEpochMilli())
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (timer.running != null) c.ok.copy(alpha = 0.12f).compositeOver(c.sunken) else c.sunken)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(if (t.done) c.accent else Color.Transparent)
                    .border(2.dp, if (t.done) c.accent else if (t.urgent) c.danger else c.borderStrong, CircleShape)
                    .clickable { onDone(!t.done) },
                contentAlignment = Alignment.Center,
            ) { if (t.done) Icon(Icons.Rounded.Check, "Done", tint = c.onAccent, modifier = Modifier.size(16.dp)) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    t.title, color = if (t.done) c.text3 else c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    textDecoration = if (t.done) TextDecoration.LineThrough else null, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                val due = t.dueUtc
                if (project != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(Color(project.second)))
                        Spacer(Modifier.width(5.dp))
                        Text(project.first, color = c.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (due != null || t.notes.isNotBlank() || t.urgent || timer.spent > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (t.urgent && !t.done) {
                            Icon(Icons.Rounded.NotificationsActive, null, tint = c.danger, modifier = Modifier.size(13.dp))
                            Text(" Urgent  ", color = c.danger, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            listOfNotNull(
                                due?.let { Fmt.relative(it, t.dueHasTime) },
                                timer.spent.takeIf { it > 0 && timer.running == null }?.let { "⏱ " + humanDuration(it) },
                                t.notes.takeIf { it.isNotBlank() },
                            ).joinToString(" · "),
                            color = if (overdue) c.danger else c.text3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (t.remindAtUtc != null && !t.done && t.remindAtUtc > System.currentTimeMillis()) {
                Icon(Icons.Rounded.Notifications, "Reminder", tint = c.text3, modifier = Modifier.size(16.dp))
            }
            if (!t.done) {
                val running = timer.running
                if (running != null) {
                    val now = rememberNow()
                    Text(
                        clockDuration(now - running),
                        color = c.ok, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(50)).background(c.ok.copy(alpha = 0.16f)).padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
                Box(
                    Modifier.padding(start = 4.dp).size(34.dp).clip(CircleShape).clickable(onClick = onTimer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (running != null) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (running != null) "Stop timer" else "Start timer",
                        tint = if (running != null) c.ok else c.text3, modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

// =====================================================================================
// Task editor
// =====================================================================================

/** Reminder as minutes before due (null = none, CUSTOM_REMIND = some other time kept as is). Same options as the PC. */
private const val CUSTOM_REMIND = Int.MIN_VALUE
private val REMIND_OPTIONS = listOf(0 to "At due time", 5 to "5 min before", 10 to "10 min before", 15 to "15 min before", 30 to "30 min before", 60 to "1 h before", 1440 to "1 day before")

@Composable
fun TaskEditor(vm: AppViewModel, task: TaskEntity?, onDismiss: () -> Unit, defaultProject: String? = null) {
    val c = L.colors
    val projects by vm.projects.collectAsStateWithLifecycle()
    var projectId by remember { mutableStateOf(task?.projectId ?: defaultProject) }
    val zone = Fmt.zone
    val ctx = LocalContext.current
    val initialDue = task?.dueUtc?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) }
    var title by remember { mutableStateOf(task?.title.orEmpty()) }
    var notes by remember { mutableStateOf(task?.notes.orEmpty()) }
    var date by remember { mutableStateOf(initialDue?.toLocalDate()) }
    var time by remember { mutableStateOf(if (task?.dueHasTime == true) initialDue?.toLocalTime() else null) }
    var dueTouched by remember { mutableStateOf(task != null) }
    val synced by vm.synced.collectAsStateWithLifecycle()
    var urgent by remember { mutableStateOf(task?.urgent ?: false) }
    var remind by remember {
        mutableStateOf<Int?>(
            when {
                task == null -> synced.defaultTaskReminder
                task.remindAtUtc == null -> null
                task.dueUtc == null -> CUSTOM_REMIND
                else -> ((task.dueUtc - task.remindAtUtc) / 60_000L).toInt().takeIf { m -> REMIND_OPTIONS.any { it.first == m } && (task.dueUtc - task.remindAtUtc) % 60_000L == 0L } ?: CUSTOM_REMIND
            },
        )
    }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }

    fun save() {
        var t = title.trim()
        var d = date
        var tm = time
        // Typed "dentist friday 3pm"? Understand it like the voice input does.
        if (task == null && !dueTouched) {
            val p = TaskParser.parse(t)
            if (p.date != null && p.title.isNotBlank()) { t = p.title; d = p.date; tm = p.time }
        }
        if (t.isBlank()) { onDismiss(); return }
        val due = d?.let { LocalDateTime.of(it, tm ?: LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli() }
        val r = remind
        val remindAt = when {
            r == CUSTOM_REMIND -> task?.remindAtUtc
            due == null || r == null -> null
            else -> (due - r * 60_000L).takeIf { task != null || it > System.currentTimeMillis() }
        }
        if (task == null) vm.addTask(t, due, tm != null, remindAt, notes, projectId, urgent)
        else vm.updateTask(task.copy(title = t, notes = notes, dueUtc = due, dueHasTime = tm != null, remindAtUtc = remindAt, projectId = projectId, urgent = urgent))
        onDismiss()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.page, contentColor = c.text) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 18.dp).padding(bottom = 24.dp)) {
            PlainField(title, { title = it }, if (task == null) "What needs doing? (e.g. “gym tomorrow 7pm”)" else "Title", big = true)
            PlainField(notes, { notes = it }, "Notes", singleLine = false)
            if (projects.isNotEmpty()) {
                Text("Project", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Inbox", projectId == null, { projectId = null })
                    for (p in projects) Chip(p.name, projectId == p.uuid, { projectId = p.uuid })
                }
            }
            Text("Due", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val today = LocalDate.now()
                Chip("No date", date == null, { date = null; time = null; dueTouched = true })
                Chip("Today", date == today, { date = today; dueTouched = true })
                Chip("Tomorrow", date == today.plusDays(1), { date = today.plusDays(1); dueTouched = true })
                Chip(date?.takeIf { it != today && it != today.plusDays(1) }?.let { Fmt.date(it) } ?: "Pick date", date != null && date != today && date != today.plusDays(1), { pickDate = true })
                if (date != null) {
                    Chip(time?.let { Fmt.time(it) } ?: "Add time", time != null, { pickTime = true })
                    if (time != null) Chip("No time", false, { time = null })
                }
            }
            if (date != null || remind == CUSTOM_REMIND) {
                Text("Reminder", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("None", remind == null, { remind = null })
                    for ((m, label) in REMIND_OPTIONS) Chip(if (m == 0 && time == null) "Morning, 9:00" else label, remind == m, { remind = m })
                    if (remind == CUSTOM_REMIND && task?.remindAtUtc != null) Chip(Fmt.relative(task.remindAtUtc, true), true, {})
                }
            }
            // Urgent: the reminder becomes a full-screen alarm.
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (urgent) c.danger.copy(alpha = 0.12f) else c.sunken)
                    .border(1.dp, if (urgent) c.danger.copy(alpha = 0.5f) else Color.Transparent, RoundedCornerShape(14.dp))
                    .clickable { urgent = !urgent }.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.NotificationsActive, null, tint = if (urgent) c.danger else c.text3)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Urgent", color = c.text, fontWeight = FontWeight.SemiBold)
                    Text("Full-screen alarm, even when the app is closed. Swipe right = off, left = snooze.", color = c.text3, fontSize = 12.sp)
                }
                androidx.compose.material3.Switch(urgent, { urgent = it })
            }
            if (task != null && !task.done) TimeSpent(vm, task)
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OledButton(if (task == null) "Add" else "Save", { save() }, modifier = Modifier.weight(1f))
                if (task != null) SoftButton("Delete", { vm.deleteTask(task.uuid); onDismiss() }, icon = Icons.Rounded.Delete, color = c.danger, modifier = Modifier.height(44.dp))
            }
        }
    }

    if (pickDate) {
        val state = rememberDatePickerState(initialSelectedDateMillis = (date ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextAction("OK", {
                    state.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate(); dueTouched = true }
                    pickDate = false
                })
            },
            dismissButton = { TextAction("Cancel", { pickDate = false }) },
        ) { DatePicker(state) }
    }
    if (pickTime) {
        val init = time ?: LocalTime.of(9, 0)
        val state = rememberTimePickerState(init.hour, init.minute, DateFormat.is24HourFormat(ctx))
        AlertDialog(
            onDismissRequest = { pickTime = false },
            containerColor = c.page,
            text = { TimePicker(state) },
            confirmButton = { TextAction("OK", { time = LocalTime.of(state.hour, state.minute); dueTouched = true; pickTime = false }) },
            dismissButton = { TextAction("Cancel", { pickTime = false }) },
        )
    }
}


/** Time on this task: start/stop and the last sessions. */
@Composable
private fun TimeSpent(vm: AppViewModel, task: TaskEntity) {
    val c = L.colors
    val all by vm.timeEntries.collectAsStateWithLifecycle()
    val entries = all.filter { it.taskUuid == task.uuid }
    val running = entries.firstOrNull { it.endUtc == null }
    val now = rememberNow()
    val spent = entries.sumOf { (it.endUtc ?: now) - it.startUtc }
    Text("Time spent", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
        Text(clockDuration(spent), color = if (running != null) c.ok else c.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        SoftButton(
            if (running != null) "Stop" else "Start working",
            { if (running != null) vm.stopTimer() else vm.startTimer(task.uuid) },
            icon = if (running != null) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            color = if (running != null) c.ok else c.text,
        )
    }
    for (e in entries.take(5)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                Fmt.relative(e.startUtc, true) + (e.endUtc?.let { " – " + Fmt.time(LocalDateTime.ofInstant(Instant.ofEpochMilli(it), Fmt.zone).toLocalTime()) } ?: " · running"),
                color = c.text3, fontSize = 13.sp, modifier = Modifier.weight(1f),
            )
            Text(humanDuration((e.endUtc ?: now) - e.startUtc), color = c.text2, fontSize = 13.sp)
            if (e.endUtc != null) {
                Box(Modifier.padding(start = 4.dp).size(28.dp).clip(CircleShape).clickable { vm.deleteTimeEntry(e.uuid) }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Close, "Remove", tint = c.text3, modifier = Modifier.size(15.dp))
                }
            }
        }
    }
}

/** Which tasks a to-do screen shows. */
sealed interface TaskScope {
    data object All : TaskScope
    data object Inbox : TaskScope
    data class Project(val id: String) : TaskScope
}

/** Thin rounded progress bar with "x of y done" and the percentage. */
@Composable
fun ProgressLine(done: Int, total: Int, color: Color, modifier: Modifier = Modifier) {
    val c = L.colors
    val fraction = if (total == 0) 0f else done.toFloat() / total
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(c.btnBg)) {
            Box(Modifier.fillMaxWidth(fraction).height(6.dp).clip(RoundedCornerShape(3.dp)).background(color))
        }
        Row(Modifier.padding(top = 4.dp)) {
            Text("$done of $total done", color = c.text3, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text("${(fraction * 100).toInt()}%", color = c.text2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
