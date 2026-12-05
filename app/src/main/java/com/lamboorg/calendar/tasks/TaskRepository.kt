package com.lamboorg.calendar.tasks

import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.data.db.TaskEntity
import java.util.UUID

class TaskRepository(private val g: AppGraph) {
    private val dao get() = g.db.tasks()

    suspend fun add(title: String, dueUtc: Long?, dueHasTime: Boolean, remindAtUtc: Long?, notes: String = ""): TaskEntity {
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
}
