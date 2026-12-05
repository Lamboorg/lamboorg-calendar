package com.lamboorg.calendar.proton

import android.util.Base64
import com.lamboorg.calendar.BuildConfig
import com.lamboorg.calendar.crypto.Pgp
import com.lamboorg.calendar.crypto.UnlockedRing
import com.lamboorg.calendar.ical.Component
import com.lamboorg.calendar.ical.ICal
import com.lamboorg.calendar.ical.ICalTime
import com.lamboorg.calendar.ical.Prop
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Unlocked user and address keys of the signed-in account. */
class ProtonKeyring(private val api: ProtonApi, private val sessions: SessionStore) {
    private var user: List<UnlockedRing>? = null
    private val addresses = HashMap<String, List<UnlockedRing>>()
    private var addressEmails = HashMap<String, String>()

    fun clear() { user = null; addresses.clear(); addressEmails.clear() }

    suspend fun userRings(): List<UnlockedRing> {
        user?.let { return it }
        val session = sessions.get() ?: throw AuthRequiredException()
        val keys = api.get("/core/v4/users").obj("User")?.arr("Keys").orEmpty()
        val rings = keys.sortedByDescending { it.int("Primary") ?: 0 }.mapNotNull { k ->
            val armored = k.str("PrivateKey") ?: return@mapNotNull null
            runCatching { Pgp.unlock(armored, session.keyPassword) }.getOrNull()
        }
        if (rings.isEmpty()) throw ProtonException(0, 0, "Could not unlock your Proton keys")
        user = rings
        return rings
    }

    private suspend fun loadAddresses() {
        val session = sessions.get() ?: throw AuthRequiredException()
        val users = userRings()
        for (a in api.get("/core/v4/addresses").arr("Addresses")) {
            val id = a.str("ID") ?: continue
            a.str("Email")?.let { addressEmails[id] = it }
            val rings = a.arr("Keys").sortedByDescending { it.int("Primary") ?: 0 }.mapNotNull { k ->
                val armored = k.str("PrivateKey") ?: return@mapNotNull null
                runCatching {
                    val token = k.str("Token")
                    val pass = if (token != null) Pgp.decryptArmored(token, users).text else session.keyPassword
                    Pgp.unlock(armored, pass)
                }.getOrNull()
            }
            if (rings.isNotEmpty()) addresses[id] = rings
        }
    }

    suspend fun addressRings(addressId: String): List<UnlockedRing> {
        addresses[addressId]?.let { return it }
        loadAddresses()
        return addresses[addressId] ?: throw ProtonException(0, 0, "No usable key for address $addressId")
    }

    suspend fun addressEmail(addressId: String): String? {
        if (addresses.isEmpty()) loadAddresses()
        return addressEmails[addressId]
    }

    suspend fun addressIds(): Set<String> {
        if (addresses.isEmpty()) loadAddresses()
        return addresses.keys
    }

    suspend fun allAddressRings(): List<UnlockedRing> {
        if (addresses.isEmpty()) loadAddresses()
        return addresses.values.flatten()
    }
}

data class RemoteCalendar(
    val id: String,
    val name: String,
    val color: String,
    val memberId: String,
    val addressId: String,
    val writable: Boolean,
    val visible: Boolean,
)

/** Everything needed to read and write one calendar. */
class CalendarContext(
    val calendar: RemoteCalendar,
    val keys: List<UnlockedRing>,
    val primaryKey: UnlockedRing,
    val addressRing: UnlockedRing,
    val defaultPartDay: List<Int>,
    val defaultFullDay: List<Int>,
)

/** A decrypted Proton event, flattened to what the app models. */
data class DecodedEvent(
    val remoteId: String,
    val uid: String,
    val title: String,
    val location: String,
    val description: String,
    val start: ICalTime,
    val end: ICalTime,
    val rrule: String?,
    val exdates: List<Long>,
    val recurrenceId: Long?,
    val reminders: List<Int>?,
    val status: String,
    val sequence: Int,
    val created: Long,
    val modifyTime: Long,
    val color: Int?,
    val sharedKeyPacket: String?,
    val calendarKeyPacket: String?,
    val rawSharedSigned: String?,
    val rawSharedEncrypted: String?,
    val rawCalendarSigned: String?,
    val rawCalendarEncrypted: String?,
    val editable: Boolean,
)

/** What the app wants an event to look like on Proton. */
data class EventDraft(
    val uid: String,
    val title: String,
    val location: String,
    val description: String,
    val start: ICalTime,
    val end: ICalTime,
    val rrule: String?,
    val exdates: List<ICalTime>,
    val recurrenceId: ICalTime?,
    val reminders: List<Int>?,
    val status: String,
    val sequence: Int,
    val created: Instant,
    val rawSharedSigned: String? = null,
    val rawSharedEncrypted: String? = null,
    val rawCalendarSigned: String? = null,
    val rawCalendarEncrypted: String? = null,
)

class ProtonCalendarService(private val api: ProtonApi, private val keyring: ProtonKeyring) {
    private val contexts = HashMap<String, CalendarContext>()
    val prodId = "-//Lamboorg//Lamboorg Calendar ${BuildConfig.VERSION_NAME}//EN"

    fun clear() { contexts.clear(); keyring.clear() }

    suspend fun listCalendars(): List<RemoteCalendar> {
        val myAddresses = keyring.addressIds()
        return api.get("/calendar/v1", mapOf("ReturnFlags" to 1)).arr("Calendars").mapNotNull { c ->
            val id = c.str("ID") ?: return@mapNotNull null
            val type = c.int("Type") ?: 0
            val members = c.arr("Members")
            val me = members.firstOrNull { it.str("AddressID") in myAddresses } ?: members.firstOrNull() ?: return@mapNotNull null
            val flags = c.int("Flags") ?: me.int("Flags") ?: 1
            if ((flags and 1) == 0 && c["Flags"] != null) return@mapNotNull null // disabled / lost access
            val perms = me.int("Permissions") ?: c.int("Permissions") ?: 0
            RemoteCalendar(
                id = id,
                name = me.str("Name") ?: c.str("Name") ?: "Proton",
                color = me.str("Color") ?: c.str("Color") ?: "#8080FF",
                memberId = me.str("ID") ?: return@mapNotNull null,
                addressId = me.str("AddressID") ?: return@mapNotNull null,
                writable = type == 0 && (perms and 16) != 0,
                visible = (me.int("Display") ?: 1) == 1,
            )
        }
    }

    suspend fun context(cal: RemoteCalendar): CalendarContext {
        contexts[cal.id]?.let { return it }
        val boot = runCatching { api.get("/calendar/v2/${cal.id}/bootstrap") }
            .getOrElse { api.get("/calendar/v1/${cal.id}/bootstrap") }
        val addressRings = keyring.addressRings(cal.addressId)
        val memberPass = boot.obj("Passphrase")?.arr("MemberPassphrases").orEmpty()
            .firstOrNull { it.str("MemberID") == cal.memberId }
            ?.str("Passphrase") ?: throw ProtonException(0, 0, "No passphrase for calendar ${cal.name}")
        val passphrase = Pgp.decryptArmored(memberPass, addressRings).text
        val keyObjs = boot.arr("Keys").filter { ((it.int("Flags") ?: 1) and 1) == 1 }
        val rings = keyObjs.mapNotNull { k -> k.str("PrivateKey")?.let { runCatching { Pgp.unlock(it, passphrase) }.getOrNull() } }
        if (rings.isEmpty()) throw ProtonException(0, 0, "Could not unlock calendar ${cal.name}")
        val primaryIndex = keyObjs.indexOfFirst { ((it.int("Flags") ?: 0) and 2) == 2 }.coerceAtLeast(0)
        val settings = boot.obj("CalendarSettings")
        val ctx = CalendarContext(
            calendar = cal,
            keys = rings,
            primaryKey = rings.getOrElse(primaryIndex) { rings.first() },
            addressRing = addressRings.first(),
            defaultPartDay = parseNotifications(settings?.get("DefaultPartDayNotifications") as? JsonArray) ?: listOf(15),
            defaultFullDay = parseNotifications(settings?.get("DefaultFullDayNotifications") as? JsonArray) ?: emptyList(),
        )
        contexts[cal.id] = ctx
        return ctx
    }

    /** Every event of a calendar (raw JSON), paged. */
    suspend fun fetchAll(cal: RemoteCalendar): List<JsonObject> {
        val out = LinkedHashMap<String, JsonObject>()
        var page = 0
        while (page < 500) {
            val events = api.get("/calendar/v1/${cal.id}/events", mapOf("Page" to page, "PageSize" to 100)).arr("Events")
            for (e in events) e.str("ID")?.let { out[it] = e }
            if (events.size < 100) break
            page++
        }
        return out.values.toList()
    }

    fun decode(ctx: CalendarContext, e: JsonObject, addressRings: List<UnlockedRing>): DecodedEvent? {
        val id = e.str("ID") ?: return null
        val sharedKP = e.str("SharedKeyPacket")
        val addressKP = e.str("AddressKeyPacket")
        val calendarKP = e.str("CalendarKeyPacket")
        var sharedSigned: String? = null
        var sharedEncrypted: String? = null
        var calendarSigned: String? = null
        var calendarEncrypted: String? = null

        fun decryptPart(data: String, keyPacket: String?, rings: List<UnlockedRing>): String? {
            if (keyPacket == null) return null
            return runCatching { Pgp.decryptSplit(b64(keyPacket), b64(data), rings).text }.getOrNull()
        }

        for (p in e.arr("SharedEvents")) {
            val data = p.str("Data") ?: continue
            when (p.int("Type")) {
                0, 2 -> sharedSigned = data
                1, 3 -> sharedEncrypted = if (sharedKP != null) decryptPart(data, sharedKP, ctx.keys) else decryptPart(data, addressKP, addressRings)
            }
        }
        for (p in e.arr("CalendarEvents")) {
            val data = p.str("Data") ?: continue
            when (p.int("Type")) {
                0, 2 -> calendarSigned = data
                1, 3 -> calendarEncrypted = decryptPart(data, calendarKP, ctx.keys)
            }
        }
        val merged = Component("VEVENT")
        for (text in listOfNotNull(sharedSigned, sharedEncrypted, calendarSigned, calendarEncrypted)) {
            ICal.firstEvent(text)?.props?.forEach { p -> if (merged.first(p.name) == null || p.name == "EXDATE") merged.props += p }
        }
        val fallbackZone = runCatching { ZoneId.of(e.str("StartTimezone") ?: "UTC") }.getOrDefault(ZoneOffset.UTC)
        val start = ICal.parseTime(merged.first("DTSTART"), fallbackZone)
            ?: e.long("StartTime")?.let { ICalTime((e.int("FullDay") ?: 0) == 1, Instant.ofEpochSecond(it), fallbackZone) }
            ?: return null
        val end = ICal.parseTime(merged.first("DTEND"), start.zone)
            ?: merged.text("DURATION")?.let { d -> runCatching { start.copy(instant = start.instant.plus(Duration.parse(d))) }.getOrNull() }
            ?: e.long("EndTime")?.let { start.copy(instant = Instant.ofEpochSecond(it)) }
            ?: start.copy(instant = start.instant.plus(if (start.allDay) Duration.ofDays(1) else Duration.ofHours(1)))
        val exdates = ICal.parseTimeList(merged.all("EXDATE"), start.zone).map { it.instant.toEpochMilli() }.distinct()
        val attendees = e.arr("AttendeesEvents").isNotEmpty() || merged.first("ATTENDEE") != null
        val isOrganizer = (e.int("IsOrganizer") ?: 1) == 1
        return DecodedEvent(
            remoteId = id,
            uid = merged.text("UID") ?: e.str("UID") ?: id,
            title = merged.text("SUMMARY") ?: (if (sharedEncrypted == null && (sharedKP != null || addressKP != null)) "(could not decrypt)" else ""),
            location = merged.text("LOCATION").orEmpty(),
            description = merged.text("DESCRIPTION").orEmpty(),
            start = start,
            end = end,
            rrule = merged.first("RRULE")?.value,
            exdates = exdates,
            recurrenceId = ICal.parseTime(merged.first("RECURRENCE-ID"), start.zone)?.instant?.toEpochMilli(),
            reminders = (e["Notifications"] as? JsonArray)?.let { parseNotifications(it) },
            status = merged.first("STATUS")?.value ?: "CONFIRMED",
            sequence = merged.first("SEQUENCE")?.value?.trim()?.toIntOrNull() ?: 0,
            created = (e.long("CreateTime") ?: 0) * 1000,
            modifyTime = e.long("ModifyTime") ?: 0,
            color = e.str("Color")?.let { parseColor(it) },
            sharedKeyPacket = sharedKP,
            calendarKeyPacket = calendarKP,
            rawSharedSigned = sharedSigned,
            rawSharedEncrypted = sharedEncrypted,
            rawCalendarSigned = calendarSigned,
            rawCalendarEncrypted = calendarEncrypted,
            editable = ctx.calendar.writable && isOrganizer && !attendees && sharedKP != null && sharedEncrypted != null,
        )
    }

    // ---- writing ---------------------------------------------------------------

    private val SHARED_SIGNED = setOf("UID", "DTSTAMP", "DTSTART", "DTEND", "RECURRENCE-ID", "RRULE", "EXDATE", "ORGANIZER", "SEQUENCE", "X-PM-CONFERENCE-ID")
    private val SHARED_ENCRYPTED = setOf("UID", "DTSTAMP", "CREATED", "DESCRIPTION", "SUMMARY", "LOCATION", "X-PM-CONFERENCE-URL")
    private val CALENDAR_SIGNED = setOf("UID", "DTSTAMP", "EXDATE", "STATUS", "TRANSP")
    private val CALENDAR_ENCRYPTED = setOf("UID", "DTSTAMP", "COMMENT")
    /** Properties the app owns; everything else is carried over from the original event. */
    private val MODELED = setOf("UID", "DTSTAMP", "DTSTART", "DTEND", "DURATION", "RECURRENCE-ID", "RRULE", "EXDATE", "SEQUENCE", "CREATED", "SUMMARY", "DESCRIPTION", "LOCATION", "STATUS")

    private class Parts(val sharedSigned: String, val sharedEncrypted: String, val calendarSigned: String?, val calendarEncrypted: String?)

    private fun buildParts(d: EventDraft): Parts {
        val all = Component("VEVENT")
        all.props += Prop("UID", emptyMap(), d.uid)
        all.props += Prop("DTSTAMP", emptyMap(), ICal.formatUtc(Instant.now()))
        all.props += ICal.timeProp("DTSTART", d.start)
        all.props += ICal.timeProp("DTEND", d.end)
        d.recurrenceId?.let { all.props += ICal.timeProp("RECURRENCE-ID", it) }
        d.rrule?.takeIf { it.isNotBlank() }?.let { all.props += Prop("RRULE", emptyMap(), it.removePrefix("RRULE:")) }
        for (x in d.exdates) all.props += ICal.timeProp("EXDATE", x)
        all.props += Prop("SEQUENCE", emptyMap(), d.sequence.toString())
        all.props += Prop("CREATED", emptyMap(), ICal.formatUtc(d.created))
        all.props += Prop("SUMMARY", emptyMap(), ICal.escape(d.title))
        if (d.description.isNotBlank()) all.props += Prop("DESCRIPTION", emptyMap(), ICal.escape(d.description))
        if (d.location.isNotBlank()) all.props += Prop("LOCATION", emptyMap(), ICal.escape(d.location))
        all.props += Prop("STATUS", emptyMap(), d.status)
        // Carry over anything we don't model (conference links, transparency, organizer, x-props...).
        for (raw in listOfNotNull(d.rawSharedSigned, d.rawSharedEncrypted, d.rawCalendarSigned, d.rawCalendarEncrypted)) {
            ICal.firstEvent(raw)?.props?.forEach { p -> if (p.name !in MODELED && all.first(p.name) == null) all.props += p }
        }
        fun pick(names: Set<String>) = Component("VEVENT", all.props.filter { it.name in names }.toMutableList())
        val sharedSigned = pick(SHARED_SIGNED)
        val sharedEncrypted = Component(
            "VEVENT",
            all.props.filter { it.name in SHARED_ENCRYPTED || (it.name !in SHARED_SIGNED && it.name !in CALENDAR_SIGNED && it.name !in CALENDAR_ENCRYPTED) }.toMutableList(),
        )
        val calendarSigned = pick(CALENDAR_SIGNED)
        val calendarEncrypted = pick(CALENDAR_ENCRYPTED)
        fun optimized(c: Component) = c.takeIf { comp -> comp.props.any { it.name != "UID" && it.name != "DTSTAMP" } }
        return Parts(
            sharedSigned = ICal.wrapCalendar(sharedSigned, prodId),
            sharedEncrypted = ICal.wrapCalendar(sharedEncrypted, prodId),
            calendarSigned = optimized(calendarSigned)?.let { ICal.wrapCalendar(it, prodId) },
            calendarEncrypted = optimized(calendarEncrypted)?.let { ICal.wrapCalendar(it, prodId) },
        )
    }

    /**
     * Event body for /events/sync. New events get fresh session keys encrypted to the
     * calendar key; edits reuse the session keys behind the stored key packets.
     */
    fun eventBody(ctx: CalendarContext, d: EventDraft, existing: Pair<String?, String?>?): JsonObject {
        val parts = buildParts(d)
        val signer = ctx.addressRing
        val calendarPub = ctx.primaryKey.encryptionKey()
        val isNew = existing == null
        val sharedKey = existing?.first?.let { Pgp.sessionKeyOf(b64(it), ctx.keys) } ?: Pgp.newSessionKey()
        val calendarKP = existing?.second
        val calendarKey = calendarKP?.let { Pgp.sessionKeyOf(b64(it), ctx.keys) } ?: Pgp.newSessionKey()
        val needsCalendarKeyPacket = parts.calendarEncrypted != null && calendarKP == null

        fun signed(text: String) = buildJsonObject {
            put("Type", 2)
            put("Data", text)
            put("Signature", Pgp.signDetached(signer, text.toByteArray(Charsets.UTF_8)))
        }
        fun encrypted(text: String, key: org.bouncycastle.openpgp.PGPSessionKey) = buildJsonObject {
            val bytes = text.toByteArray(Charsets.UTF_8)
            put("Type", 3)
            put("Data", b64(Pgp.encryptData(key, bytes)))
            put("Signature", Pgp.signDetached(signer, bytes))
        }

        return buildJsonObject {
            put("Permissions", 1)
            put("IsOrganizer", 1)
            if (isNew) put("SharedKeyPacket", b64(Pgp.encryptSessionKey(sharedKey, calendarPub)))
            if (needsCalendarKeyPacket) put("CalendarKeyPacket", b64(Pgp.encryptSessionKey(calendarKey, calendarPub)))
            putJsonArray("SharedEventContent") {
                add(signed(parts.sharedSigned))
                add(encrypted(parts.sharedEncrypted, sharedKey))
            }
            if (parts.calendarSigned != null || parts.calendarEncrypted != null) {
                putJsonArray("CalendarEventContent") {
                    parts.calendarSigned?.let { add(signed(it)) }
                    parts.calendarEncrypted?.let { add(encrypted(it, calendarKey)) }
                }
            }
            if (d.reminders == null) put("Notifications", JsonNull)
            else putJsonArray("Notifications") {
                for (m in d.reminders) addJsonObject {
                    put("Type", 1)
                    put("Trigger", formatTrigger(m))
                }
            }
            put("Color", JsonNull)
        }
    }

    /** Runs create/update/delete operations; returns the server's answer for each, in order. */
    suspend fun sync(ctx: CalendarContext, ops: List<JsonObject>): List<Result<JsonObject>> {
        if (ops.isEmpty()) return emptyList()
        val body = buildJsonObject {
            put("MemberID", ctx.calendar.memberId)
            put("Events", JsonArray(ops))
        }
        val res = api.put("/calendar/v1/${ctx.calendar.id}/events/sync", body)
        val responses = res.arr("Responses").associateBy { it.int("Index") ?: -1 }
        return ops.indices.map { i ->
            val r = responses[i]?.obj("Response")
            when {
                r == null -> Result.failure(ProtonException(0, 0, "No response for operation $i"))
                (r.int("Code") ?: 0) == 1000 -> Result.success(r.obj("Event") ?: JsonObject(emptyMap()))
                else -> Result.failure(ProtonException(r.int("Code") ?: 0, 0, r.str("Error") ?: "Proton rejected the change"))
            }
        }
    }

    fun createOp(body: JsonObject) = buildJsonObject {
        put("Overwrite", 0)
        put("Event", body)
    }

    fun updateOp(remoteId: String, body: JsonObject) = buildJsonObject {
        put("ID", remoteId)
        put("Event", body)
    }

    fun deleteOp(remoteId: String) = buildJsonObject { put("ID", remoteId) }

    companion object {
        private val random = SecureRandom()

        fun newUid(): String {
            val b = ByteArray(21).also { random.nextBytes(it) }
            return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) + "@proton.me"
        }

        fun b64(s: String): ByteArray = Base64.decode(s, Base64.DEFAULT)
        fun b64(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP)

        fun parseColor(hex: String): Int? = runCatching {
            val h = hex.removePrefix("#")
            (0xFF000000 or h.take(6).toLong(16)).toInt()
        }.getOrNull()

        /** Proton notification list -> minutes before start (negative = after start). */
        fun parseNotifications(arr: JsonArray?): List<Int>? = arr?.mapNotNull { el ->
            (el as? JsonObject)?.str("Trigger")?.let { parseTrigger(it) }
        }

        /** "-PT15M" -> 15, "-P1D" -> 1440, "PT9H" -> -540 (all-day: 09:00 on the day). */
        fun parseTrigger(t: String): Int? {
            var s = t.trim()
            var sign = 1
            if (s.startsWith("-")) { sign = -1; s = s.substring(1) } else if (s.startsWith("+")) s = s.substring(1)
            if (!s.startsWith("P")) return null
            var seconds = 0L
            var num = StringBuilder()
            var inTime = false
            for (ch in s.substring(1)) {
                when {
                    ch.isDigit() -> num.append(ch)
                    ch == 'T' -> inTime = true
                    else -> {
                        val n = num.toString().toLongOrNull() ?: 0
                        num = StringBuilder()
                        seconds += when (ch) {
                            'W' -> n * 7 * 86400
                            'D' -> n * 86400
                            'H' -> if (inTime) n * 3600 else 0
                            'M' -> if (inTime) n * 60 else 0
                            'S' -> if (inTime) n else 0
                            else -> 0
                        }
                    }
                }
            }
            return (-sign * seconds / 60).toInt()
        }

        fun formatTrigger(minutesBefore: Int): String {
            if (minutesBefore == 0) return "PT0S"
            val m = kotlin.math.abs(minutesBefore)
            val sign = if (minutesBefore > 0) "-" else ""
            return when {
                m % 10080 == 0 -> "${sign}P${m / 10080}W"
                m % 1440 == 0 -> "${sign}P${m / 1440}D"
                m % 60 == 0 -> "${sign}PT${m / 60}H"
                else -> "${sign}PT${m}M"
            }
        }
    }
}
