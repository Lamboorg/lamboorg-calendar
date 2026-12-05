@file:OptIn(ExperimentalMaterial3Api::class)

package com.lamboorg.calendar.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarViewMonth
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.calendar.calendar.EventInstance
import com.lamboorg.calendar.ui.AppViewModel
import com.lamboorg.calendar.ui.Fmt
import com.lamboorg.calendar.ui.components.IconBtn
import com.lamboorg.calendar.ui.components.Labeled
import com.lamboorg.calendar.ui.components.SoftButton
import com.lamboorg.calendar.ui.theme.L
import com.lamboorg.calendar.ui.theme.Michroma
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

private const val PAGES = 2400
private const val CENTER = 1200

@Composable
fun CalendarScreen(vm: AppViewModel) {
    val c = L.colors
    val settings by vm.settings.collectAsStateWithLifecycle()
    val selected by vm.selectedDate.collectAsStateWithLifecycle()
    val visible by vm.visibleMonth.collectAsStateWithLifecycle()
    val byDate by vm.monthInstances.collectAsStateWithLifecycle()
    val agenda by vm.agenda.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    var agendaMode by rememberSaveable { mutableStateOf(false) }
    var detail by remember { mutableStateOf<EventInstance?>(null) }
    var editor by remember { mutableStateOf<EditorRequest?>(null) }
    val scope = rememberCoroutineScope()

    val base = remember { YearMonth.now() }
    val pager = rememberPagerState(initialPage = CENTER + ChronoUnit.MONTHS.between(base, visible).toInt()) { PAGES }
    LaunchedEffect(pager.currentPage) {
        val m = base.plusMonths((pager.currentPage - CENTER).toLong())
        if (m != vm.visibleMonth.value) vm.visibleMonth.value = m
    }
    LaunchedEffect(visible) {
        val target = CENTER + ChronoUnit.MONTHS.between(base, visible).toInt()
        if (target != pager.currentPage) pager.animateScrollToPage(target)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // ---- month header
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (agendaMode) "AGENDA" else Fmt.monthTitle(visible.year, visible.monthValue),
                    fontFamily = Michroma, fontSize = 17.sp, letterSpacing = 1.sp, color = c.text,
                    modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (!agendaMode) {
                    IconBtn(Icons.Rounded.ChevronLeft, "Previous month", { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } })
                    IconBtn(Icons.Rounded.ChevronRight, "Next month", { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } })
                }
                Spacer(Modifier.width(4.dp))
                SoftButton("Today", {
                    vm.selectedDate.value = LocalDate.now()
                    vm.visibleMonth.value = YearMonth.now()
                })
                IconBtn(
                    if (agendaMode) Icons.Rounded.CalendarViewMonth else Icons.Rounded.ViewAgenda,
                    if (agendaMode) "Month view" else "Agenda view",
                    { agendaMode = !agendaMode },
                )
            }

            if (!agendaMode) {
                // ---- weekday labels
                val days = weekDays(settings.weekStartsMonday)
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                    for (d in days) {
                        Text(
                            Fmt.weekdayShort(d), color = if (d == DayOfWeek.SUNDAY || d == DayOfWeek.SATURDAY) c.text3 else c.text2,
                            fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
                HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth(), beyondViewportPageCount = 1) { page ->
                    val month = base.plusMonths((page - CENTER).toLong())
                    MonthGrid(month, settings.weekStartsMonday, selected, byDate) { d ->
                        vm.selectedDate.value = d
                        if (YearMonth.from(d) != month) vm.visibleMonth.value = YearMonth.from(d)
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
                PullToRefreshBox(isRefreshing = sync.running, onRefresh = { vm.syncNow() }, modifier = Modifier.weight(1f)) {
                    DayList(selected, byDate[selected].orEmpty(), onOpen = { detail = it }, onAdd = { editor = EditorRequest(null, selected) })
                }
            } else {
                PullToRefreshBox(isRefreshing = sync.running, onRefresh = { vm.syncNow() }, modifier = Modifier.weight(1f)) {
                    AgendaList(agenda, onOpen = { detail = it })
                }
            }
        }

        // ---- add button
        Box(Modifier.align(Alignment.BottomEnd).padding(18.dp)) {
          Labeled("New event") {
            Box(
                Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(c.accent)
                    .background(Brush.verticalGradient(0f to Color.White.copy(alpha = if (c.isDark) 0.35f else 0.16f), 0.5f to Color.Transparent))
                    .clickable { editor = EditorRequest(null, selected) },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Add, "New event", tint = c.onAccent, modifier = Modifier.size(28.dp)) }
          }
        }
    }

    detail?.let { inst ->
        EventDetailSheet(
            vm, inst,
            onDismiss = { detail = null },
            onEdit = { detail = null; editor = EditorRequest(inst.event, Fmt.zone.let { z -> inst.startDate(z) }) },
        )
    }
    editor?.let { req -> EventEditor(vm, req, onDismiss = { editor = null }) }
}

data class EditorRequest(val event: com.lamboorg.calendar.data.db.EventEntity?, val date: LocalDate)

fun weekDays(monday: Boolean): List<DayOfWeek> {
    val first = if (monday) DayOfWeek.MONDAY else DayOfWeek.SUNDAY
    return (0L until 7L).map { first.plus(it) }
}

@Composable
private fun MonthGrid(
    month: YearMonth,
    monday: Boolean,
    selected: LocalDate,
    byDate: Map<LocalDate, List<EventInstance>>,
    onPick: (LocalDate) -> Unit,
) {
    val c = L.colors
    val today = LocalDate.now()
    val first = month.atDay(1).with(java.time.temporal.TemporalAdjusters.previousOrSame(if (monday) DayOfWeek.MONDAY else DayOfWeek.SUNDAY))
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        for (w in 0 until 6) {
            Row(Modifier.fillMaxWidth()) {
                for (d in 0 until 7) {
                    val date = first.plusDays((w * 7 + d).toLong())
                    val inMonth = YearMonth.from(date) == month
                    val isSel = date == selected
                    val isToday = date == today
                    val list = byDate[date].orEmpty()
                    Column(
                        Modifier
                            .weight(1f)
                            .height(50.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onPick(date) }
                            .padding(top = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(if (isSel) c.accent else Color.Transparent)
                                .then(if (isToday && !isSel) Modifier.border(1.5.dp, c.text, CircleShape) else Modifier),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                date.dayOfMonth.toString(),
                                color = when {
                                    isSel -> c.onAccent
                                    !inMonth -> c.text3.copy(alpha = 0.55f)
                                    else -> c.text
                                },
                                fontSize = 14.sp,
                                fontWeight = if (isToday || isSel) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            for (inst in list.take(3)) {
                                Box(Modifier.size(5.dp).clip(CircleShape).background(Color(inst.color).copy(alpha = if (inMonth) 1f else 0.4f)))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayList(date: LocalDate, items: List<EventInstance>, onOpen: (EventInstance) -> Unit, onAdd: () -> Unit) {
    val c = L.colors
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp)) {
        item {
            Text(Fmt.dayHeader(date), color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        }
        if (items.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Nothing planned", color = c.text3, fontSize = 15.sp)
                    Spacer(Modifier.height(10.dp))
                    SoftButton("Add event", onAdd, icon = Icons.Rounded.Add)
                }
            }
        }
        items(items, key = { it.key }) { inst -> InstanceRow(inst, date) { onOpen(inst) } }
    }
}

@Composable
private fun AgendaList(days: List<Pair<LocalDate, List<EventInstance>>>, onOpen: (EventInstance) -> Unit) {
    val c = L.colors
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp)) {
        if (days.isEmpty()) item {
            Text("No upcoming events", color = c.text3, modifier = Modifier.fillMaxWidth().padding(32.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        for ((d, list) in days) {
            item(key = "h$d") {
                Text(Fmt.dayHeader(d), color = c.text2, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp))
            }
            items(list, key = { "$d/${it.key}" }) { inst -> InstanceRow(inst, d) { onOpen(inst) } }
        }
    }
}

@Composable
fun InstanceRow(inst: EventInstance, day: LocalDate, onClick: () -> Unit) {
    val c = L.colors
    val zone = Fmt.zone
    val timeText = when {
        inst.allDay -> "All day"
        inst.startDate(zone) != inst.endDateInclusive(zone) -> when (day) {
            inst.startDate(zone) -> "From " + Fmt.time(inst.start)
            inst.endDateInclusive(zone) -> "Until " + Fmt.time(inst.end)
            else -> "All day"
        }
        inst.end == inst.start -> Fmt.time(inst.start)
        else -> Fmt.time(inst.start) + " – " + Fmt.time(inst.end)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.sunken)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(4.dp).height(34.dp).clip(RoundedCornerShape(2.dp)).background(Color(inst.color)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(inst.event.title.ifBlank { "(no title)" }, color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = buildString {
                append(timeText)
                if (inst.event.location.isNotBlank()) append(" · ").append(inst.event.location)
            }
            Text(sub, color = c.text3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (inst.isRecurring) Icon(Icons.Rounded.Repeat, "Repeats", tint = c.text3, modifier = Modifier.size(16.dp))
    }
}
