package com.lamboorg.calendar.tasks

import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.data.db.ProjectEntity
import com.lamboorg.calendar.data.db.TaskEntity
import java.util.UUID

class TaskRepository(private val g: AppGraph) {
    private val dao get() = g.db.tasks()

    suspend fun add(title: String, dueUtc: Long?, dueHasTime: Boolean, remindAtUtc: Long?, notes: String = "", projectId: String? = null): TaskEntity {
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
        )
        dao.upsert(t)
        g.onDataChanged(tasksChanged = true)
        return t
    }

    suspend fun update(t: TaskEntity) {
        dao.upsert(t.copy(updatedAt = System.currentTimeMillis()))
        g.onDataChanged(tasksChanged = true)
    }

    suspend fun setDone(uuid: String, done: Boolean) {
        val t = dao.get(uuid) ?: return
        val now = System.currentTimeMillis()
        dao.upsert(t.copy(done = done, doneAt = if (done) now else null, doneChangedAt = now))
        g.onDataChanged(tasksChanged = true)
    }

    /** Soft delete: the tombstone lets other devices learn about the deletion when syncing. */
    suspend fun delete(uuid: String) {
        val t = dao.get(uuid) ?: return
        val now = System.currentTimeMillis()
        dao.upsert(t.copy(deleted = true, deletedAt = now, updatedAt = now))
        g.onDataChanged(tasksChanged = true)
    }

    suspend fun restore(uuid: String) {
        val t = dao.get(uuid) ?: return
        dao.upsert(t.copy(deleted = false, deletedAt = null, updatedAt = System.currentTimeMillis()))
        g.onDataChanged(tasksChanged = true)
    }

    suspend fun snoozeReminder(uuid: String, at: Long) {
        val t = dao.get(uuid) ?: return
        dao.upsert(t.copy(remindAtUtc = at, updatedAt = System.currentTimeMillis()))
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
        dao.upsert(t.copy(projectId = projectId, updatedAt = System.currentTimeMillis()))
        g.onDataChanged(tasksChanged = true)
    }

    companion object {
        val PROJECT_COLORS = listOf(0xFFE11D2E, 0xFFFF8A00, 0xFFF5C400, 0xFF2BB673, 0xFF14B8A6, 0xFF3D9BFF, 0xFF7C5CFF, 0xFFE040A0, 0xFF8E8E93).map { it.toInt() }
    }
}
