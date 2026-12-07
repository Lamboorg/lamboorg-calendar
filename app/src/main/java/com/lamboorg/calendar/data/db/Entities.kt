package com.lamboorg.calendar.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object Source {
    const val PROTON = "proton"
    const val LOCAL = "local"
    /** Read-only calendar from an iCalendar link (e.g. a Proton share link). */
    const val ICS = "ics"
}

object Pending {
    const val NONE = 0
    const val CREATE = 1
    const val UPDATE = 2
    const val DELETE = 3
}

@Entity(tableName = "calendars")
data class CalendarEntity(
    /** "proton:<remote id>" or "local:<uuid>". */
    @PrimaryKey val id: String,
    val source: String,
    val remoteId: String? = null,
    val name: String,
    val color: Int,
    val visible: Boolean = true,
    val writable: Boolean = true,
    val memberId: String? = null,
    val addressId: String? = null,
    /** Default reminders (minutes before start) for timed / all-day events, comma separated. */
    val defaultPartDay: String = "15",
    val defaultFullDay: String = "",
    val sortOrder: Int = 0,
)

@Entity(
    tableName = "events",
    indices = [Index("calendarId"), Index("startUtc"), Index("uid"), Index(value = ["calendarId", "remoteId"])],
)
data class EventEntity(
    @PrimaryKey val id: String,
    val calendarId: String,
    val remoteId: String? = null,
    val uid: String,
    val title: String,
    val location: String = "",
    val description: String = "",
    val allDay: Boolean = false,
    /** Epoch ms. All-day events use UTC midnight of their date; end is exclusive. */
    val startUtc: Long,
    val endUtc: Long,
    /** IANA zone the event was written in (keeps wall-clock time for recurrences). */
    val timeZone: String = "UTC",
    val rrule: String? = null,
    /** Excluded occurrences, epoch ms, comma separated. */
    val exdates: String = "",
    /** Set on single-occurrence edits of a recurring series (epoch ms of the replaced start). */
    val recurrenceId: Long? = null,
    /** Minutes before start, comma separated. Null = calendar defaults. */
    val reminders: String? = null,
    val status: String = "CONFIRMED",
    val sequence: Int = 0,
    val createdUtc: Long,
    val color: Int? = null,
    val pending: Int = Pending.NONE,
    val updatedAt: Long,
    // ---- Proton round-trip data ----
    val remoteModifyTime: Long = 0,
    val sharedKeyPacket: String? = null,
    val calendarKeyPacket: String? = null,
    /** Decrypted VEVENT bodies as received, so properties we don't model survive edits. */
    val rawSharedSigned: String? = null,
    val rawSharedEncrypted: String? = null,
    val rawCalendarSigned: String? = null,
    val rawCalendarEncrypted: String? = null,
    /** False for events we must not rewrite (invitations, attendees). */
    val editable: Boolean = true,
)

@Entity(tableName = "tasks", indices = [Index("dueUtc"), Index("done"), Index("projectId")])
data class TaskEntity(
    @PrimaryKey val uuid: String,
    val title: String,
    val notes: String = "",
    val dueUtc: Long? = null,
    val dueHasTime: Boolean = false,
    val remindAtUtc: Long? = null,
    val done: Boolean = false,
    val doneAt: Long? = null,
    val createdAt: Long,
    /** Last edit of title/notes/due/reminder. */
    val updatedAt: Long,
    /** Last change of the done flag; merged separately so ticking a box never loses an edit. */
    val doneChangedAt: Long = createdAt,
    val deleted: Boolean = false,
    val deletedAt: Long? = null,
    /** Project the task belongs to; null = Inbox. */
    val projectId: String? = null,
    /** Urgent: its reminder rings as a full-screen alarm. */
    val urgent: Boolean = false,
)

/** One stretch of work on a task (the timer). endUtc null = still running. Synced. */
@Entity(tableName = "time_entries", indices = [Index("taskUuid")])
data class TimeEntryEntity(
    @PrimaryKey val uuid: String,
    val taskUuid: String,
    val startUtc: Long,
    val endUtc: Long? = null,
    val updatedAt: Long,
    val deleted: Boolean = false,
    val deletedAt: Long? = null,
)

/**
 * Our own reminder settings for a calendar event, keyed by its iCal UID: works for read-only
 * calendars too and travels in the sync file. reminders = minutes before start, comma
 * separated; null = the event's / calendar's own.
 */
@Entity(tableName = "event_meta")
data class EventMetaEntity(
    @PrimaryKey val key: String,
    val reminders: String? = null,
    val urgent: Boolean = false,
    val updatedAt: Long,
) {
    fun reminderList(): List<Int>? = reminders?.split(',')?.mapNotNull { it.trim().toIntOrNull() }
}

/** A to-do project; progress = done tasks / all tasks in it. */
@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val uuid: String,
    val name: String,
    val color: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val sortOrder: Long = createdAt,
    val archived: Boolean = false,
    val deleted: Boolean = false,
    val deletedAt: Long? = null,
)

/** A reminder the user snoozed; fires once at [at]. */
@Entity(tableName = "snoozes")
data class SnoozeEntity(
    @PrimaryKey val key: String,
    val title: String,
    val text: String,
    val at: Long,
    val kind: String,
    val refId: String,
    /** Comes back as a full-screen alarm. */
    val urgent: Boolean = false,
)
