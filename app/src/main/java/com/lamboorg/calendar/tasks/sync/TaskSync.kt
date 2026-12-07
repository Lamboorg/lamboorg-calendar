package com.lamboorg.calendar.tasks.sync

import android.net.Uri
import android.util.Base64
import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.data.db.TaskEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

enum class SyncMethod { OFF, PROTON_DRIVE, WEBDAV, SERVER, FILE }

data class TaskSyncConfig(
    val method: SyncMethod = SyncMethod.OFF,
    val url: String = "",
    val user: String = "",
    val fileUri: String = "",
    val fileName: String = "",
    val lan: Boolean = false,
)

data class TaskSyncState(
    val running: Boolean = false,
    val lastSync: Long = 0,
    val error: String? = null,
)

/**
 * Keeps to-dos in sync between devices through one encrypted file (WebDAV, a Lamboorg
 * sync server / Cloudflare Worker, or a file from Android's picker) and directly with
 * other Lamboorg devices on the same Wi-Fi. Every exchange merges (see [TaskMerge]).
 */
class TaskSync(private val g: AppGraph) {
    private val syncLock = Mutex()
    /** Guards read-merge-write of the local database only, never network calls. */
    private val dbLock = Mutex()
    private val keyCache = HashMap<String, ByteArray>()
    private var pendingJob: Job? = null

    private val _state = MutableStateFlow(TaskSyncState(lastSync = g.prefs.getLong("taskSyncLast", 0), error = g.prefs.getString("taskSyncError")))
    val state: StateFlow<TaskSyncState> = _state.asStateFlow()

    // ---- configuration ------------------------------------------------------------

    val config: TaskSyncConfig get() = g.prefs.taskSync.value
    val passphrase: String? get() = g.secure.get(KEY_PASSPHRASE)?.takeIf { it.isNotEmpty() }
    fun hasPassphrase() = passphrase != null

    fun setPassphrase(p: String) {
        g.secure.put(KEY_PASSPHRASE, p)
        // New passphrase, new salt: old cached keys are useless.
        keyCache.clear()
        g.prefs.putString("taskSyncSalt", null)
    }

    fun setSecret(secret: String) = g.secure.put(KEY_SECRET, secret)
    fun hasSecret() = !g.secure.get(KEY_SECRET).isNullOrEmpty()

    fun enabled(): Boolean = hasPassphrase() && (config.method != SyncMethod.OFF || config.lan)

    private fun backend(): SyncBackend? {
        val c = config
        val secret = g.secure.get(KEY_SECRET).orEmpty()
        return when (c.method) {
            SyncMethod.OFF -> null
            SyncMethod.WEBDAV -> HttpFileBackend.webDav(g.api.http, c.url.trim(), c.user.trim(), secret)
            SyncMethod.SERVER -> HttpFileBackend.server(g.api.http, c.url.trim(), secret)
            SyncMethod.FILE -> if (c.fileUri.isEmpty()) null else DocumentFileBackend(g.context, Uri.parse(c.fileUri))
            SyncMethod.PROTON_DRIVE -> ProtonDriveBackend(g)
        }
    }

    // ---- running ------------------------------------------------------------------

    /** Debounced sync after a local change. */
    fun requestSync(delayMs: Long = 3000) {
        if (!enabled()) return
        pendingJob?.cancel()
        TaskSyncWorker.schedule(g.context)
        pendingJob = g.scope.launch {
            delay(delayMs)
            syncNow()
        }
    }

    suspend fun syncNow(): Result<Unit> = syncLock.withLock {
        if (!enabled()) return@withLock Result.success(Unit)
        _state.value = _state.value.copy(running = true)
        val errors = ArrayList<String>()
        backend()?.let { b -> runCatching { syncFile(b) }.onFailure { errors += "${b.label}: ${it.message ?: it.javaClass.simpleName}" } }
        if (config.lan) {
            for (peer in g.lan.peers.value) {
                runCatching { syncPeer(peer) }.onFailure { errors += "${peer.name}: ${it.message ?: it.javaClass.simpleName}" }
            }
        }
        val err = errors.joinToString("\n").ifEmpty { null }
        val now = System.currentTimeMillis()
        if (err == null) g.prefs.putLong("taskSyncLast", now)
        g.prefs.putString("taskSyncError", err)
        _state.value = TaskSyncState(running = false, lastSync = if (err == null) now else _state.value.lastSync, error = err)
        if (err == null) Result.success(Unit) else Result.failure(IOException(err))
    }

    private suspend fun syncFile(b: SyncBackend) {
        val pass = passphrase ?: throw SyncConfigException("Set a sync passphrase first")
        repeat(4) {
            val remote = b.read()
            val header = remote?.let { SyncCrypto.header(it.bytes) } ?: localHeader()
            val key = key(pass, header)
            val remoteDoc = remote?.let { TaskDoc.decode(SyncCrypto.decrypt(it.bytes, key)) }
            val result = applyMerge(remoteDoc)
            if (remote != null && !result.remoteNeedsUpdate) return
            val blob = SyncCrypto.encrypt(TaskDoc.encode(doc(result)), key, header)
            if (b.write(blob, remote?.version, isNew = remote == null)) return
        }
        throw IOException("Someone else kept writing at the same time, try again")
    }

    private suspend fun syncPeer(peer: LanPeer) {
        val pass = passphrase ?: throw SyncConfigException("Set a sync passphrase first")
        val header = localHeader()
        val local = dbLock.withLock {
            Merged(g.db.tasks().allIncludingDeleted(), g.db.projects().allIncludingDeleted(), g.db.timeEntries().allIncludingDeleted(), g.db.eventMeta().all(), g.prefs.synced.value, false)
        }
        val blob = SyncCrypto.encrypt(TaskDoc.encode(doc(local)), key(pass, header), header)
        val answer = g.lan.exchange(peer, blob)
        applyMerge(TaskDoc.decode(SyncCrypto.decrypt(answer, key(pass, SyncCrypto.header(answer)))))
    }

    /** Called by the local network server when another device sends its to-dos. */
    suspend fun mergeIncoming(blob: ByteArray): ByteArray {
        val pass = passphrase ?: throw WrongPassphraseException()
        val header = SyncCrypto.header(blob)
        val key = key(pass, header)
        val result = applyMerge(TaskDoc.decode(SyncCrypto.decrypt(blob, key)))
        g.scope.launch { _state.value = _state.value.copy(lastSync = System.currentTimeMillis(), error = null) }
        return SyncCrypto.encrypt(TaskDoc.encode(doc(result)), key, header)
    }

    private class Merged(
        val tasks: List<TaskEntity>,
        val projects: List<com.lamboorg.calendar.data.db.ProjectEntity>,
        val timeEntries: List<com.lamboorg.calendar.data.db.TimeEntryEntity>,
        val eventMeta: List<com.lamboorg.calendar.data.db.EventMetaEntity>,
        val settings: com.lamboorg.calendar.data.SyncedSettings,
        val remoteNeedsUpdate: Boolean,
    )

    private suspend fun applyMerge(remote: TaskDoc?): Merged {
        val now = System.currentTimeMillis()
        var remindersChanged = false
        val result = dbLock.withLock {
            val t = TaskMerge.merge(g.db.tasks().allIncludingDeleted(), remote?.tasks.orEmpty().map { it.toEntity() }, now)
            val p = TaskMerge.mergeProjects(g.db.projects().allIncludingDeleted(), remote?.projects.orEmpty().map { it.toEntity() }, now)
            val te = TaskMerge.mergeTimeEntries(g.db.timeEntries().allIncludingDeleted(), remote?.timeEntries.orEmpty().map { it.toEntity() }, now)
            val em = TaskMerge.mergeEventMeta(g.db.eventMeta().all(), remote?.eventMeta.orEmpty().map { it.toEntity() })
            val st = TaskMerge.mergeSettings(g.prefs.synced.value, remote?.settings?.toSettings())
            if (t.localChanges.isNotEmpty()) g.db.tasks().upsertAll(t.localChanges)
            if (p.localChanges.isNotEmpty()) g.db.projects().upsertAll(p.localChanges)
            if (te.localChanges.isNotEmpty()) g.db.timeEntries().upsertAll(te.localChanges)
            if (em.localChanges.isNotEmpty()) g.db.eventMeta().upsertAll(em.localChanges)
            if (st.localChanged) g.prefs.setSynced(st.merged)
            g.db.tasks().purgeTombstones(now - TaskMerge.TOMBSTONE_TTL_MS)
            g.db.projects().purgeTombstones(now - TaskMerge.TOMBSTONE_TTL_MS)
            g.db.timeEntries().purgeTombstones(now - TaskMerge.TOMBSTONE_TTL_MS)
            remindersChanged = t.localChanges.isNotEmpty() || em.localChanges.isNotEmpty()
            Merged(
                t.merged, p.merged, te.merged, em.merged, st.merged,
                remote == null || t.remoteNeedsUpdate || p.remoteNeedsUpdate || te.remoteNeedsUpdate || em.remoteNeedsUpdate || st.remoteNeedsUpdate,
            )
        }
        // Direct DB writes on purpose: going through the repository would trigger another sync.
        if (remindersChanged) runCatching { g.reminders.reschedule() }
        return result
    }

    private fun doc(m: Merged) = TaskDoc(
        version = 2,
        writtenBy = g.prefs.deviceId,
        writtenAt = System.currentTimeMillis(),
        tasks = m.tasks.map { TaskDto.of(it) },
        projects = m.projects.map { ProjectDto.of(it) },
        timeEntries = m.timeEntries.map { TimeEntryDto.of(it) },
        eventMeta = m.eventMeta.map { EventMetaDto.of(it) },
        settings = SettingsDto.of(m.settings),
    )

    /** This device's salt for files it creates (kept so the derived key can be cached). */
    private fun localHeader(): SyncCrypto.Header {
        val saved = g.prefs.getString("taskSyncSalt")
        if (saved != null) return SyncCrypto.Header(SyncCrypto.DEFAULT_ITERATIONS, Base64.decode(saved, Base64.NO_WRAP))
        val h = SyncCrypto.newHeader()
        g.prefs.putString("taskSyncSalt", Base64.encodeToString(h.salt, Base64.NO_WRAP))
        return h
    }

    /** PBKDF2 is deliberately slow, so derived keys are cached (in the Keystore-encrypted store). */
    private fun key(pass: String, h: SyncCrypto.Header): ByteArray {
        val passTag = java.security.MessageDigest.getInstance("SHA-256").digest(pass.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        val id = Base64.encodeToString(h.salt, Base64.NO_WRAP) + ":" + h.iterations + ":" + passTag
        keyCache[id]?.let { return it }
        g.secure.get("synckey:$id")?.let { k ->
            val bytes = Base64.decode(k, Base64.NO_WRAP)
            keyCache[id] = bytes
            return bytes
        }
        val k = SyncCrypto.deriveKey(pass, h)
        keyCache[id] = k
        g.secure.put("synckey:$id", Base64.encodeToString(k, Base64.NO_WRAP))
        return k
    }

    companion object {
        const val KEY_PASSPHRASE = "sync_passphrase"
        const val KEY_SECRET = "sync_secret"
    }
}
