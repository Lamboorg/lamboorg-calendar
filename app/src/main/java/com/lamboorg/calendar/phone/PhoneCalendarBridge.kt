package com.lamboorg.calendar.phone

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.core.content.ContextCompat
import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.data.db.EventEntity
import com.lamboorg.calendar.data.db.Pending
import com.lamboorg.calendar.ical.ICal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.TimeZone

/**
 * Mirrors decrypted events into the phone's own calendar (CalendarContract), so
 * they show up in any calendar app and widget. One-way and read-only there:
 * edits happen in Lamboorg, and reminders come from Lamboorg (no double alerts).
 */
class PhoneCalendarBridge(private val g: AppGraph) {
    private val lock = Mutex()
    private val _status = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** Short summary of the last mirror run, shown in Settings. */
    val status: kotlinx.coroutines.flow.StateFlow<String?> = _status
    private val resolver get() = g.context.contentResolver

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(g.context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(g.context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun asSync(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, ACCOUNT)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
        .build()

    @Volatile private var mirrored = 0
    @Volatile private var failed = 0

    private data class PhoneCal(val id: Long, val appId: String, val name: String?, val color: Int)

    private fun phoneCalendars(): List<PhoneCal> {
        val out = ArrayList<PhoneCal>()
        resolver.query(
            Calendars.CONTENT_URI,
            arrayOf(Calendars._ID, Calendars._SYNC_ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.CALENDAR_COLOR),
            "${Calendars.ACCOUNT_NAME} = ? AND ${Calendars.ACCOUNT_TYPE} = ?",
            arrayOf(ACCOUNT, CalendarContract.ACCOUNT_TYPE_LOCAL),
            null,
        )?.use { c ->
            while (c.moveToNext()) out += PhoneCal(c.getLong(0), c.getString(1) ?: "", c.getString(2), c.getInt(3))
        }
        return out
    }

    suspend fun sync() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!hasPermission()) { _status.value = "Calendar permission missing"; return@withLock }
            mirrored = 0
            failed = 0
            // Every visible calendar is mirrored: Proton, calendar links and the on-phone one.
            val calendars = g.db.calendars().all().filter { it.visible }
            val phone = phoneCalendars().associateBy { it.appId }.toMutableMap()

            // Calendars: create / update / remove.
            for (cal in calendars) {
                val name = "Lamboorg · ${cal.name}"
                val existing = phone[cal.id]
                if (existing == null) {
                    val v = ContentValues().apply {
                        put(Calendars.ACCOUNT_NAME, ACCOUNT)
                        put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
                        put(Calendars.NAME, cal.id)
                        put(Calendars._SYNC_ID, cal.id)
                        put(Calendars.CALENDAR_DISPLAY_NAME, name)
                        put(Calendars.CALENDAR_COLOR, cal.color)
                        put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_READ)
                        put(Calendars.OWNER_ACCOUNT, ACCOUNT)
                        put(Calendars.VISIBLE, 1)
                        put(Calendars.SYNC_EVENTS, 1)
                        put(Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().id)
                    }
                    val uri = resolver.insert(asSync(Calendars.CONTENT_URI), v) ?: continue
                    phone[cal.id] = PhoneCal(uri.lastPathSegment?.toLongOrNull() ?: continue, cal.id, name, cal.color)
                } else if (existing.name != name || existing.color != cal.color) {
                    resolver.update(
                        asSync(Uri.withAppendedPath(Calendars.CONTENT_URI, existing.id.toString())),
                        ContentValues().apply {
                            put(Calendars.CALENDAR_DISPLAY_NAME, name)
                            put(Calendars.CALENDAR_COLOR, cal.color)
                        },
                        null, null,
                    )
                }
            }
            val wanted = calendars.map { it.id }.toSet()
            for ((appId, pc) in phone) {
                if (appId !in wanted) resolver.delete(asSync(Uri.withAppendedPath(Calendars.CONTENT_URI, pc.id.toString())), null, null)
            }

            // Events per calendar.
            val events = g.db.events().allVisible().filter { it.pending != Pending.DELETE }.groupBy { it.calendarId }
            for (cal in calendars) {
                val pc = phone[cal.id] ?: continue
                syncEvents(pc.id, events[cal.id].orEmpty())
            }
            val time = java.time.LocalTime.now().withNano(0).withSecond(0)
            _status.value = "$mirrored events in ${calendars.size} calendar${if (calendars.size == 1) "" else "s"}, updated $time" +
                if (failed > 0) " · $failed couldn't be copied" else ""
        }
    }

    private fun syncEvents(phoneCalId: Long, desired: List<EventEntity>) {
        val existing = HashMap<String, Pair<Long, String?>>()
        resolver.query(
            asSync(Events.CONTENT_URI),
            arrayOf(Events._ID, Events._SYNC_ID, Events.SYNC_DATA1),
            "${Events.CALENDAR_ID} = ?",
            arrayOf(phoneCalId.toString()),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val sid = c.getString(1)
                if (sid == null) {
                    // Not ours: shouldn't exist in a read-only mirror, drop it.
                    existing["__orphan_${c.getLong(0)}"] = c.getLong(0) to null
                } else existing[sid] = c.getLong(0) to c.getString(2)
            }
        }
        // Single-occurrence edits replace instances of their series.
        val overrides = desired.filter { it.recurrenceId != null }.groupBy { it.uid }
            .mapValues { (_, l) -> l.mapNotNull { it.recurrenceId } }

        val ops = ArrayList<ContentProviderOperation>()
        val keep = HashSet<String>()
        for (e in desired) {
            val values = valuesFor(phoneCalId, e, overrides[e.uid].orEmpty())
            val hash = values.toString().hashCode().toString()
            values.put(Events.SYNC_DATA1, hash)
            keep += e.id
            val cur = existing[e.id]
            when {
                cur == null -> ops += ContentProviderOperation.newInsert(asSync(Events.CONTENT_URI)).withValues(values).build()
                cur.second != hash -> ops += ContentProviderOperation.newUpdate(asSync(Uri.withAppendedPath(Events.CONTENT_URI, cur.first.toString())))
                    .withValues(values).build()
            }
        }
        for ((sid, cur) in existing) {
            if (sid !in keep) ops += ContentProviderOperation.newDelete(asSync(Uri.withAppendedPath(Events.CONTENT_URI, cur.first.toString()))).build()
        }
        for (chunk in ops.chunked(200)) {
            val ok = runCatching { resolver.applyBatch(CalendarContract.AUTHORITY, ArrayList(chunk)) }.isSuccess
            if (!ok) {
                // One bad event shouldn't block the rest: retry one by one.
                for (op in chunk) if (runCatching { resolver.applyBatch(CalendarContract.AUTHORITY, arrayListOf(op)) }.isFailure) failed++
            }
        }
        mirrored += desired.size
    }

    private fun valuesFor(phoneCalId: Long, e: EventEntity, overrideIds: List<Long>): ContentValues = ContentValues().apply {
        put(Events.CALENDAR_ID, phoneCalId)
        put(Events._SYNC_ID, e.id)
        put(Events.TITLE, e.title)
        put(Events.DESCRIPTION, e.description)
        put(Events.EVENT_LOCATION, e.location)
        put(Events.ALL_DAY, if (e.allDay) 1 else 0)
        put(Events.EVENT_TIMEZONE, if (e.allDay) "UTC" else e.timeZone)
        put(Events.DTSTART, e.startUtc)
        put(Events.HAS_ALARM, 0)
        put(Events.AVAILABILITY, Events.AVAILABILITY_BUSY)
        put(Events.STATUS, if (e.status == "CANCELLED") Events.STATUS_CANCELED else Events.STATUS_CONFIRMED)
        put(Events.GUESTS_CAN_MODIFY, 0)
        e.color?.let { put(Events.EVENT_COLOR, it) }
        val minEnd = if (e.allDay) 86_400_000L else 0L
        val durationMs = maxOf(e.endUtc - e.startUtc, minEnd)
        if (e.rrule != null && e.recurrenceId == null) {
            put(Events.RRULE, e.rrule)
            put(Events.DURATION, if (e.allDay) "P${maxOf(1, durationMs / 86_400_000L)}D" else "P${durationMs / 1000}S")
            putNull(Events.DTEND)
            val ex = (e.exdates.split(',').mapNotNull { it.trim().toLongOrNull() } + overrideIds).distinct()
            if (ex.isNotEmpty()) put(Events.EXDATE, ex.joinToString(",") { ICal.formatUtc(Instant.ofEpochMilli(it)) }) else putNull(Events.EXDATE)
        } else {
            put(Events.DTEND, e.startUtc + durationMs)
            putNull(Events.RRULE)
            putNull(Events.DURATION)
            putNull(Events.EXDATE)
        }
    }

    /** Removes the mirrored calendars (when the user turns mirroring off). */
    suspend fun removeAll() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!hasPermission()) return@withLock
            for (pc in phoneCalendars()) {
                resolver.delete(asSync(Uri.withAppendedPath(Calendars.CONTENT_URI, pc.id.toString())), null, null)
            }
            _status.value = null
        }
    }

    companion object {
        const val ACCOUNT = "Lamboorg"
    }
}
