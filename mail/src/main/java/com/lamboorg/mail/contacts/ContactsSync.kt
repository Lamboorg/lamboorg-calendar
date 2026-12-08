package com.lamboorg.mail.contacts

import android.accounts.Account
import android.content.ContentProviderClient
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.CommonDataKinds.Website
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import com.lamboorg.mail.crypto.MailCrypto
import com.lamboorg.mail.crypto.Pgp
import com.lamboorg.mail.proton.ProtonApi
import com.lamboorg.mail.proton.Keyring
import com.lamboorg.mail.proton.arr
import com.lamboorg.mail.proton.int
import com.lamboorg.mail.proton.obj
import com.lamboorg.mail.proton.str
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.security.MessageDigest
import java.util.UUID

/**
 * Two-way sync between your Proton contacts and the phone's contacts app.
 * Proton keeps contacts as vCards in up to three cards: signed (name, emails, keys),
 * encrypted + signed (everything else) and clear text (groups). Phone edits are pushed first,
 * then Proton's version is pulled; fields this app doesn't edit (keys, PGP settings, photos)
 * are carried over untouched.
 */
class ContactsSync(
    private val api: ProtonApi,
    private val keyring: Keyring,
    private val account: Account,
    private val provider: ContentProviderClient,
) {
    class Result(var pulled: Int = 0, var pushed: Int = 0, var deleted: Int = 0)

    private fun asSync(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(RawContacts.ACCOUNT_NAME, account.name)
        .appendQueryParameter(RawContacts.ACCOUNT_TYPE, account.type)
        .build()

    private class Local(val rawId: Long, val sourceId: String?, val dirty: Boolean, val deleted: Boolean, val hash: String?, val original: String?)

    private fun locals(): List<Local> {
        val out = ArrayList<Local>()
        provider.query(
            asSync(RawContacts.CONTENT_URI),
            arrayOf(RawContacts._ID, RawContacts.SOURCE_ID, RawContacts.DIRTY, RawContacts.DELETED, RawContacts.SYNC2, RawContacts.SYNC3),
            "${RawContacts.ACCOUNT_TYPE} = ? AND ${RawContacts.ACCOUNT_NAME} = ?",
            arrayOf(account.type, account.name), null,
        )?.use { c ->
            while (c.moveToNext()) {
                out += Local(c.getLong(0), c.getString(1), c.getInt(2) == 1, c.getInt(3) == 1, c.getString(4), c.getString(5))
            }
        }
        return out
    }

    /**
     * Marks this account's contacts as visible. Without a settings row, apps that only list
     * "visible" contacts (custom filters, some dialers and pickers) hide them.
     */
    private fun ensureVisible() = runCatching {
        val uri = ContactsContract.Settings.CONTENT_URI.buildUpon()
            .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build()
        val sel = "${ContactsContract.Settings.ACCOUNT_NAME} = ? AND ${ContactsContract.Settings.ACCOUNT_TYPE} = ?"
        val args = arrayOf(account.name, account.type)
        val visible = ContentValues().apply { put(ContactsContract.Settings.UNGROUPED_VISIBLE, 1) }
        val exists = provider.query(uri, arrayOf(ContactsContract.Settings.UNGROUPED_VISIBLE), sel, args, null)?.use { it.moveToFirst() } ?: false
        if (exists) {
            provider.update(uri, visible, sel, args)
        } else {
            provider.insert(uri, visible.apply {
                put(ContactsContract.Settings.ACCOUNT_NAME, account.name)
                put(ContactsContract.Settings.ACCOUNT_TYPE, account.type)
            })
        }
    }

    suspend fun run(): Result {
        val r = Result()
        ensureVisible()
        val userRing = keyring.userKeys().first()
        val userRings = keyring.userKeys()

        // 1. Phone → Proton
        for (l in locals()) {
            when {
                l.deleted -> {
                    if (l.sourceId != null) runCatching { api.put("/contacts/v4/contacts/delete", buildJsonObject { putJsonArray("IDs") { add(JsonPrimitive(l.sourceId)) } }) }
                    provider.delete(asSync(RawContacts.CONTENT_URI), "${RawContacts._ID} = ?", arrayOf(l.rawId.toString()))
                    r.deleted++
                }
                l.dirty || l.sourceId == null -> {
                    val props = buildProps(l)
                    if (props.none { it.name == "FN" && it.value.isNotBlank() } && props.none { it.name == "EMAIL" || it.name == "TEL" }) continue
                    val cards = cardsJson(props, userRing)
                    val id = if (l.sourceId == null) {
                        val res = api.post("/contacts/v4/contacts", buildJsonObject {
                            putJsonArray("Contacts") { addJsonObject { put("Cards", cards) } }
                            put("Overwrite", 0)
                            put("Labels", 0)
                        })
                        res.arr("Responses").firstOrNull()?.obj("Response")?.obj("Contact")?.str("ID")
                    } else {
                        api.put("/contacts/v4/contacts/${l.sourceId}", buildJsonObject { put("Cards", cards) })
                        l.sourceId
                    }
                    val v = ContentValues().apply {
                        put(RawContacts.DIRTY, 0)
                        if (id != null) put(RawContacts.SOURCE_ID, id)
                        put(RawContacts.SYNC2, "") // forces a fresh pull of what Proton stored
                        put(RawContacts.SYNC3, VCard.build(props))
                    }
                    provider.update(asSync(RawContacts.CONTENT_URI), v, "${RawContacts._ID} = ?", arrayOf(l.rawId.toString()))
                    r.pushed++
                }
            }
        }

        // 2. Proton → phone
        val byId = locals().filter { it.sourceId != null }.associateBy { it.sourceId!! }
        val seen = HashSet<String>()
        var page = 0
        while (page < 200) {
            val list = api.get("/contacts/v4/contacts/export", mapOf("Page" to page, "PageSize" to 50)).arr("Contacts")
            for (ct in list) {
                val id = ct.str("ID") ?: continue
                seen += id
                val cards = ct.arr("Cards")
                val hash = sha1(cards.joinToString("|") { (it.str("Data") ?: "") + (it.str("Signature") ?: "") })
                val local = byId[id]
                if (local != null && local.hash == hash && !local.dirty) continue
                if (local?.dirty == true) continue // edited on the phone meanwhile; pushed next time
                val text = cards.mapNotNull { card ->
                    val data = card.str("Data") ?: return@mapNotNull null
                    when (card.int("Type") ?: 0) {
                        1, 3 -> runCatching { Pgp.decryptArmored(data, userRings).text }.getOrNull()
                        else -> data
                    }
                }
                val props = text.flatMap { VCard.parse(it) }
                write(local?.rawId, id, hash, props)
                r.pulled++
            }
            if (list.size < 50) break
            page++
        }
        // Gone from Proton: remove from the phone.
        for (l in locals()) {
            if (l.sourceId != null && l.sourceId !in seen && !l.dirty) {
                provider.delete(asSync(RawContacts.CONTENT_URI), "${RawContacts._ID} = ?", arrayOf(l.rawId.toString()))
                r.deleted++
            }
        }
        return r
    }

    // ---- Proton → phone -------------------------------------------------------------------

    private fun write(rawId: Long?, sourceId: String, hash: String, props: List<VProp>) {
        val ops = ArrayList<ContentProviderOperation>()
        val dataUri = asSync(Data.CONTENT_URI)
        val back: Int
        if (rawId != null) {
            ops += ContentProviderOperation.newDelete(dataUri).withSelection("${Data.RAW_CONTACT_ID} = ?", arrayOf(rawId.toString())).build()
            ops += ContentProviderOperation.newUpdate(asSync(RawContacts.CONTENT_URI))
                .withSelection("${RawContacts._ID} = ?", arrayOf(rawId.toString()))
                .withValue(RawContacts.SYNC2, hash)
                .withValue(RawContacts.SYNC3, VCard.build(props))
                .withValue(RawContacts.DIRTY, 0)
                .build()
            back = -1
        } else {
            back = ops.size
            ops += ContentProviderOperation.newInsert(asSync(RawContacts.CONTENT_URI))
                .withValue(RawContacts.ACCOUNT_NAME, account.name)
                .withValue(RawContacts.ACCOUNT_TYPE, account.type)
                .withValue(RawContacts.SOURCE_ID, sourceId)
                .withValue(RawContacts.SYNC2, hash)
                .withValue(RawContacts.SYNC3, VCard.build(props))
                .build()
        }
        fun row(mime: String, values: Map<String, Any?>) {
            val b = ContentProviderOperation.newInsert(dataUri).withValue(Data.MIMETYPE, mime)
            if (rawId != null) b.withValue(Data.RAW_CONTACT_ID, rawId) else b.withValueBackReference(Data.RAW_CONTACT_ID, back)
            for ((k, v) in values) b.withValue(k, v)
            ops += b.build()
        }

        val fn = props.firstOrNull { it.name == "FN" }?.let { VCard.unescape(it.value) }.orEmpty()
        val n = props.firstOrNull { it.name == "N" }?.let { VCard.components(it.value) }
        row(StructuredName.CONTENT_ITEM_TYPE, mapOf(
            StructuredName.DISPLAY_NAME to fn.ifBlank { null },
            StructuredName.FAMILY_NAME to n?.getOrNull(0)?.ifBlank { null },
            StructuredName.GIVEN_NAME to n?.getOrNull(1)?.ifBlank { null },
            StructuredName.MIDDLE_NAME to n?.getOrNull(2)?.ifBlank { null },
            StructuredName.PREFIX to n?.getOrNull(3)?.ifBlank { null },
            StructuredName.SUFFIX to n?.getOrNull(4)?.ifBlank { null },
        ))
        for (p in props) {
            val types = p.types
            when (p.name) {
                "EMAIL" -> row(Email.CONTENT_ITEM_TYPE, mapOf(
                    Email.ADDRESS to VCard.unescape(p.value),
                    Email.TYPE to when { "work" in types -> Email.TYPE_WORK; "home" in types -> Email.TYPE_HOME; else -> Email.TYPE_OTHER },
                ))
                "TEL" -> row(Phone.CONTENT_ITEM_TYPE, mapOf(
                    Phone.NUMBER to VCard.unescape(p.value).removePrefix("tel:"),
                    Phone.TYPE to when {
                        "cell" in types || "mobile" in types -> Phone.TYPE_MOBILE
                        "work" in types && "fax" in types -> Phone.TYPE_FAX_WORK
                        "work" in types -> Phone.TYPE_WORK
                        "home" in types -> Phone.TYPE_HOME
                        "fax" in types -> Phone.TYPE_FAX_HOME
                        else -> Phone.TYPE_OTHER
                    },
                ))
                "ADR" -> {
                    val a = VCard.components(p.value)
                    row(StructuredPostal.CONTENT_ITEM_TYPE, mapOf(
                        StructuredPostal.POBOX to a.getOrNull(0)?.ifBlank { null },
                        StructuredPostal.STREET to listOfNotNull(a.getOrNull(1)?.ifBlank { null }, a.getOrNull(2)?.ifBlank { null }).joinToString("\n").ifBlank { null },
                        StructuredPostal.CITY to a.getOrNull(3)?.ifBlank { null },
                        StructuredPostal.REGION to a.getOrNull(4)?.ifBlank { null },
                        StructuredPostal.POSTCODE to a.getOrNull(5)?.ifBlank { null },
                        StructuredPostal.COUNTRY to a.getOrNull(6)?.ifBlank { null },
                        StructuredPostal.TYPE to when { "work" in types -> StructuredPostal.TYPE_WORK; "home" in types -> StructuredPostal.TYPE_HOME; else -> StructuredPostal.TYPE_OTHER },
                    ))
                }
                "ORG" -> row(Organization.CONTENT_ITEM_TYPE, mapOf(
                    Organization.COMPANY to VCard.components(p.value).firstOrNull(),
                    Organization.TITLE to props.firstOrNull { it.name == "TITLE" }?.let { VCard.unescape(it.value) },
                ))
                "NOTE" -> row(Note.CONTENT_ITEM_TYPE, mapOf(Note.NOTE to VCard.unescape(p.value)))
                "BDAY" -> row(Event.CONTENT_ITEM_TYPE, mapOf(Event.START_DATE to formatBday(p.value), Event.TYPE to Event.TYPE_BIRTHDAY))
                "ANNIVERSARY" -> row(Event.CONTENT_ITEM_TYPE, mapOf(Event.START_DATE to formatBday(p.value), Event.TYPE to Event.TYPE_ANNIVERSARY))
                "URL" -> row(Website.CONTENT_ITEM_TYPE, mapOf(Website.URL to VCard.unescape(p.value), Website.TYPE to Website.TYPE_OTHER))
            }
        }
        if (props.none { it.name == "ORG" }) props.firstOrNull { it.name == "TITLE" }?.let {
            row(Organization.CONTENT_ITEM_TYPE, mapOf(Organization.TITLE to VCard.unescape(it.value)))
        }
        provider.applyBatch(ops)
    }

    /** "19900131" or "1990-01-31" → "1990-01-31"; "--0131" → "--01-31". */
    private fun formatBday(v: String): String {
        val s = v.substringBefore('T')
        return when {
            Regex("^\\d{8}$").matches(s) -> "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}"
            Regex("^--\\d{4}$").matches(s) -> "--${s.substring(2, 4)}-${s.substring(4, 6)}"
            else -> s
        }
    }

    // ---- phone → Proton ---------------------------------------------------------------------

    /** The phone's version of a contact as vCard properties, on top of what Proton had. */
    private fun buildProps(l: Local): List<VProp> {
        val original = l.original?.let { VCard.parse(it) }.orEmpty()
        val managed = setOf("FN", "N", "EMAIL", "TEL", "ADR", "ORG", "TITLE", "NOTE", "BDAY", "ANNIVERSARY", "URL", "VERSION", "PRODID")
        val emailGroups = original.filter { it.name == "EMAIL" }.associate { VCard.unescape(it.value).lowercase() to it.group }
        val out = ArrayList<VProp>()
        out += VProp(null, "VERSION", emptyList(), "4.0")
        out += VProp(null, "PRODID", emptyList(), "-//Lamboorg//Lamboorg Mail//EN")
        if (original.none { it.name == "UID" }) out += VProp(null, "UID", emptyList(), "proton-lamboorg-${UUID.randomUUID()}")
        val emails = ArrayList<VProp>()
        var nextGroup = (original.mapNotNull { it.group?.removePrefix("ITEM")?.removePrefix("item")?.toIntOrNull() }.maxOrNull() ?: 0) + 1
        provider.query(
            asSync(Data.CONTENT_URI),
            arrayOf(Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA4, Data.DATA5, Data.DATA6, Data.DATA7, Data.DATA8, Data.DATA9, Data.DATA10),
            "${Data.RAW_CONTACT_ID} = ?", arrayOf(l.rawId.toString()), null,
        )?.use { c ->
            while (c.moveToNext()) {
                fun d(i: Int) = c.getString(i).orEmpty()
                fun e(i: Int) = VCard.escape(d(i))
                when (c.getString(0)) {
                    StructuredName.CONTENT_ITEM_TYPE -> {
                        val display = d(1).ifBlank { listOf(d(4), d(2), d(5), d(3), d(6)).filter { it.isNotBlank() }.joinToString(" ") }
                        out += VProp(null, "FN", emptyList(), VCard.escape(display))
                        if (listOf(2, 3, 4, 5, 6).any { d(it).isNotBlank() }) {
                            out += VProp(null, "N", emptyList(), listOf(e(3), e(2), e(5), e(4), e(6)).joinToString(";"))
                        }
                    }
                    Email.CONTENT_ITEM_TYPE -> {
                        val addr = d(1).trim()
                        if (addr.isEmpty()) continue
                        val group = emailGroups[addr.lowercase()] ?: "ITEM${nextGroup++}"
                        val type = when (c.getInt(2)) { Email.TYPE_WORK -> "work"; Email.TYPE_HOME -> "home"; else -> null }
                        emails += VProp(group, "EMAIL", listOfNotNull(type?.let { "TYPE=$it" }), VCard.escape(addr))
                    }
                    Phone.CONTENT_ITEM_TYPE -> {
                        val type = when (c.getInt(2)) {
                            Phone.TYPE_MOBILE -> "cell"; Phone.TYPE_WORK -> "work"; Phone.TYPE_HOME -> "home"
                            Phone.TYPE_FAX_WORK -> "work,fax"; Phone.TYPE_FAX_HOME -> "fax"; else -> null
                        }
                        if (d(1).isNotBlank()) out += VProp(null, "TEL", listOfNotNull(type?.let { "TYPE=$it" }), VCard.escape(d(1)))
                    }
                    StructuredPostal.CONTENT_ITEM_TYPE -> {
                        // DATA4 street, 5 pobox, 7 city, 8 region, 9 postcode, 10 country
                        val type = when (c.getInt(2)) { StructuredPostal.TYPE_WORK -> "work"; StructuredPostal.TYPE_HOME -> "home"; else -> null }
                        out += VProp(null, "ADR", listOfNotNull(type?.let { "TYPE=$it" }), listOf(e(5), "", e(4), e(7), e(8), e(9), e(10)).joinToString(";"))
                    }
                    Organization.CONTENT_ITEM_TYPE -> {
                        if (d(1).isNotBlank()) out += VProp(null, "ORG", emptyList(), e(1))
                        if (d(4).isNotBlank()) out += VProp(null, "TITLE", emptyList(), e(4))
                    }
                    Note.CONTENT_ITEM_TYPE -> if (d(1).isNotBlank()) out += VProp(null, "NOTE", emptyList(), e(1))
                    Event.CONTENT_ITEM_TYPE -> if (d(1).isNotBlank()) {
                        out += VProp(null, if (c.getInt(2) == Event.TYPE_ANNIVERSARY) "ANNIVERSARY" else "BDAY", emptyList(), d(1).replace("-", "").let { if (d(1).startsWith("--")) "--" + it else it })
                    }
                    Website.CONTENT_ITEM_TYPE -> if (d(1).isNotBlank()) out += VProp(null, "URL", emptyList(), d(1))
                }
            }
        }
        if (out.none { it.name == "FN" }) {
            out += VProp(null, "FN", emptyList(), VCard.escape(emails.firstOrNull()?.let { VCard.unescape(it.value) } ?: "Unnamed"))
        }
        out += emails
        // Keep what this app doesn't edit (keys, PGP settings, photo, groups…), dropping
        // settings that belonged to an email that's gone.
        val liveGroups = emails.mapNotNull { it.group }.toSet()
        out += original.filter { p -> p.name !in managed && (p.group == null || p.group in liveGroups) }
        return out
    }

    private fun cardsJson(props: List<VProp>, ring: com.lamboorg.mail.crypto.UnlockedRing) = kotlinx.serialization.json.buildJsonArray {
        val signedFields = setOf("VERSION", "PRODID", "FN", "UID", "EMAIL", "KEY", "X-PM-MIMETYPE", "X-PM-ENCRYPT", "X-PM-ENCRYPT-UNTRUSTED", "X-PM-SIGN", "X-PM-SCHEME", "X-PM-TLS")
        val hasCategories = props.any { it.name == "CATEGORIES" }
        val clear = if (hasCategories) props.filter { it.name in setOf("VERSION", "PRODID", "CATEGORIES") } else emptyList()
        val signed = props.filter { it.name in signedFields }
        val secret = props.filter { it.name !in signedFields && !(hasCategories && it.name == "CATEGORIES") }
        val version = props.filter { it.name == "VERSION" }
        if (secret.isNotEmpty()) {
            val text = VCard.build(version + secret)
            addJsonObject {
                put("Type", 3)
                put("Data", Pgp.encryptArmored(text.toByteArray(Charsets.UTF_8), ring.encryptionKey()))
                put("Signature", MailCrypto.signText(ring, text))
            }
        }
        val signedText = VCard.build(signed)
        addJsonObject {
            put("Type", 2)
            put("Data", signedText)
            put("Signature", MailCrypto.signText(ring, signedText))
        }
        if (clear.isNotEmpty()) addJsonObject {
            put("Type", 0)
            put("Data", VCard.build(clear))
            put("Signature", JsonNull)
        }
    }

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        const val ACCOUNT_TYPE = "com.lamboorg.mail"
    }
}
