package com.lamboorg.calendar.calendar

import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.data.db.CalendarEntity
import com.lamboorg.calendar.data.db.EventEntity
import com.lamboorg.calendar.data.db.Pending
import com.lamboorg.calendar.data.db.Source
import com.lamboorg.calendar.ical.Component
import com.lamboorg.calendar.ical.ICal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.time.Duration
import java.time.ZoneId
import java.util.UUID

/**
 * Read-only calendars from an iCalendar link, e.g. Proton Calendar's "Share with anyone"
 * link. No sign-in: events are fetched from the link, shown, mirrored to the phone calendar
 * and get Lamboorg reminders. The link itself is a secret and is kept in the encrypted store.
 */
class IcsCalendars(private val g: AppGraph) {
    private val lock = Mutex()

    private fun urlKey(calId: String) = "icsurl:$calId"

    suspend fun add(name: String, url: String): CalendarEntity {
        val clean = url.trim().replace("webcal://", "https://")
        require(clean.startsWith("https://")) { "The link has to start with https://" }
        val id = "ics:" + UUID.randomUUID().toString()
        val cal = CalendarEntity(
            id = id,
            source = Source.ICS,
            remoteId = null,
            name = name.trim().ifEmpty { "Calendar link" },
            color = COLORS[(g.db.calendars().all().size) % COLORS.size],
            writable = false,
            defaultPartDay = g.prefs.current.defaultReminderMin.toString(),
            defaultFullDay = "-540",
            sortOrder = 50,
        )
        g.secure.put(urlKey(id), clean)
        try {
            refresh(cal)
        } catch (e: Exception) {
            g.secure.put(urlKey(id), null)
            throw e
        }
        g.db.calendars().upsert(cal)
        g.onDataChanged()
        return cal
    }

    suspend fun remove(calId: String) {
        g.db.events().deleteByCalendar(calId)
        g.db.calendars().delete(calId)
        g.secure.put(urlKey(calId), null)
        g.onDataChanged()
    }

    suspend fun refreshAll(): Result<Unit> = lock.withLock {
        val errors = ArrayList<String>()
        for (cal in g.db.calendars().all().filter { it.source == Source.ICS }) {
            runCatching { refresh(cal) }.onFailure { errors += "${cal.name}: ${it.message}" }
        }
        if (errors.isEmpty()) Result.success(Unit) else Result.failure(IOException(errors.joinToString("\n")))
    }

    private suspend fun refresh(cal: CalendarEntity) {
        val url = g.secure.get(urlKey(cal.id)) ?: throw IOException("Link missing; remove and add the calendar again")
        val text = withContext(Dispatchers.IO) {
            g.api.http.newCall(Request.Builder().url(url).header("Accept", "text/calendar").build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException(if (r.code == 404 || r.code == 410) "The link no longer works (was it deleted in Proton?)" else "Link answered ${r.code}")
                r.body?.string().orEmpty()
            }
        }
        val root = ICal.parse(text).firstOrNull { it.name == "VCALENDAR" } ?: throw IOException("That link isn't a calendar")
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val events = root.children.filter { it.name == "VEVENT" }.mapNotNull { toEntity(cal.id, it, zone, now) }
        val existing = g.db.events().byCalendar(cal.id).map { it.id }.toSet()
        val keep = events.map { it.id }.toSet()
        g.db.events().upsertAll(events)
        val gone = (existing - keep).toList()
        if (gone.isNotEmpty()) g.db.events().deleteIds(gone)
    }

    private fun toEntity(calId: String, ev: Component, zone: ZoneId, now: Long): EventEntity? {
        val uid = ev.text("UID") ?: return null
        val start = ICal.parseTime(ev.first("DTSTART"), zone) ?: return null
        val end = ICal.parseTime(ev.first("DTEND"), start.zone)
            ?: ev.text("DURATION")?.let { d -> runCatching { start.copy(instant = start.instant.plus(Duration.parse(d))) }.getOrNull() }
            ?: start.copy(instant = start.instant.plus(if (start.allDay) Duration.ofDays(1) else Duration.ZERO))
        val recurrenceId = ICal.parseTime(ev.first("RECURRENCE-ID"), start.zone)?.instant?.toEpochMilli()
        return EventEntity(
            id = "$calId|$uid|${recurrenceId ?: ""}",
            calendarId = calId,
            uid = uid,
            title = ev.text("SUMMARY").orEmpty(),
            location = ev.text("LOCATION").orEmpty(),
            description = ev.text("DESCRIPTION").orEmpty(),
            allDay = start.allDay,
            startUtc = start.instant.toEpochMilli(),
            endUtc = end.instant.toEpochMilli(),
            timeZone = if (start.allDay) "UTC" else start.zone.id,
            rrule = ev.first("RRULE")?.value,
            exdates = ICal.parseTimeList(ev.all("EXDATE"), start.zone).map { it.instant.toEpochMilli() }.distinct().joinToString(","),
            recurrenceId = recurrenceId,
            reminders = null,
            status = ev.first("STATUS")?.value ?: "CONFIRMED",
            createdUtc = now,
            pending = Pending.NONE,
            updatedAt = now,
            editable = false,
        )
    }

    companion object {
        private val COLORS = listOf(0xFF7C5CFF, 0xFF3D9BFF, 0xFF2BB673, 0xFFFF9F1C, 0xFFE5484D, 0xFFB46CFF).map { it.toInt() }
    }
}
