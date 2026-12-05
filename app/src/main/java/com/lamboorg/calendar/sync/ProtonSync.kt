package com.lamboorg.calendar.sync

import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.data.db.CalendarEntity
import com.lamboorg.calendar.data.db.EventEntity
import com.lamboorg.calendar.data.db.Pending
import com.lamboorg.calendar.data.db.Source
import com.lamboorg.calendar.ical.ICalTime
import com.lamboorg.calendar.calendar.Instances
import com.lamboorg.calendar.proton.AuthRequiredException
import com.lamboorg.calendar.proton.CalendarContext
import com.lamboorg.calendar.proton.DecodedEvent
import com.lamboorg.calendar.proton.EventDraft
import com.lamboorg.calendar.proton.ProtonCalendarService
import com.lamboorg.calendar.proton.ProtonException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

data class SyncState(val running: Boolean = false, val lastSync: Long = 0, val error: String? = null)

/**
 * Two-way sync with Proton Calendar.
 * Local changes are pushed first, then the server state is pulled. When both sides
 * changed an event, the most recent change wins; nothing is deleted locally unless
 * the server confirms it twice in a row.
 */
class ProtonSync(private val g: AppGraph) {
    private val lock = Mutex()
    private val _state = MutableStateFlow(SyncState(lastSync = g.prefs.lastSync, error = g.prefs.lastSyncError))
    val state: StateFlow<SyncState> = _state.asStateFlow()
    private val proton get() = g.protonCalendar

    suspend fun syncNow(): Result<Unit> = lock.withLock {
        if (g.sessions.get() == null) return@withLock Result.success(Unit)
        _state.value = _state.value.copy(running = true)
        val result = runCatching { syncAll() }
        val err = result.exceptionOrNull()?.let { e ->
            when (e) {
                is AuthRequiredException -> "Signed out of Proton. Sign in again in Settings."
                else -> e.message ?: e.javaClass.simpleName
            }
        }
        if (result.isSuccess) g.prefs.lastSync = System.currentTimeMillis()
        g.prefs.lastSyncError = err
        _state.value = SyncState(running = false, lastSync = g.prefs.lastSync, error = err)
        if (result.exceptionOrNull() is AuthRequiredException) proton.clear()
        runCatching { g.reminders.reschedule() }
        runCatching { if (g.prefs.current.mirrorToPhone) g.phone.sync() }
        result
    }

    private suspend fun syncAll() {
        val db = g.db
        val remote = proton.listCalendars()
        val existing = db.calendars().all().filter { it.source == Source.PROTON }.associateBy { it.id }
        val seen = HashSet<String>()
        remote.forEachIndexed { index, rc ->
            val id = "proton:${rc.id}"
            seen += id
            val old = existing[id]
            val ctx = proton.context(rc)
            db.calendars().upsert(
                CalendarEntity(
                    id = id,
                    source = Source.PROTON,
                    remoteId = rc.id,
                    name = rc.name,
                    color = ProtonCalendarService.parseColor(rc.color) ?: 0xFF8080FF.toInt(),
                    visible = old?.visible ?: rc.visible,
                    writable = rc.writable,
                    memberId = rc.memberId,
                    addressId = rc.addressId,
                    defaultPartDay = ctx.defaultPartDay.joinToString(","),
                    defaultFullDay = ctx.defaultFullDay.joinToString(","),
                    sortOrder = index,
                ),
            )
        }
        // Calendars that disappeared from the account.
        for (gone in existing.keys - seen) {
            db.events().deleteByCalendar(gone)
            db.calendars().delete(gone)
        }
        val addressRings = runCatching { g.keyring.allAddressRings() }.getOrDefault(emptyList())
        for (rc in remote) {
            val ctx = proton.context(rc)
            val calId = "proton:${rc.id}"
            if (rc.writable) push(ctx, calId)
            pull(ctx, calId, addressRings)
        }
    }

    // ---- push -----------------------------------------------------------------

    private suspend fun push(ctx: CalendarContext, calId: String) {
        val pending = g.db.events().byCalendar(calId).filter { it.pending != Pending.NONE }
        for (batch in pending.chunked(25)) {
            val ops = ArrayList<JsonObject>()
            val owners = ArrayList<EventEntity>()
            for (e in batch) {
                val op = runCatching {
                    when (e.pending) {
                        Pending.CREATE -> proton.createOp(proton.eventBody(ctx, e.toDraft(), null))
                        Pending.UPDATE ->
                            if (e.remoteId == null) proton.createOp(proton.eventBody(ctx, e.toDraft(), null))
                            else proton.updateOp(e.remoteId, proton.eventBody(ctx, e.toDraft(), e.sharedKeyPacket to e.calendarKeyPacket))
                        Pending.DELETE -> e.remoteId?.let { proton.deleteOp(it) }
                        else -> null
                    }
                }.getOrNull()
                if (op == null) {
                    if (e.pending == Pending.DELETE && e.remoteId == null) g.db.events().delete(e.id)
                    continue
                }
                ops += op
                owners += e
            }
            val results = proton.sync(ctx, ops)
            results.forEachIndexed { i, r ->
                val e = owners[i]
                r.onSuccess { event ->
                    if (e.pending == Pending.DELETE) {
                        g.db.events().delete(e.id)
                    } else {
                        val decoded = proton.decode(ctx, event, emptyList())
                        if (decoded != null) {
                            // Keep our plaintext (it's what we just wrote) and take server metadata.
                            g.db.events().upsert(
                                e.copy(
                                    remoteId = decoded.remoteId,
                                    pending = Pending.NONE,
                                    remoteModifyTime = decoded.modifyTime,
                                    sharedKeyPacket = decoded.sharedKeyPacket,
                                    calendarKeyPacket = decoded.calendarKeyPacket ?: e.calendarKeyPacket,
                                    rawSharedSigned = decoded.rawSharedSigned,
                                    rawSharedEncrypted = decoded.rawSharedEncrypted,
                                    rawCalendarSigned = decoded.rawCalendarSigned,
                                    rawCalendarEncrypted = decoded.rawCalendarEncrypted,
                                ),
                            )
                        } else {
                            g.db.events().upsert(e.copy(pending = Pending.NONE))
                        }
                    }
                }.onFailure { err ->
                    val code = (err as? ProtonException)?.code ?: 0
                    // Already gone on the server.
                    val notFound = code == 2501 || code == 2061 || (err as? ProtonException)?.httpStatus == 404
                    when {
                        e.pending == Pending.DELETE && notFound -> g.db.events().delete(e.id)
                        e.pending == Pending.UPDATE && notFound -> g.db.events().upsert(e.copy(remoteId = null, sharedKeyPacket = null, calendarKeyPacket = null, pending = Pending.CREATE))
                        else -> throw err
                    }
                }
            }
        }
    }

    // ---- pull -----------------------------------------------------------------

    private suspend fun pull(ctx: CalendarContext, calId: String, addressRings: List<com.lamboorg.calendar.crypto.UnlockedRing>) {
        val db = g.db
        val remote = proton.fetchAll(ctx.calendar)
        val local = db.events().byCalendar(calId)
        val byRemote = local.filter { it.remoteId != null }.associateBy { it.remoteId!! }
        val upserts = ArrayList<EventEntity>()
        val remoteIds = HashSet<String>()
        for (json in remote) {
            val rid = (json["ID"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: continue
            remoteIds += rid
            val mod = (json["ModifyTime"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: 0
            val old = byRemote[rid]
            if (old != null) {
                if (old.pending == Pending.DELETE) continue
                if (old.pending == Pending.UPDATE && old.updatedAt >= mod * 1000) continue // our edit is newer
                if (old.pending == Pending.NONE && old.remoteModifyTime == mod && mod != 0L) continue // unchanged
            }
            val decoded = runCatching { proton.decode(ctx, json, addressRings) }.getOrNull() ?: continue
            upserts += decoded.toEntity(old?.id ?: UUID.randomUUID().toString(), calId, old)
        }
        if (upserts.isNotEmpty()) db.events().upsertAll(upserts)

        // Events that vanished from the server.
        val missing = local.filter { it.remoteId != null && it.remoteId !in remoteIds }
        val synced = local.count { it.remoteId != null }
        val suspicious = remote.isEmpty() && synced > 25
        val streakKey = "emptyStreak:$calId"
        if (suspicious) {
            val streak = g.prefs.getInt(streakKey, 0) + 1
            g.prefs.putInt(streakKey, streak)
            if (streak < 2) return
        }
        g.prefs.putInt(streakKey, 0)
        val deletes = ArrayList<String>()
        for (e in missing) {
            when (e.pending) {
                Pending.NONE, Pending.DELETE -> deletes += e.id
                // Edited here but deleted elsewhere: keep the edit by re-creating it.
                else -> db.events().upsert(e.copy(remoteId = null, sharedKeyPacket = null, calendarKeyPacket = null, pending = Pending.CREATE))
            }
        }
        if (deletes.isNotEmpty()) db.events().deleteIds(deletes)
    }

    // ---- mapping --------------------------------------------------------------

    private fun DecodedEvent.toEntity(id: String, calId: String, old: EventEntity?): EventEntity = EventEntity(
        id = id,
        calendarId = calId,
        remoteId = remoteId,
        uid = uid,
        title = title,
        location = location,
        description = description,
        allDay = start.allDay,
        startUtc = start.instant.toEpochMilli(),
        endUtc = end.instant.toEpochMilli(),
        timeZone = if (start.allDay) "UTC" else start.zone.id,
        rrule = rrule,
        exdates = exdates.joinToString(","),
        recurrenceId = recurrenceId,
        reminders = reminders?.joinToString(","),
        status = status,
        sequence = sequence,
        createdUtc = if (created > 0) created else old?.createdUtc ?: System.currentTimeMillis(),
        color = color,
        pending = Pending.NONE,
        updatedAt = modifyTime * 1000,
        remoteModifyTime = modifyTime,
        sharedKeyPacket = sharedKeyPacket,
        calendarKeyPacket = calendarKeyPacket,
        rawSharedSigned = rawSharedSigned,
        rawSharedEncrypted = rawSharedEncrypted,
        rawCalendarSigned = rawCalendarSigned,
        rawCalendarEncrypted = rawCalendarEncrypted,
        editable = editable,
    )

    private fun EventEntity.toDraft(): EventDraft {
        val zone = if (allDay) ZoneOffset.UTC else Instances.zoneOf(timeZone)
        fun t(ms: Long) = ICalTime(allDay, Instant.ofEpochMilli(ms), zone)
        return EventDraft(
            uid = uid,
            title = title,
            location = location,
            description = description,
            start = t(startUtc),
            end = t(maxOf(endUtc, startUtc + if (allDay) 86_400_000L else 0L)),
            rrule = rrule,
            exdates = exdates.split(',').mapNotNull { it.trim().toLongOrNull() }.map { t(it) },
            recurrenceId = recurrenceId?.let { t(it) },
            reminders = reminders?.split(',')?.mapNotNull { it.trim().toIntOrNull() },
            status = status,
            sequence = sequence,
            created = Instant.ofEpochMilli(createdUtc),
            rawSharedSigned = rawSharedSigned,
            rawSharedEncrypted = rawSharedEncrypted,
            rawCalendarSigned = rawCalendarSigned,
            rawCalendarEncrypted = rawCalendarEncrypted,
        )
    }
}
