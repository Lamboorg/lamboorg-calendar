@file:OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package com.lamboorg.calendar.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.calendar.data.db.ProjectEntity
import com.lamboorg.calendar.data.db.TaskEntity
import com.lamboorg.calendar.tasks.TaskRepository
import com.lamboorg.calendar.ui.AppViewModel
import com.lamboorg.calendar.ui.Fmt
import com.lamboorg.calendar.ui.components.Labeled
import com.lamboorg.calendar.ui.components.PlainField
import com.lamboorg.calendar.ui.components.TextAction
import com.lamboorg.calendar.ui.theme.L
import com.lamboorg.calendar.ui.theme.Michroma
import java.time.LocalDate

/** The home screen: every project with its progress, plus Inbox and All tasks. */
@Composable
fun ProjectsScreen(vm: AppViewModel, snackbar: SnackbarHostState, onOpenAll: () -> Unit) {
    val c = L.colors
    val projects by vm.projects.collectAsStateWithLifecycle()
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf<String?>(null) } // project uuid or INBOX
    var editing by remember { mutableStateOf<ProjectEntity?>(null) }
    var creating by remember { mutableStateOf(false) }

    open?.let { id ->
        BackHandler { open = null }
        val scope = if (id == INBOX) TaskScope.Inbox else TaskScope.Project(id)
        TasksScreen(vm, snackbar, scope, onBack = { open = null })
        return
    }

    val known = projects.map { it.uuid }.toSet()
    val byProject = tasks.groupBy { if (it.projectId != null && it.projectId in known) it.projectId else INBOX }
    val endOfToday = LocalDate.now().plusDays(1).atStartOfDay(Fmt.zone).toInstant().toEpochMilli()

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 110.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("PROJECTS", fontFamily = Michroma, fontSize = 17.sp, letterSpacing = 1.sp, color = c.text, modifier = Modifier.weight(1f))
                    val openCount = tasks.count { !it.done }
                    Text("$openCount open", color = c.text3, fontSize = 13.sp)
                }
            }
            item(key = "all") {
                ProjectCard(
                    name = "All tasks", color = c.accent, icon = Icons.Rounded.TaskAlt,
                    tasks = tasks, endOfToday = endOfToday, onClick = onOpenAll, onLongClick = null,
                )
            }
            item(key = "inbox") {
                ProjectCard(
                    name = "Inbox", color = Color(0xFF8E8E93), icon = Icons.Rounded.Inbox,
                    tasks = byProject[INBOX].orEmpty(), endOfToday = endOfToday, onClick = { open = INBOX }, onLongClick = null,
                )
            }
            if (projects.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No projects yet", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("Group your to-dos (Uni, Gym, Preply, Lamboorg…) and watch the bars fill up.", color = c.text3, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            } else item {
                Text("YOUR PROJECTS", color = c.text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp))
            }
            items(projects, key = { it.uuid }) { p ->
                ProjectCard(
                    name = p.name, color = Color(p.color), icon = null,
                    tasks = byProject[p.uuid].orEmpty(), endOfToday = endOfToday,
                    onClick = { open = p.uuid }, onLongClick = { editing = p },
                )
            }
            if (projects.isNotEmpty()) item {
                Text("Long-press a project to rename, recolor or delete it.", color = c.text3, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, top = 10.dp))
            }
        }

        // ---- new project button
        Box(Modifier.align(Alignment.BottomEnd).padding(18.dp)) {
            Labeled("New project") {
                Box(
                    Modifier
                        .size(58.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(c.accent)
                        .background(Brush.verticalGradient(0f to Color.White.copy(alpha = if (c.isDark) 0.35f else 0.16f), 0.5f to Color.Transparent))
                        .combinedClickable(onClick = { creating = true }),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Add, "New project", tint = c.onAccent, modifier = Modifier.size(28.dp)) }
            }
        }
    }

    if (creating) ProjectDialog(null, onSave = { name, color -> vm.addProject(name, color); creating = false }, onDelete = null, onDismiss = { creating = false })
    editing?.let { p ->
        ProjectDialog(
            p,
            onSave = { name, color -> vm.updateProject(p.copy(name = name.trim(), color = color)); editing = null },
            onDelete = { vm.deleteProject(p.uuid); editing = null },
            onDismiss = { editing = null },
        )
    }
}

private const val INBOX = "__inbox__"

@Composable
private fun ProjectCard(
    name: String,
    color: Color,
    icon: ImageVector?,
    tasks: List<TaskEntity>,
    endOfToday: Long,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    val c = L.colors
    val done = tasks.count { it.done }
    val dueToday = tasks.count { !it.done && it.dueUtc != null && it.dueUtc < endOfToday }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.sunken)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, tint = color, modifier = Modifier.size(20.dp))
            else Box(Modifier.size(12.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(10.dp))
            Text(name, color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (dueToday > 0) {
                Text(
                    "$dueToday due", color = c.danger, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(c.danger.copy(alpha = 0.12f)).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        if (tasks.isEmpty()) Text("No tasks yet", color = c.text3, fontSize = 12.sp)
        else ProgressLine(done, tasks.size, if (icon != null && color == c.accent) c.accent else color)
    }
}

@Composable
private fun ProjectDialog(project: ProjectEntity?, onSave: (String, Int) -> Unit, onDelete: (() -> Unit)?, onDismiss: () -> Unit) {
    val c = L.colors
    var name by remember { mutableStateOf(project?.name.orEmpty()) }
    var color by remember { mutableStateOf(project?.color ?: TaskRepository.PROJECT_COLORS.random()) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.page,
        title = { Text(if (project == null) "New project" else "Edit project") },
        text = {
            Column {
                PlainField(name, { name = it }, "Name (e.g. Uni, Gym, Preply)")
                Spacer(Modifier.height(14.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (col in TaskRepository.PROJECT_COLORS) {
                        Box(
                            Modifier.size(30.dp).clip(CircleShape).background(Color(col)).combinedClickable(onClick = { color = col }),
                            contentAlignment = Alignment.Center,
                        ) { if (col == color) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(18.dp)) }
                    }
                }
                if (onDelete != null) {
                    Spacer(Modifier.height(14.dp))
                    if (!confirmDelete) TextAction("Delete project", { confirmDelete = true }, color = c.danger)
                    else Column {
                        Text("Delete it? Its tasks move to the Inbox.", color = c.text2, fontSize = 13.sp)
                        TextAction("Yes, delete", onDelete, color = c.danger)
                    }
                }
            }
        },
        confirmButton = { TextAction(if (project == null) "Create" else "Save", { if (name.isNotBlank()) onSave(name, color) }) },
        dismissButton = { TextAction("Cancel", onDismiss) },
    )
}
