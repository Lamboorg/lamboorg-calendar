package com.lamboorg.calendar.tasks.sync

import com.lamboorg.calendar.data.db.TaskEntity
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
) {
    fun toEntity() = TaskEntity(uuid, title, notes, dueUtc, dueHasTime, remindAtUtc, done, doneAt, createdAt, updatedAt, doneChangedAt, deleted, deletedAt)

    companion object {
        fun of(t: TaskEntity) = TaskDto(t.uuid, t.title, t.notes, t.dueUtc, t.dueHasTime, t.remindAtUtc, t.done, t.doneAt, t.createdAt, t.updatedAt, t.doneChangedAt, t.deleted, t.deletedAt)
    }
}

@Serializable
data class TaskDoc(
    val format: String = "lamboorg-tasks",
    val version: Int = 1,
    val writtenBy: String = "",
    val writtenAt: Long = 0,
    val tasks: List<TaskDto> = emptyList(),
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

    private fun tieKey(t: TaskEntity) = listOf(t.deleted, t.title, t.notes, t.dueUtc, t.dueHasTime, t.remindAtUtc).joinToString("\u0000")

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
