package com.lamboorg.calendar.tasks

import com.lamboorg.calendar.data.db.EventMetaEntity
import com.lamboorg.calendar.data.db.TimeEntryEntity
import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.data.db.ProjectEntity
import com.lamboorg.calendar.data.db.TaskEntity
import java.util.UUID

class TaskRepository(private val g: AppGraph) {
    private val dao get() = g.db.tasks()

    /** Reminder time for a due date from the synced default ("at due time", "15 min before", none). */
    fun defaultRemind(dueUtc: Long?): Long? {
        val m = g.prefs.synced.value.defaultTaskReminder ?: return null
        val at = (dueUtc ?: return null) - m * 60_000L
        return at.takeIf { it > System.currentTimeMillis() }
    }

    suspend fun add(title: String, dueUtc: Long?, dueHasTime: Boolean, remindAtUtc: Long?, notes: String = "", projectId: String? = null, urgent: Boolean = false): TaskEntity {
        val now = System.currentTimeMillis()
        val t = TaskEntity(
            uuid = UUID.randomUUID().toString(),
            title = title.trim(),
            notes = notes,
            dueUtc = dueUtc,
            dueHasTime = dueHasTime,
            remindAtUtc = remindAtUtc,
            createdAt = now,
            updatedAt = now,
            doneChangedAt = now,
            projectId = projectId,
            urgent = urgent,
        )
        dao.upsert(t)
        g.onDataChanged(tasksChanged = true)
        return t
    }

    /**
     * Timestamp for an edit: now, but always later than the previous one, so a newer change wins
     * the merge even when another device's clock runs ahead.
     */
    private fun after(previous: Long) = maxOf(System.currentTimeMillis(), previous + 1)

    suspend fun update(t: TaskEntity) {
        dao.upsert(t.copy(updatedAt = after(t.updatedAt)))
        g.onDataChanged(tasksChanged = true)
    }

    suspend fun setDone(uuid: String, done: Boolean) {
        val t = dao.get(uuid) ?: return
        val now = System.currentTimeMillis()
        dao.upsert(t.copy(done = done, doneAt = if (done) now else null, doneChangedAt = after(t.doneChangedAt)))
        if (done) stopTimer(uuid, notify = false)
        g.onDataChanged(tasksChanged = true)
    }

    /** Soft delete: the tombstone lets other devices learn about the deletion when syncing. */
    suspend fun delete(uuid: String) {
        val t = dao.get(uuid) ?: return
        val now = System.currentTimeMillis()
        dao.upsert(t.copy(deleted = true, deletedAt = now, updatedAt = after(t.updatedAt)))
        stopTimer(uuid, notify = false)
        g.onDataChanged(tasksChanged = true)
    }

    // ---- timer ---------------------------------------------------------------------
    private val entries get() = g.db.timeEntries()

    /** Starts working on a task; a timer running on another task stops (one at a time). */
    suspend fun startTimer(uuid: String) {
        val now = System.currentTimeMillis()
        val cur = entries.running()
        if (cur?.taskUuid == uuid) return
        if (cur != null) entries.upsert(cur.copy(endUtc = now, updatedAt = now))
        entries.upsert(TimeEntryEntity(UUID.randomUUID().toString(), uuid, now, null, now))
        g.onDataChanged(tasksChanged = true)
    }

    suspend fun stopTimer(uuid: String? = null, notify: Boolean = true) {
        val cur = entries.running() ?: return
        if (uuid != null && cur.taskUuid != uuid) return
        val now = System.currentTimeMillis()
        // Under 20 seconds is a misclick, not work.
        entries.upsert(if (now - cur.startUtc < 20_000) cur.copy(endUtc = now, updatedAt = now, deleted = true, deletedAt = now) else cur.copy(endUtc = now, updatedAt = now))
        if (notify) g.onDataChanged(tasksChanged = true)
    }

    suspend fun deleteEntry(uuid: String) {
        val e = entries.get(uuid) ?: return
        val now = System.currentTimeMillis()
        entries.upsert(e.copy(deleted = true, deletedAt = now, updatedAt = now))
        g.onDataChanged(tasksChanged = true)
    }

    // ---- per-event reminders (any calendar, read-only too) ---------------------------

    suspend fun setEventMeta(uid: String, reminders: List<Int>?, urgent: Boolean) {
        val csv = reminders?.distinct()?.sorted()?.joinToString(",")
        g.db.eventMeta().upsert(EventMetaEntity(uid, csv, urgent, System.currentTimeMillis()))
        g.onDataChanged(tasksChanged = true)
    }

    fun updateSynced(block: (com.lamboorg.calendar.data.SyncedSettings) -> com.lamboorg.calendar.data.SyncedSettings) {
        g.prefs.editSynced(block)
        g.onDataChanged(tasksChanged = true)
    }

    suspend fun restore(uuid: String) {
        val t = dao.get(uuid) ?: return
        dao.upsert(t.copy(deleted = false, deletedAt = null, updatedAt = after(t.updatedAt)))
        g.onDataChanged(tasksChanged = true)
    }

    suspend fun snoozeReminder(uuid: String, at: Long) {
        val t = dao.get(uuid) ?: return
        dao.upsert(t.copy(remindAtUtc = at, updatedAt = after(t.updatedAt)))
        g.onDataChanged(tasksChanged = true)
    }

    // ---- projects ------------------------------------------------------------------
    private val projects get() = g.db.projects()

    suspend fun addProject(name: String, color: Int): ProjectEntity {
        val now = System.currentTimeMillis()
        val p = ProjectEntity(uuid = UUID.randomUUID().toString(), name = name.trim(), color = color, createdAt = now, updatedAt = now)
        projects.upsert(p)
        g.onDataChanged(tasksChanged = true)
        return p
    }

    suspend fun updateProject(p: ProjectEntity) {
        projects.upsert(p.copy(updatedAt = System.currentTimeMillis()))
        g.onDataChanged(tasksChanged = true)
    }

    /** Deletes a project; its tasks move to the Inbox (nothing is lost). */
    suspend fun deleteProject(uuid: String) {
        val p = projects.get(uuid) ?: return
        val now = System.currentTimeMillis()
        projects.upsert(p.copy(deleted = true, deletedAt = now, updatedAt = now))
        val moved = dao.allIncludingDeleted().filter { it.projectId == uuid }.map { it.copy(projectId = null, updatedAt = now) }
        if (moved.isNotEmpty()) dao.upsertAll(moved)
        g.onDataChanged(tasksChanged = true)
    }

    suspend fun moveTask(uuid: String, projectId: String?) {
        val t = dao.get(uuid) ?: return
        dao.upsert(t.copy(projectId = projectId, updatedAt = after(t.updatedAt)))
        g.onDataChanged(tasksChanged = true)
    }

    companion object {
        val PROJECT_COLORS = listOf(0xFFE11D2E, 0xFFFF8A00, 0xFFF5C400, 0xFF2BB673, 0xFF14B8A6, 0xFF3D9BFF, 0xFF7C5CFF, 0xFFE040A0, 0xFF8E8E93).map { it.toInt() }
    }
}
