package com.lamboorg.calendar.tasks.sync

import com.lamboorg.calendar.data.SyncedSettings
import com.lamboorg.calendar.data.db.EventMetaEntity
import com.lamboorg.calendar.data.db.ProjectEntity
import com.lamboorg.calendar.data.db.TaskEntity
import com.lamboorg.calendar.data.db.TimeEntryEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One to-do as stored in the encrypted sync file (see docs/SYNC_FORMAT.md). */
@Serializable
data class TaskDto(
    val uuid: String,
    val title: String,
    val notes: String = "",
    val dueUtc: Long? = null,
    val dueHasTime: Boolean = false,
    val remindAtUtc: Long? = null,
    val done: Boolean = false,
    val doneAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val doneChangedAt: Long,
    val deleted: Boolean = false,
    val deletedAt: Long? = null,
    val projectId: String? = null,
    val urgent: Boolean = false,
) {
    fun toEntity() = TaskEntity(uuid, title, notes, dueUtc, dueHasTime, remindAtUtc, done, doneAt, createdAt, updatedAt, doneChangedAt, deleted, deletedAt, projectId, urgent)

    companion object {
        fun of(t: TaskEntity) = TaskDto(t.uuid, t.title, t.notes, t.dueUtc, t.dueHasTime, t.remindAtUtc, t.done, t.doneAt, t.createdAt, t.updatedAt, t.doneChangedAt, t.deleted, t.deletedAt, t.projectId, t.urgent)
    }
}

/** One stretch of work on a task (format v2). */
@Serializable
data class TimeEntryDto(
    val uuid: String,
    val taskUuid: String,
    val startUtc: Long,
    val endUtc: Long? = null,
    val updatedAt: Long = 0,
    val deleted: Boolean = false,
    val deletedAt: Long? = null,
) {
    fun toEntity() = TimeEntryEntity(uuid, taskUuid, startUtc, endUtc, updatedAt, deleted, deletedAt)

    companion object {
        fun of(e: TimeEntryEntity) = TimeEntryDto(e.uuid, e.taskUuid, e.startUtc, e.endUtc, e.updatedAt, e.deleted, e.deletedAt)
    }
}

/** Our reminder settings for one calendar event, by iCal UID (format v2). */
@Serializable
data class EventMetaDto(
    val key: String,
    val reminders: List<Int>? = null,
    val urgent: Boolean = false,
    val updatedAt: Long = 0,
) {
    fun toEntity() = EventMetaEntity(key, reminders?.joinToString(","), urgent, updatedAt)

    companion object {
        fun of(m: EventMetaEntity) = EventMetaDto(m.key, m.reminderList(), m.urgent, m.updatedAt)
    }
}

/** Settings shared by all devices (format v2). */
@Serializable
data class SettingsDto(
    val defaultTaskReminder: Int? = 0,
    val defaultEventReminder: List<Int>? = null,
    val snoozeMinutes: Int = 10,
    val updatedAt: Long = 0,
) {
    fun toSettings() = SyncedSettings(defaultTaskReminder, defaultEventReminder, snoozeMinutes, updatedAt)

    companion object {
        fun of(s: SyncedSettings) = SettingsDto(s.defaultTaskReminder, s.defaultEventReminder, s.snoozeMinutes, s.updatedAt)
    }
}

@Serializable
data class ProjectDto(
    val uuid: String,
    val name: String,
    val color: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val sortOrder: Long = createdAt,
    val archived: Boolean = false,
    val deleted: Boolean = false,
    val deletedAt: Long? = null,
) {
    fun toEntity() = ProjectEntity(uuid, name, color, createdAt, updatedAt, sortOrder, archived, deleted, deletedAt)

    companion object {
        fun of(p: ProjectEntity) = ProjectDto(p.uuid, p.name, p.color, p.createdAt, p.updatedAt, p.sortOrder, p.archived, p.deleted, p.deletedAt)
    }
}

@Serializable
data class TaskDoc(
    val format: String = "lamboorg-tasks",
    val version: Int = 1,
    val writtenBy: String = "",
    val writtenAt: Long = 0,
    val tasks: List<TaskDto> = emptyList(),
    val projects: List<ProjectDto> = emptyList(),
    val timeEntries: List<TimeEntryDto> = emptyList(),
    val eventMeta: List<EventMetaDto> = emptyList(),
    val settings: SettingsDto? = null,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun decode(bytes: ByteArray): TaskDoc = json.decodeFromString(serializer(), String(bytes, Charsets.UTF_8))
        fun encode(doc: TaskDoc): ByteArray = json.encodeToString(serializer(), doc).toByteArray(Charsets.UTF_8)
    }
}

/**
 * Merges to-dos from two devices without ever overwriting blindly:
 * matched by UUID; title/notes/due/reminder/deletion take the most recent edit,
 * the done checkbox takes its own most recent change, so ticking a task on the
 * phone and renaming it on the laptop both survive.
 */
object TaskMerge {
    /** Tombstones older than this are dropped (deleted tasks don't come back after that). */
    const val TOMBSTONE_TTL_MS = 90L * 86_400_000L

    class Result(
        val merged: List<TaskEntity>,
        /** Tasks whose local row must be updated. */
        val localChanges: List<TaskEntity>,
        /** True when the other side is missing something we have. */
        val remoteNeedsUpdate: Boolean,
    )

    fun mergeOne(a: TaskEntity, b: TaskEntity): TaskEntity {
        val content = when {
            a.updatedAt != b.updatedAt -> if (a.updatedAt > b.updatedAt) a else b
            // Same timestamp, different content: pick deterministically so every device agrees.
            else -> if (tieKey(a) >= tieKey(b)) a else b
        }
        val doneSource = when {
            a.doneChangedAt != b.doneChangedAt -> if (a.doneChangedAt > b.doneChangedAt) a else b
            else -> content
        }
        return content.copy(
            done = doneSource.done,
            doneAt = doneSource.doneAt,
            doneChangedAt = maxOf(a.doneChangedAt, b.doneChangedAt),
            createdAt = minOf(a.createdAt, b.createdAt),
        )
    }

    private fun tieKey(t: TaskEntity) = listOf(t.deleted, t.title, t.notes, t.dueUtc, t.dueHasTime, t.remindAtUtc, t.projectId, t.urgent).joinToString("\u0000")

    class Lww<T>(val merged: List<T>, val localChanges: List<T>, val remoteNeedsUpdate: Boolean)

    /** Most recent edit wins per record; ties broken the same way on every device. */
    private fun <T> lww(local: List<T>, remote: List<T>, id: (T) -> String, updated: (T) -> Long, tie: (T) -> String, expired: (T) -> Boolean): Lww<T> {
        val l = local.associateBy(id)
        val r = remote.associateBy(id)
        val merged = ArrayList<T>()
        val localChanges = ArrayList<T>()
        var remoteNeedsUpdate = false
        for (key in l.keys + r.keys) {
            val a = l[key]
            val b = r[key]
            val m = when {
                a != null && b != null -> when {
                    updated(a) != updated(b) -> if (updated(a) > updated(b)) a else b
                    else -> if (tie(a) >= tie(b)) a else b
                }
                a != null -> a
                else -> b!!
            }
            if (expired(m)) {
                if (b != null) remoteNeedsUpdate = true
                continue
            }
            merged += m
            if (a != m) localChanges += m
            if (b != m) remoteNeedsUpdate = true
        }
        return Lww(merged, localChanges, remoteNeedsUpdate)
    }

    fun mergeTimeEntries(local: List<TimeEntryEntity>, remote: List<TimeEntryEntity>, now: Long = System.currentTimeMillis()) =
        lww(local, remote, { it.uuid }, { it.updatedAt }, { listOf(it.deleted, it.taskUuid, it.startUtc, it.endUtc).joinToString("\u0000") }) {
            it.deleted && (it.deletedAt ?: it.updatedAt) < now - TOMBSTONE_TTL_MS
        }

    fun mergeEventMeta(local: List<EventMetaEntity>, remote: List<EventMetaEntity>) =
        lww(local, remote, { it.key }, { it.updatedAt }, { listOf(it.urgent, it.reminderList()?.joinToString(",")).joinToString("\u0000") }) { false }

    class SettingsResult(val merged: SyncedSettings, val localChanged: Boolean, val remoteNeedsUpdate: Boolean)

    fun mergeSettings(local: SyncedSettings, remote: SyncedSettings?): SettingsResult {
        if (remote == null) return SettingsResult(local, false, local.updatedAt > 0)
        val pick = when {
            local.updatedAt != remote.updatedAt -> if (local.updatedAt > remote.updatedAt) local else remote
            else -> if (local.tieKey() >= remote.tieKey()) local else remote
        }
        fun differs(a: SyncedSettings, b: SyncedSettings) = a.updatedAt != b.updatedAt || a.tieKey() != b.tieKey()
        return SettingsResult(pick, differs(pick, local), differs(pick, remote))
    }

    /** Projects: the most recent edit wins (name, color, order, archived, deleted). */
    fun mergeProjects(local: List<ProjectEntity>, remote: List<ProjectEntity>, now: Long = System.currentTimeMillis()): ProjectResult {
        val l = local.associateBy { it.uuid }
        val r = remote.associateBy { it.uuid }
        val merged = ArrayList<ProjectEntity>()
        val localChanges = ArrayList<ProjectEntity>()
        var remoteNeedsUpdate = false
        for (uuid in l.keys + r.keys) {
            val a = l[uuid]
            val b = r[uuid]
            val m = when {
                a != null && b != null -> when {
                    a.updatedAt != b.updatedAt -> if (a.updatedAt > b.updatedAt) a else b
                    else -> if (listOf(a.deleted, a.name, a.color, a.archived, a.sortOrder).joinToString("\u0000") >= listOf(b.deleted, b.name, b.color, b.archived, b.sortOrder).joinToString("\u0000")) a else b
                }.copy(createdAt = minOf(a.createdAt, b.createdAt))
                a != null -> a
                else -> b!!
            }
            if (m.deleted && (m.deletedAt ?: m.updatedAt) < now - TOMBSTONE_TTL_MS) {
                if (b != null) remoteNeedsUpdate = true
                continue
            }
            merged += m
            if (a != m) localChanges += m
            if (b != m) remoteNeedsUpdate = true
        }
        return ProjectResult(merged, localChanges, remoteNeedsUpdate)
    }

    class ProjectResult(val merged: List<ProjectEntity>, val localChanges: List<ProjectEntity>, val remoteNeedsUpdate: Boolean)

    fun merge(local: List<TaskEntity>, remote: List<TaskEntity>, now: Long = System.currentTimeMillis()): Result {
        val localMap = local.associateBy { it.uuid }
        val remoteMap = remote.associateBy { it.uuid }
        val merged = ArrayList<TaskEntity>()
        val localChanges = ArrayList<TaskEntity>()
        var remoteNeedsUpdate = false
        for (uuid in (localMap.keys + remoteMap.keys)) {
            val l = localMap[uuid]
            val r = remoteMap[uuid]
            val m = when {
                l != null && r != null -> mergeOne(l, r)
                l != null -> l
                else -> r!!
            }
            val expired = m.deleted && (m.deletedAt ?: m.updatedAt) < now - TOMBSTONE_TTL_MS
            if (expired) {
                if (r != null) remoteNeedsUpdate = true
                continue
            }
            merged += m
            if (l != m) localChanges += m
            if (r != m) remoteNeedsUpdate = true
        }
        return Result(merged, localChanges, remoteNeedsUpdate)
    }
}
