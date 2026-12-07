@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.lamboorg.calendar.ui.screens

import android.text.format.DateFormat
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.calendar.calendar.EventEdit
import com.lamboorg.calendar.calendar.EventInstance
import com.lamboorg.calendar.data.db.EventEntity
import com.lamboorg.calendar.data.db.Source
import com.lamboorg.calendar.ical.Recurrence
import com.lamboorg.calendar.ui.AppViewModel
import com.lamboorg.calendar.ui.Fmt
import com.lamboorg.calendar.ui.components.Chip
import com.lamboorg.calendar.ui.components.ColorDot
import com.lamboorg.calendar.ui.components.IconBtn
import com.lamboorg.calendar.ui.components.LSwitch
import com.lamboorg.calendar.ui.components.OledButton
import com.lamboorg.calendar.ui.components.PlainField
import com.lamboorg.calendar.ui.components.SoftButton
import com.lamboorg.calendar.ui.components.TextAction
import com.lamboorg.calendar.ui.theme.L
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

// =====================================================================================
// Detail sheet
// =====================================================================================

@Composable
fun EventDetailSheet(vm: AppViewModel, inst: EventInstance, onDismiss: () -> Unit, onEdit: () -> Unit) {
    val c = L.colors
    val calendars by vm.calendars.collectAsStateWithLifecycle()
    val cal = calendars.firstOrNull { it.id == inst.event.calendarId }
    val zone = Fmt.zone
    val e = inst.event
    val canEdit = e.editable && (cal?.writable ?: false)
    var askDelete by remember { mutableStateOf(false) }
    val metaMap by vm.eventMeta.collectAsStateWithLifecycle()
    val meta = metaMap[e.uid]

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.page, contentColor = c.text) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 28.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 7.dp).size(12.dp).clip(RoundedCornerShape(4.dp)).background(Color(inst.color)))
                Spacer(Modifier.width(12.dp))
                Text(e.title.ifBlank { "(no title)" }, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = c.text, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(14.dp))
            val whenText = if (inst.allDay) {
                val s = inst.startDate(zone); val en = inst.endDateInclusive(zone)
                if (s == en) Fmt.dayHeader(s) else Fmt.date(s) + " – " + Fmt.date(en)
            } else {
                val s = Instant.ofEpochMilli(inst.start).atZone(zone).toLocalDate()
                val en = Instant.ofEpochMilli(inst.end).atZone(zone).toLocalDate()
                if (s == en) Fmt.dayHeader(s) + "\n" + Fmt.time(inst.start) + " – " + Fmt.time(inst.end)
                else Fmt.date(s) + " " + Fmt.time(inst.start) + " – " + Fmt.date(en) + " " + Fmt.time(inst.end)
            }
            DetailRow(Icons.Rounded.Schedule, whenText)
            Recurrence.parse(e.rrule)?.let { if (e.recurrenceId == null) DetailRow(Icons.Rounded.Repeat, Recurrence.describe(it)) }
            if (e.location.isNotBlank()) DetailRow(Icons.Rounded.LocationOn, e.location)
            val rem = meta?.reminderList() ?: e.reminders?.split(',')?.mapNotNull { it.trim().toIntOrNull() }
                ?: (if (e.allDay) cal?.defaultFullDay else cal?.defaultPartDay)?.split(',')?.mapNotNull { it.trim().toIntOrNull() }
            DetailRow(
                Icons.Rounded.Notifications,
                if (rem.isNullOrEmpty()) "No reminders" else rem.joinToString(", ") { Fmt.reminderLabel(it, e.allDay) } + if (meta?.reminders == null && e.reminders == null) " (calendar default)" else "",
            )
            if (e.description.isNotBlank()) DetailRow(Icons.AutoMirrored.Rounded.Notes, e.description)
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                ColorDot(Color(cal?.color ?: inst.color))
                Spacer(Modifier.width(10.dp))
                Text(
                    (cal?.name ?: inst.calendarName) + if (cal?.source == Source.PROTON) " · Proton, end-to-end encrypted" else " · On this phone",
                    color = c.text3, fontSize = 13.sp,
                )
            }
            if (!canEdit) {
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Lock, null, tint = c.text3, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Read-only calendar. Your own reminders and Urgent still work here and sync to your PC.", color = c.text3, fontSize = 13.sp)
                }
                // Our own reminders for read-only events.
                Text("Your reminders", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 8.dp))
                val mine = meta?.reminderList()
                val options = if (e.allDay) listOf(-540, 900, 9540) else listOf(0, 5, 10, 15, 30, 60, 1440)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Calendar's", mine == null, { vm.setEventMeta(e.uid, null, meta?.urgent ?: false) })
                    Chip("None", mine?.isEmpty() == true, { vm.setEventMeta(e.uid, emptyList(), meta?.urgent ?: false) })
                    for (m in options) {
                        val on = mine?.contains(m) == true
                        Chip(Fmt.reminderLabel(m, e.allDay), on, {
                            val cur = mine.orEmpty()
                            vm.setEventMeta(e.uid, if (on) cur - m else (cur + m).sorted(), meta?.urgent ?: false)
                        })
                    }
                }
            }
            UrgentRow(meta?.urgent == true) { u -> vm.setEventMeta(e.uid, meta?.reminderList(), u) }
            if (canEdit) {
                Spacer(Modifier.height(22.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OledButton("Edit", onEdit, icon = Icons.Rounded.Edit, modifier = Modifier.weight(1f))
                    SoftButton("Delete", { askDelete = true }, icon = Icons.Rounded.Delete, color = c.danger, modifier = Modifier.height(44.dp))
                }
            }
        }
    }

    if (askDelete) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            containerColor = c.page,
            title = { Text("Delete event?") },
            text = { Text(if (inst.isRecurring) "This event repeats." else "\"${e.title}\" will be deleted" + if (cal?.source == Source.PROTON) " from Proton too." else ".") },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (inst.isRecurring) TextAction("Only this one", { askDelete = false; onDismiss(); vm.deleteOccurrence(e.id, inst.start) }, color = c.danger)
                    TextAction(if (inst.isRecurring) "All events" else "Delete", { askDelete = false; onDismiss(); vm.deleteEvent(e.id) }, color = c.danger)
                }
            },
            dismissButton = { TextAction("Cancel", { askDelete = false }) },
        )
    }
}

/** Urgent switch: the reminder becomes a full-screen alarm (phone + PC). */
@Composable
private fun UrgentRow(urgent: Boolean, onChange: (Boolean) -> Unit) {
    val c = L.colors
    Row(
        Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(14.dp))
            .background(if (urgent) c.danger.copy(alpha = 0.12f) else c.sunken)
            .clickable { onChange(!urgent) }.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.NotificationsActive, null, tint = if (urgent) c.danger else c.text3)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Urgent", color = c.text, fontWeight = FontWeight.SemiBold)
            Text("Full-screen alarm, even when the app is closed. Swipe right = off, left = snooze.", color = c.text3, fontSize = 12.sp)
        }
        androidx.compose.material3.Switch(urgent, onChange)
    }
}

@Composable
private fun DetailRow(icon: ImageVector, text: String) {
    val c = L.colors
    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = c.text3, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, color = c.text2, fontSize = 15.sp)
    }
}

// =====================================================================================
// Editor
// =====================================================================================

private class EditorState(e: EventEntity?, date: LocalDate, defaultCalendar: String, defaultReminders: List<Int>?, urgentNow: Boolean) {
    var urgent by mutableStateOf(urgentNow)
    val zone = Fmt.zone
    val id = e?.id
    var title by mutableStateOf(e?.title.orEmpty())
    var calendarId by mutableStateOf(e?.calendarId ?: defaultCalendar)
    var allDay by mutableStateOf(e?.allDay ?: false)
    var startDate by mutableStateOf(date)
    var startTime by mutableStateOf(LocalTime.now().plusHours(1).withMinute(0).withSecond(0).withNano(0))
    var endDate by mutableStateOf(date)
    var endTime by mutableStateOf(startTime.plusHours(1))
    var rrule by mutableStateOf(e?.rrule)
    // New events start with the synced default reminder (null = the calendar's own).
    var reminders by mutableStateOf(if (e == null) defaultReminders else e.reminders?.split(',')?.mapNotNull { it.trim().toIntOrNull() })
    var location by mutableStateOf(e?.location.orEmpty())
    var notes by mutableStateOf(e?.description.orEmpty())

    init {
        if (e != null) {
            if (e.allDay) {
                startDate = Instant.ofEpochMilli(e.startUtc).atZone(ZoneOffset.UTC).toLocalDate()
                endDate = Instant.ofEpochMilli(maxOf(e.endUtc, e.startUtc + 86_400_000L)).atZone(ZoneOffset.UTC).toLocalDate().minusDays(1)
                startTime = LocalTime.of(9, 0); endTime = LocalTime.of(10, 0)
            } else {
                val s = Instant.ofEpochMilli(e.startUtc).atZone(zone)
                val en = Instant.ofEpochMilli(e.endUtc).atZone(zone)
                startDate = s.toLocalDate(); startTime = s.toLocalTime().withSecond(0).withNano(0)
                endDate = en.toLocalDate(); endTime = en.toLocalTime().withSecond(0).withNano(0)
            }
        } else if (startTime.hour == 0) {
            // Created late at night: don't roll the default end time into the next day weirdly.
            startTime = LocalTime.of(9, 0); endTime = LocalTime.of(10, 0)
        }
    }

    fun startZ(): ZonedDateTime = ZonedDateTime.of(startDate, startTime, zone)
    fun endZ(): ZonedDateTime = ZonedDateTime.of(endDate, endTime, zone)

    /** Moving the start keeps the duration. */
    fun moveStart(date: LocalDate = startDate, time: LocalTime = startTime) {
        val dur = java.time.Duration.between(startZ(), endZ()).let { if (it.isNegative) java.time.Duration.ofHours(1) else it }
        val dayDiff = java.time.temporal.ChronoUnit.DAYS.between(startDate, endDate)
        startDate = date; startTime = time
        if (allDay) endDate = date.plusDays(maxOf(0, dayDiff))
        else { val en = startZ().plus(dur); endDate = en.toLocalDate(); endTime = en.toLocalTime() }
    }

    fun valid(): String? = when {
        allDay && endDate.isBefore(startDate) -> "End date is before the start"
        !allDay && !endZ().isAfter(startZ()) && endZ() != startZ() -> "End is before the start"
        else -> null
    }

    fun toEdit(): EventEdit {
        val (s, en) = if (allDay) {
            startDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() to endDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        } else startZ().toInstant().toEpochMilli() to endZ().toInstant().toEpochMilli()
        return EventEdit(id, calendarId, title.ifBlank { "(no title)" }, location, notes, allDay, s, en, zone.id, rrule, reminders)
    }
}

@Composable
fun EventEditor(vm: AppViewModel, req: EditorRequest, onDismiss: () -> Unit) {
    val c = L.colors
    val calendars by vm.calendars.collectAsStateWithLifecycle()
    val writable = calendars.filter { it.writable }
    val default = writable.firstOrNull { it.source == Source.PROTON && it.visible }?.id ?: writable.firstOrNull()?.id ?: "local:default"
    val synced by vm.synced.collectAsStateWithLifecycle()
    val metaMap by vm.eventMeta.collectAsStateWithLifecycle()
    val st = remember(req) { EditorState(req.event, req.date, default, synced.defaultEventReminder, req.event?.let { metaMap[it.uid]?.urgent } ?: false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pickDate by remember { mutableStateOf<String?>(null) } // "start" | "end"
    var pickTime by remember { mutableStateOf<String?>(null) }
    var calMenu by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(c.page).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Icons.Rounded.Close, "Close", onDismiss)
                Text(if (st.id == null) "New event" else "Edit event", fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = c.text, modifier = Modifier.weight(1f))
                OledButton("Save", {
                    val err = st.valid()
                    if (err != null) error = err else { vm.saveEvent(st.toEdit(), st.urgent); onDismiss() }
                }, modifier = Modifier.padding(end = 8.dp))
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                PlainField(st.title, { st.title = it }, "Title", big = true)
                error?.let { Text(it, color = c.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }

                // calendar
                val cal = calendars.firstOrNull { it.id == st.calendarId }
                Box {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(12.dp)).clickable { calMenu = true }.padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ColorDot(Color(cal?.color ?: 0xFF888888.toInt()), 12.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(cal?.name ?: "Calendar", color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Text(if (cal?.source == Source.PROTON) "Proton · E2EE" else "This phone", color = c.text3, fontSize = 13.sp)
                    }
                    DropdownMenu(calMenu, { calMenu = false }, containerColor = c.page) {
                        for (wc in writable) DropdownMenuItem(
                            text = { Text(wc.name + if (wc.source == Source.PROTON) "  · Proton" else "") },
                            leadingIcon = { ColorDot(Color(wc.color), 12.dp) },
                            onClick = { st.calendarId = wc.id; calMenu = false },
                        )
                    }
                }

                // time
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("All day", color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(start = 4.dp))
                    LSwitch(st.allDay, { st.allDay = it })
                }
                TimeRow("Starts", st.startDate, if (st.allDay) null else st.startTime, { pickDate = "start" }, { pickTime = "start" })
                TimeRow("Ends", st.endDate, if (st.allDay) null else st.endTime, { pickDate = "end" }, { pickTime = "end" })

                // repeat
                Text("Repeat", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp))
                val dayCode = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")[st.startDate.dayOfWeek.value - 1]
                val presets = listOf(
                    null to "Never", "FREQ=DAILY" to "Daily", "FREQ=WEEKLY;BYDAY=$dayCode" to "Weekly",
                    "FREQ=MONTHLY" to "Monthly", "FREQ=YEARLY" to "Yearly",
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val custom = st.rrule != null && presets.none { it.first == st.rrule }
                    for ((rule, label) in presets) Chip(label, st.rrule == rule, { st.rrule = rule })
                    if (custom) Chip(Recurrence.parse(st.rrule)?.let { Recurrence.describe(it) } ?: "Custom", true, {})
                }

                // reminders
                Text("Reminders", color = c.text3, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp))
                val options = if (st.allDay) listOf(-540, 900, 9540) else listOf(0, 5, 10, 15, 30, 60, 1440)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Default", st.reminders == null, { st.reminders = null })
                    Chip("None", st.reminders?.isEmpty() == true, { st.reminders = emptyList() })
                    for (m in options) {
                        val on = st.reminders?.contains(m) == true
                        Chip(Fmt.reminderLabel(m, st.allDay), on, {
                            val cur = st.reminders.orEmpty()
                            st.reminders = if (on) cur - m else (cur + m).sorted()
                        })
                    }
                }

                UrgentRow(st.urgent) { st.urgent = it }

                PlainField(st.location, { st.location = it }, "Location", leadingIcon = Icons.Rounded.LocationOn, modifier = Modifier.padding(top = 16.dp))
                PlainField(st.notes, { st.notes = it }, "Notes", singleLine = false, leadingIcon = Icons.AutoMirrored.Rounded.Notes)
                if (cal?.source == Source.PROTON) {
                    Text(
                        "Encrypted on this phone before it's sent to Proton.",
                        color = c.text3, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 24.dp),
                    )
                }
                Spacer(Modifier.height(40.dp))
            }
        }
    }

    pickDate?.let { which ->
        val initial = if (which == "start") st.startDate else st.endDate
        val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { pickDate = null },
            confirmButton = {
                TextAction("OK", {
                    state.selectedDateMillis?.let { ms ->
                        val d = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                        if (which == "start") st.moveStart(date = d) else st.endDate = d
                    }
                    pickDate = null
                })
            },
            dismissButton = { TextAction("Cancel", { pickDate = null }) },
        ) { DatePicker(state) }
    }
    pickTime?.let { which ->
        val initial = if (which == "start") st.startTime else st.endTime
        val ctx = LocalContext.current
        val state = rememberTimePickerState(initial.hour, initial.minute, DateFormat.is24HourFormat(ctx))
        AlertDialog(
            onDismissRequest = { pickTime = null },
            containerColor = c.page,
            text = { TimePicker(state) },
            confirmButton = {
                TextAction("OK", {
                    val t = LocalTime.of(state.hour, state.minute)
                    if (which == "start") st.moveStart(time = t) else st.endTime = t
                    pickTime = null
                })
            },
            dismissButton = { TextAction("Cancel", { pickTime = null }) },
        )
    }
}

@Composable
private fun TimeRow(label: String, date: LocalDate, time: LocalTime?, onDate: () -> Unit, onTime: () -> Unit) {
    val c = L.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = c.text3, fontSize = 14.sp, modifier = Modifier.width(64.dp).padding(start = 4.dp))
        Text(
            Fmt.date(date), color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(c.btnBg).clickable(onClick = onDate).padding(horizontal = 12.dp, vertical = 10.dp),
        )
        if (time != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                Fmt.time(time), color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.btnBg).clickable(onClick = onTime).padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}
