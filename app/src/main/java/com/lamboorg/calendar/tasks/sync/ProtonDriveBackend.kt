package com.lamboorg.calendar.tasks.sync

import android.util.Base64
import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.crypto.Pgp
import com.lamboorg.calendar.crypto.UnlockedRing
import com.lamboorg.calendar.proton.ProtonException
import com.lamboorg.calendar.proton.arr
import com.lamboorg.calendar.proton.int
import com.lamboorg.calendar.proton.long
import com.lamboorg.calendar.proton.obj
import com.lamboorg.calendar.proton.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant

/**
 * Keeps the encrypted to-do file in your own Proton Drive (My files / Lamboorg /
 * lamboorg-tasks.lmb), using the Proton sign-in. Follows Proton's Drive SDK:
 * every node has its own key, names are encrypted and signed, content is one
 * encrypted block whose signature, manifest and attributes are signed with your address key.
 */
class ProtonDriveBackend(private val g: AppGraph) : SyncBackend {
    override val label = "Proton Drive"

    private class Node(val link: JsonObject, val ring: UnlockedRing) {
        val id: String get() = link.obj("Link")?.str("LinkID") ?: ""
    }

    private class Ctx(
        val volumeId: String,
        val shareId: String,
        val addressId: String,
        val email: String,
        val address: UnlockedRing,
        val folder: Node,
        val folderHashKey: ByteArray,
    )

    private val api get() = g.api

    // ---- tree --------------------------------------------------------------------

    private suspend fun links(volumeId: String, ids: List<String>): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        for (chunk in ids.chunked(50)) {
            val body = buildJsonObject { putJsonArray("LinkIDs") { chunk.forEach { add(it) } } }
            out += api.post("/drive/v2/volumes/$volumeId/links", body).arr("Links")
        }
        return out
    }

    private fun unlock(link: JsonObject, parents: List<UnlockedRing>): UnlockedRing {
        val l = link.obj("Link") ?: throw IOException("Bad link")
        val pass = Pgp.decryptArmored(l.str("NodePassphrase") ?: throw IOException("No node passphrase"), parents).text
        return Pgp.unlock(l.str("NodeKey") ?: throw IOException("No node key"), pass)
    }

    private fun hashKey(link: JsonObject, ring: UnlockedRing): ByteArray =
        Pgp.decryptArmored(link.obj("Folder")?.str("NodeHashKey") ?: throw IOException("No hash key"), listOf(ring)).data

    /** Active child of [parentId] whose encrypted name has lookup hash [hash]. */
    private suspend fun findChild(volumeId: String, parentId: String, hash: String, type: Int): JsonObject? {
        // Quick check first: a hash that's still "available" means there's no such name.
        val available = runCatching {
            val r = api.post(
                "/drive/v2/volumes/$volumeId/links/$parentId/checkAvailableHashes",
                buildJsonObject { putJsonArray("Hashes") { add(hash) } },
            )
            (r["AvailableHashes"] as? JsonArray)?.any { (it as? JsonPrimitive)?.content == hash }
        }.getOrNull()
        if (available == true) return null

        var anchor: String? = null
        while (true) {
            val r = api.get("/drive/v2/volumes/$volumeId/folders/$parentId/children", if (anchor != null) mapOf("AnchorID" to anchor) else emptyMap())
            val ids = (r["LinkIDs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
            val hit = links(volumeId, ids).firstOrNull { l ->
                val link = l.obj("Link")
                link?.str("NameHash") == hash && link.int("Type") == type && (link.int("State") ?: 1) == 1
            }
            if (hit != null) return hit
            if ((r.int("More") ?: 0) == 0) return null
            anchor = r.str("AnchorID") ?: return null
        }
    }

    private var cached: Ctx? = null

    private suspend fun ctx(create: Boolean): Ctx? = cached ?: context(create)?.also { cached = it }

    private suspend fun context(create: Boolean): Ctx? {
        val my = try {
            api.get("/drive/v2/shares/my-files")
        } catch (e: ProtonException) {
            if (e.code == NOT_FOUND) throw IOException("Your Proton Drive isn't set up yet. Open drive.proton.me once, then sync again.")
            throw e
        }
        val volumeId = my.obj("Volume")?.str("VolumeID") ?: throw IOException("No Drive volume")
        val share = my.obj("Share") ?: throw IOException("No Drive share")
        val addressId = share.str("AddressID") ?: throw IOException("No share address")
        val addressRings = g.keyring.addressRings(addressId)
        val email = g.keyring.addressEmail(addressId) ?: share.str("CreatorEmail") ?: throw IOException("No address email")
        val sharePass = Pgp.decryptArmored(share.str("Passphrase") ?: throw IOException("No share passphrase"), addressRings).text
        val shareRing = Pgp.unlock(share.str("Key") ?: throw IOException("No share key"), sharePass)
        val rootId = my.obj("Link")?.obj("Link")?.str("LinkID") ?: throw IOException("No root folder")
        val rootLink = links(volumeId, listOf(rootId)).firstOrNull() ?: throw IOException("Root folder not found")
        val root = Node(rootLink, unlock(rootLink, listOf(shareRing)))
        val rootHash = hashKey(rootLink, root.ring)

        val folderHash = Pgp.hmacSha256Hex(rootHash, FOLDER)
        var folderLink = findChild(volumeId, root.id, folderHash, TYPE_FOLDER)
        if (folderLink == null) {
            if (!create) return null
            createFolder(volumeId, root, rootHash, email, addressRings.first())
            folderLink = findChild(volumeId, root.id, folderHash, TYPE_FOLDER) ?: throw IOException("Couldn't create the Lamboorg folder")
        }
        val folder = Node(folderLink, unlock(folderLink, listOf(root.ring)))
        return Ctx(volumeId, share.str("ShareID") ?: "", addressId, email, addressRings.first(), folder, hashKey(folderLink, folder.ring))
    }

    private suspend fun createFolder(volumeId: String, parent: Node, parentHashKey: ByteArray, email: String, address: UnlockedRing) {
        val pass = Pgp.randomPassphrase()
        val (armoredKey, ring) = Pgp.generateKey(pass)
        val parentKey = parent.ring.encryptionKey()
        val body = buildJsonObject {
            put("ParentLinkID", parent.id)
            put("NodeKey", armoredKey)
            put("NodeHashKey", Pgp.encryptAndSignArmored(Pgp.randomPassphrase().toByteArray(), ring.encryptionKey(), ring))
            put("NodePassphrase", Pgp.encryptArmored(pass.toByteArray(), parentKey))
            put("NodePassphraseSignature", Pgp.signDetached(address, pass.toByteArray()))
            put("SignatureEmail", email)
            put("Name", Pgp.encryptAndSignArmored(FOLDER.toByteArray(), parentKey, address))
            put("Hash", Pgp.hmacSha256Hex(parentHashKey, FOLDER))
        }
        try {
            api.post("/drive/v2/volumes/$volumeId/folders", body)
        } catch (e: ProtonException) {
            if (e.code != ALREADY_EXISTS) throw e // created by another device meanwhile: fine
        }
    }

    // ---- SyncBackend ---------------------------------------------------------------

    override suspend fun read(): Remote? {
        val c = ctx(create = false) ?: return null
        val file = findChild(c.volumeId, c.folder.id, Pgp.hmacSha256Hex(c.folderHashKey, FILE), TYPE_FILE) ?: return null
        val linkId = file.obj("Link")?.str("LinkID") ?: return null
        val revisionId = file.obj("File")?.obj("ActiveRevision")?.str("RevisionID") ?: return null
        val ring = unlock(file, listOf(c.folder.ring))
        val sessionKey = Pgp.sessionKeyOf(b64(file.obj("File")?.str("ContentKeyPacket") ?: throw IOException("No content key")), listOf(ring))

        val blocks = ArrayList<JsonObject>()
        var from = 1
        while (true) {
            val rev = api.get("/drive/v2/volumes/${c.volumeId}/files/$linkId/revisions/$revisionId", mapOf("PageSize" to 20, "FromBlockIndex" to from))
            val page = rev.obj("Revision")?.arr("Blocks").orEmpty()
            if (page.isEmpty()) break
            blocks += page
            from = (page.maxOf { it.int("Index") ?: 0 }) + 1
            if (page.size < 20) break
        }
        val out = java.io.ByteArrayOutputStream()
        for (b in blocks.sortedBy { it.int("Index") ?: 0 }) {
            val enc = download(b.str("BareURL") ?: b.str("URL") ?: throw IOException("No block URL"), b.str("Token") ?: "")
            out.write(Pgp.decryptWithSessionKey(enc, sessionKey))
        }
        val bytes = out.toByteArray()
        return if (bytes.isEmpty()) null else Remote(bytes, revisionId)
    }

    override suspend fun write(bytes: ByteArray, expectedVersion: String?, isNew: Boolean): Boolean {
        if (bytes.size > MAX_BLOCK) throw IOException("To-do file too big for one Drive block")
        val c = ctx(create = true) ?: throw IOException("No Drive folder")
        val fileHash = Pgp.hmacSha256Hex(c.folderHashKey, FILE)
        val existing = findChild(c.volumeId, c.folder.id, fileHash, TYPE_FILE)

        val linkId: String
        val revisionId: String
        val ring: UnlockedRing
        var draftFile = false
        if (existing == null) {
            if (expectedVersion != null) return false // it was deleted since we read it: read again
            val pass = Pgp.randomPassphrase()
            val (armoredKey, nodeRing) = Pgp.generateKey(pass)
            val folderKey = c.folder.ring.encryptionKey()
            val sk = Pgp.newSessionKey()
            val body = buildJsonObject {
                put("ParentLinkID", c.folder.id)
                put("Name", Pgp.encryptAndSignArmored(FILE.toByteArray(), folderKey, c.address))
                put("Hash", fileHash)
                put("MIMEType", "application/octet-stream")
                put("ClientUID", JsonNull)
                put("IntendedUploadSize", JsonNull)
                put("NodeKey", armoredKey)
                put("NodePassphrase", Pgp.encryptArmored(pass.toByteArray(), folderKey))
                put("NodePassphraseSignature", Pgp.signDetached(c.address, pass.toByteArray()))
                put("ContentKeyPacket", e64(Pgp.encryptSessionKey(sk, nodeRing.encryptionKey())))
                put("ContentKeyPacketSignature", Pgp.signDetached(nodeRing, sk.key))
                put("SignatureAddress", c.email)
            }
            val res = try {
                api.post("/drive/v2/volumes/${c.volumeId}/files", body)
            } catch (e: ProtonException) {
                if (e.code == ALREADY_EXISTS) {
                    // A leftover unfinished upload with the same name: remove it, then retry from the top.
                    e.body?.obj("Details")?.str("ConflictLinkID")?.let { conflict ->
                        val l = links(c.volumeId, listOf(conflict)).firstOrNull()
                        if (l?.obj("File")?.obj("ActiveRevision") == null) deleteDraft(c.volumeId, conflict)
                    }
                    return false
                }
                throw e
            }
            linkId = res.obj("File")?.str("ID") ?: throw IOException("No file ID")
            revisionId = res.obj("File")?.str("RevisionID") ?: throw IOException("No revision ID")
            ring = nodeRing
            draftFile = true
        } else {
            val active = existing.obj("File")?.obj("ActiveRevision")?.str("RevisionID")
            if (expectedVersion != null && active != expectedVersion) return false // someone wrote meanwhile
            linkId = existing.obj("Link")?.str("LinkID") ?: throw IOException("No link ID")
            ring = unlock(existing, listOf(c.folder.ring))
            revisionId = newRevision(c, linkId, active)
        }

        try {
            uploadAndCommit(c, linkId, revisionId, ring, bytes)
        } catch (e: Throwable) {
            // Clean up even when the sync got cancelled, or the half-done draft blocks every later upload.
            withContext(NonCancellable) {
                runCatching {
                    if (draftFile) deleteDraft(c.volumeId, linkId)
                    else deleteRevision(c, linkId, revisionId)
                }
            }
            throw e
        }
        return true
    }

    /**
     * Starts a new revision of the file. An upload that died half-way (app killed, network gone)
     * leaves a draft revision behind, and Drive refuses new ones while it exists, so stale drafts
     * get deleted and we try once more.
     */
    private suspend fun newRevision(c: Ctx, linkId: String, active: String?): String {
        suspend fun create(): String = api.post(
            "/drive/v2/volumes/${c.volumeId}/files/$linkId/revisions",
            buildJsonObject {
                put("CurrentRevisionID", active)
                put("ClientUID", JsonNull)
                put("IntendedUploadSize", JsonNull)
            },
        ).obj("Revision")?.str("ID") ?: throw IOException("No revision ID")
        return try {
            create()
        } catch (e: ProtonException) {
            if (!isDraftConflict(e)) throw e
            clearDrafts(c, linkId, e)
            create()
        }
    }

    private fun isDraftConflict(e: ProtonException) =
        e.code == ALREADY_EXISTS || e.message?.contains("draft", ignoreCase = true) == true

    private suspend fun clearDrafts(c: Ctx, linkId: String, cause: ProtonException) {
        val listed = runCatching { api.get("/drive/v2/volumes/${c.volumeId}/files/$linkId/revisions") }.getOrNull()
            ?: c.shareId.takeIf { it.isNotEmpty() }?.let { runCatching { api.get("/drive/shares/$it/files/$linkId/revisions") }.getOrNull() }
        val stale = LinkedHashSet<String>()
        var fresh = false
        val now = System.currentTimeMillis() / 1000
        for (r in listed?.arr("Revisions").orEmpty()) {
            val id = r.str("ID") ?: continue
            if (!isDraft(r)) continue
            if (now - (r.long("CreateTime") ?: 0) < FRESH_DRAFT_SECONDS) fresh = true else stale += id
        }
        if (listed == null) cause.body?.obj("Details")?.str("ConflictDraftRevisionID")?.let { stale += it }
        if (stale.isEmpty()) {
            if (fresh) throw IOException("Another device is saving to Proton Drive right now, trying again shortly")
            throw cause
        }
        for (id in stale) runCatching { deleteRevision(c, linkId, id) }
    }

    private fun isDraft(r: JsonObject): Boolean {
        val s = r["State"] as? JsonPrimitive ?: return false
        return s.content == "0" || s.content.equals("draft", ignoreCase = true)
    }

    private suspend fun deleteRevision(c: Ctx, linkId: String, revisionId: String) {
        api.call("DELETE", "/drive/v2/volumes/${c.volumeId}/files/$linkId/revisions/$revisionId", emptyMap(), null)
    }

    private suspend fun uploadAndCommit(c: Ctx, linkId: String, revisionId: String, ring: UnlockedRing, plain: ByteArray) {
        val verification = api.get("/drive/v2/volumes/${c.volumeId}/links/$linkId/revisions/$revisionId/verification")
        val sessionKey = Pgp.sessionKeyOf(b64(verification.str("ContentKeyPacket") ?: throw IOException("No content key")), listOf(ring))
        val code = b64(verification.str("VerificationCode") ?: throw IOException("No verification code"))

        val encrypted = Pgp.encryptData(sessionKey, plain)
        val encSignature = Pgp.encryptArmored(Pgp.signDetachedBinary(c.address, plain), ring.encryptionKey(), sessionKey)
        val token = ByteArray(code.size) { i -> (code[i].toInt() xor (encrypted.getOrElse(i) { 0 }.toInt())).toByte() }

        val links = api.post(
            "/drive/blocks",
            buildJsonObject {
                put("AddressID", c.addressId)
                put("VolumeID", c.volumeId)
                put("LinkID", linkId)
                put("RevisionID", revisionId)
                putJsonArray("BlockList") {
                    addJsonObject {
                        put("Index", 1)
                        put("EncSignature", encSignature)
                        putJsonObject("Verifier") { put("Token", e64(token)) }
                    }
                }
                putJsonArray("ThumbnailList") {}
            },
        ).arr("UploadLinks")
        val link = links.firstOrNull() ?: throw IOException("No upload link")
        upload(link.str("BareURL") ?: link.str("URL") ?: throw IOException("No upload URL"), link.str("Token") ?: "", encrypted)

        val sha256 = MessageDigest.getInstance("SHA-256").digest(encrypted)
        val sha1 = MessageDigest.getInstance("SHA-1").digest(plain).joinToString("") { "%02x".format(it) }
        val xattr = buildJsonObject {
            putJsonObject("Common") {
                put("ModificationTime", Instant.now().toString())
                put("Size", plain.size)
                putJsonArray("BlockSizes") { add(plain.size) }
                putJsonObject("Digests") { put("SHA1", sha1) }
            }
        }.toString()
        api.put(
            "/drive/v2/volumes/${c.volumeId}/files/$linkId/revisions/$revisionId",
            buildJsonObject {
                put("ManifestSignature", Pgp.signDetached(c.address, sha256))
                put("SignatureAddress", c.email)
                put("XAttr", Pgp.encryptAndSignArmored(xattr.toByteArray(), ring.encryptionKey(), c.address))
                put("ChecksumVerified", false)
                put("Photo", JsonNull)
            },
        )
    }

    private suspend fun deleteDraft(volumeId: String, linkId: String) {
        api.post("/drive/v2/volumes/$volumeId/delete_multiple", buildJsonObject { putJsonArray("LinkIDs") { add(linkId) } })
    }

    // ---- block storage -------------------------------------------------------------

    private suspend fun download(url: String, token: String): ByteArray = withContext(Dispatchers.IO) {
        g.api.http.newCall(Request.Builder().url(url).header("pm-storage-token", token).get().build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Drive block download failed (${r.code})")
            r.body?.bytes() ?: throw IOException("Empty block")
        }
    }

    private suspend fun upload(url: String, token: String, data: ByteArray) = withContext(Dispatchers.IO) {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("Block", "blob", data.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        g.api.http.newCall(Request.Builder().url(url).header("pm-storage-token", token).post(body).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Drive block upload failed (${r.code})")
        }
    }

    private fun b64(s: String): ByteArray = Base64.decode(s, Base64.DEFAULT)
    private fun e64(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP)

    companion object {
        const val FOLDER = "Lamboorg"
        const val FILE = "lamboorg-tasks.lmb"
        private const val TYPE_FOLDER = 1
        private const val TYPE_FILE = 2
        private const val ALREADY_EXISTS = 2500
        private const val NOT_FOUND = 2501
        private const val MAX_BLOCK = 4 * 1024 * 1024
        private const val FRESH_DRAFT_SECONDS = 90
    }
}
