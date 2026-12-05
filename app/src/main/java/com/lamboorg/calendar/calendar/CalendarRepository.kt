package com.lamboorg.calendar.calendar

import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.data.db.CalendarEntity
import com.lamboorg.calendar.data.db.EventEntity
import com.lamboorg.calendar.data.db.Pending
import com.lamboorg.calendar.data.db.Source
import com.lamboorg.calendar.proton.ProtonCalendarService
import java.util.UUID

/** What the event editor produces. */
data class EventEdit(
    val id: String?,
    val calendarId: String,
    val title: String,
    val location: String,
    val description: String,
    val allDay: Boolean,
    val startUtc: Long,
    val endUtc: Long,
    val timeZone: String,
    val rrule: String?,
    /** Null = calendar default reminders. */
    val reminders: List<Int>?,
)

class CalendarRepository(private val g: AppGraph) {
    private val db get() = g.db

    suspend fun ensureLocalCalendar() {
        if (db.calendars().get(LOCAL_ID) == null) {
            db.calendars().upsert(
                CalendarEntity(id = LOCAL_ID, source = Source.LOCAL, name = "On this phone", color = 0xFF8E8E93.toInt(), sortOrder = 100),
            )
        }
    }

    suspend fun save(edit: EventEdit): EventEntity {
        val now = System.currentTimeMillis()
        val cal = db.calendars().get(edit.calendarId) ?: error("Unknown calendar")
        val old = edit.id?.let { db.events().get(it) }
        val isProton = cal.source == Source.PROTON

        // Moving between calendars = delete from the old one, create in the new one.
        if (old != null && old.calendarId != edit.calendarId) {
            delete(old.id)
            return save(edit.copy(id = null))
        }
        val timingChanged = old != null && (old.startUtc != edit.startUtc || old.endUtc != edit.endUtc || old.rrule != edit.rrule || old.allDay != edit.allDay)
        val entity = EventEntity(
            id = old?.id ?: UUID.randomUUID().toString(),
            calendarId = edit.calendarId,
            remoteId = old?.remoteId,
            uid = old?.uid ?: if (isProton) ProtonCalendarService.newUid() else UUID.randomUUID().toString() + "@lamboorg",
            title = edit.title.trim(),
            location = edit.location.trim(),
            description = edit.description.trim(),
            allDay = edit.allDay,
            startUtc = edit.startUtc,
            endUtc = maxOf(edit.endUtc, edit.startUtc),
            timeZone = if (edit.allDay) "UTC" else edit.timeZone,
            rrule = edit.rrule?.takeIf { it.isNotBlank() },
            exdates = if (old != null && old.rrule == edit.rrule && !timingChanged) old.exdates else "",
            recurrenceId = old?.recurrenceId,
            reminders = edit.reminders?.joinToString(","),
            status = old?.status ?: "CONFIRMED",
            sequence = (old?.sequence ?: 0) + if (timingChanged) 1 else 0,
            createdUtc = old?.createdUtc ?: now,
            color = old?.color,
            pending = when {
                !isProton -> Pending.NONE
                old == null || old.remoteId == null -> Pending.CREATE
                else -> Pending.UPDATE
            },
            updatedAt = now,
            remoteModifyTime = old?.remoteModifyTime ?: 0,
            sharedKeyPacket = old?.sharedKeyPacket,
            calendarKeyPacket = old?.calendarKeyPacket,
            rawSharedSigned = old?.rawSharedSigned,
            rawSharedEncrypted = old?.rawSharedEncrypted,
            rawCalendarSigned = old?.rawCalendarSigned,
            rawCalendarEncrypted = old?.rawCalendarEncrypted,
            editable = true,
        )
        db.events().upsert(entity)
        g.onDataChanged(pushToServer = isProton)
        return entity
    }

    suspend fun delete(id: String) {
        val e = db.events().get(id) ?: return
        val cal = db.calendars().get(e.calendarId)
        if (cal?.source == Source.PROTON && e.remoteId != null) {
            db.events().upsert(e.copy(pending = Pending.DELETE, updatedAt = System.currentTimeMillis()))
        } else {
            db.events().delete(id)
        }
        g.onDataChanged(pushToServer = cal?.source == Source.PROTON)
    }

    /** Removes one occurrence of a recurring series (EXDATE). */
    suspend fun deleteOccurrence(id: String, occurrenceStart: Long) {
        val e = db.events().get(id) ?: return
        val ex = (e.exdates.split(',').mapNotNull { it.trim().toLongOrNull() } + occurrenceStart).distinct()
        val isProton = db.calendars().get(e.calendarId)?.source == Source.PROTON
        db.events().upsert(
            e.copy(
                exdates = ex.joinToString(","),
                pending = if (isProton && e.remoteId != null) Pending.UPDATE else e.pending,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        g.onDataChanged(pushToServer = isProton)
    }

    suspend fun setVisible(calendarId: String, visible: Boolean) {
        db.calendars().setVisible(calendarId, visible)
        g.onDataChanged()
    }

    companion object {
        const val LOCAL_ID = "local:default"
    }
}
