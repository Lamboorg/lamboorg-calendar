package com.lamboorg.calendar.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.calendar.data.db.TimeEntryEntity
import com.lamboorg.calendar.ui.AppViewModel
import com.lamboorg.calendar.ui.Fmt
import com.lamboorg.calendar.ui.components.Chip
import com.lamboorg.calendar.ui.components.IconBtn
import com.lamboorg.calendar.ui.theme.L
import com.lamboorg.calendar.ui.theme.Michroma
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class StatsRange(val label: String) { WEEK("7 days"), MONTH("30 days"), YEAR("12 months") }

private class Bucket(val label: String, val from: Long, val to: Long)

private fun overlap(e: TimeEntryEntity, from: Long, to: Long, now: Long): Long =
    maxOf(0L, minOf(e.endUtc ?: now, to) - maxOf(e.startUtc, from))

/** Done tasks and where the time went: per day, per task, per project. Same as the PC. */
@Composable
fun StatsScreen(vm: AppViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val c = L.colors
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()
    val entries by vm.timeEntries.collectAsStateWithLifecycle()
    var range by rememberSaveable { mutableStateOf(StatsRange.WEEK) }
    val now = rememberNow(30_000)
    val zone = Fmt.zone
    val today = LocalDate.now()
    val ms = { d: LocalDate -> d.atStartOfDay(zone).toInstant().toEpochMilli() }

    val buckets = remember(range, today) {
        when (range) {
            StatsRange.WEEK -> (6 downTo 0).map { i ->
                val d = today.minusDays(i.toLong())
                Bucket(d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault()), ms(d), ms(d.plusDays(1)))
            }
            StatsRange.MONTH -> (29 downTo 0).map { i ->
                val d = today.minusDays(i.toLong())
                Bucket(if (i % 5 == 0) d.dayOfMonth.toString() else "", ms(d), ms(d.plusDays(1)))
            }
            StatsRange.YEAR -> (11 downTo 0).map { i ->
                val d = today.withDayOfMonth(1).minusMonths(i.toLong())
                Bucket(d.format(DateTimeFormatter.ofPattern("MMM")), ms(d), ms(d.plusMonths(1)))
            }
        }
    }
    val from = buckets.first().from
    val to = buckets.last().to
    val done = tasks.filter { it.done && (it.doneAt ?: 0) in from until to }
    val doneBars = buckets.map { b -> done.count { (it.doneAt ?: 0) in b.from until b.to } }
    val timeBars = buckets.map { b -> entries.sumOf { overlap(it, b.from, b.to, now) } }
    val perTask = entries.groupBy { it.taskUuid }.mapValues { (_, l) -> l.sumOf { overlap(it, from, to, now) } }.filterValues { it > 0 }
    val totalTime = perTask.values.sum()
    val taskById = tasks.associateBy { it.uuid }
    val projectById = projects.associateBy { it.uuid }
    val perProject = HashMap<String?, Pair<Int, Long>>()
    for ((id, t) in perTask) {
        val pid = taskById[id]?.projectId
        val cur = perProject[pid] ?: (0 to 0L)
        perProject[pid] = cur.first to cur.second + t
    }
    for (t in done) {
        val cur = perProject[t.projectId] ?: (0 to 0L)
        perProject[t.projectId] = cur.first + 1 to cur.second
    }
    // Days in a row with at least one task done.
    val doneDays = tasks.mapNotNull { t -> t.doneAt?.takeIf { t.done }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } }.toSet()
    var streak = 0
    var d = if (today in doneDays) today else today.minusDays(1)
    while (d in doneDays) { streak++; d = d.minusDays(1) }
    val projectColor = { id: String? -> id?.let { projectById[it] }?.let { Color(it.color) } ?: c.text3 }

    Box(Modifier.fillMaxSize().background(c.page)) {
        LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 40.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                    IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
                    Text("STATS", fontFamily = Michroma, fontSize = 17.sp, letterSpacing = 1.sp, color = c.text)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatsRange.entries.forEach { r -> Chip(r.label, range == r, { range = r }) }
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatCard("${done.size}", "Tasks done", Modifier.weight(1f))
                    StatCard(humanDuration(totalTime).replace("< 1 min", "0 min"), "Time tracked", Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatCard(if (done.isEmpty()) "–" else humanDuration(totalTime / done.size).replace("< 1 min", "0 min"), "Per finished task", Modifier.weight(1f))
                    StatCard("$streak", "Day streak", Modifier.weight(1f))
                }
                Panel("Tasks done") { Bars(buckets.map { it.label }, doneBars.map { it.toFloat() }, c.accent) }
                Panel("Time worked") { Bars(buckets.map { it.label }, timeBars.map { it.toFloat() }, c.ok) }
                Panel("Time per task") {
                    if (perTask.isEmpty()) Text("Tap ▶ on a task to start its timer.", color = c.text3, fontSize = 14.sp)
                    val top = perTask.entries.sortedByDescending { it.value }.take(10)
                    for ((id, t) in top) {
                        val task = taskById[id]
                        RankRow(task?.title ?: "Deleted task", humanDuration(t), t.toFloat() / top.first().value, projectColor(task?.projectId))
                    }
                }
                Panel("By project") {
                    if (perProject.isEmpty()) Text("Nothing yet in this period.", color = c.text3, fontSize = 14.sp)
                    val maxT = (perProject.values.maxOfOrNull { it.second } ?: 1L).coerceAtLeast(1L)
                    for ((pid, v) in perProject.entries.sortedWith(compareByDescending<Map.Entry<String?, Pair<Int, Long>>> { it.value.second }.thenByDescending { it.value.first })) {
                        RankRow(pid?.let { projectById[it]?.name ?: "Deleted project" } ?: "Inbox", "${v.first} done · ${humanDuration(v.second).replace("< 1 min", "0 min")}", v.second.toFloat() / maxT, projectColor(pid))
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCard(value: String, label: String, modifier: Modifier) {
    val c = L.colors
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(c.sunken).padding(14.dp)) {
        Text(value, color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(label, color = c.text3, fontSize = 13.sp)
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    val c = L.colors
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(16.dp)).background(c.sunken).padding(14.dp)) {
        Text(title, color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.padding(bottom = 10.dp))
        content()
    }
}

@Composable
private fun Bars(labels: List<String>, values: List<Float>, color: Color) {
    val c = L.colors
    val max = (values.maxOrNull() ?: 0f).coerceAtLeast(1f)
    Row(Modifier.fillMaxWidth().height(130.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
        values.forEachIndexed { i, v ->
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                Box(Modifier.fillMaxWidth().weight(1f, fill = true), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxWidth().fillMaxHeight((v / max).coerceAtLeast(0.015f)).clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp)).background(color))
                }
                Text(labels[i], color = c.text3, fontSize = 10.sp, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun RankRow(name: String, value: String, fraction: Float, color: Color) {
    val c = L.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(8.dp))
            Text(name, color = c.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(value, color = c.text2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(Modifier.fillMaxWidth().padding(top = 5.dp).height(4.dp).clip(RoundedCornerShape(4.dp)).background(c.border)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(color))
        }
    }
}
