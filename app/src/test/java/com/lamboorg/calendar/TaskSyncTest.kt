package com.lamboorg.calendar

import com.lamboorg.calendar.data.db.ProjectEntity
import com.lamboorg.calendar.data.db.TaskEntity
import com.lamboorg.calendar.tasks.sync.SyncCrypto
import com.lamboorg.calendar.tasks.sync.TaskDoc
import com.lamboorg.calendar.tasks.sync.TaskDto
import com.lamboorg.calendar.tasks.sync.TaskMerge
import com.lamboorg.calendar.tasks.sync.WrongPassphraseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskSyncTest {
    private fun t(uuid: String, title: String, updated: Long, done: Boolean = false, doneAt: Long = 0, deleted: Boolean = false) =
        TaskEntity(uuid = uuid, title = title, createdAt = 1, updatedAt = updated, done = done, doneChangedAt = doneAt, deleted = deleted, deletedAt = if (deleted) updated else null)

    @Test fun mergesWithoutLosingEdits() {
        val now = 1_000_000L
        // Phone renamed it at 20, laptop ticked it done at 30: both changes survive.
        val phone = listOf(t("a", "Buy oat milk", 20), t("b", "Only on phone", 5))
        val laptop = listOf(t("a", "Buy milk", 10, done = true, doneAt = 30), t("c", "Only on laptop", 7))
        val r = TaskMerge.merge(phone, laptop, now)
        val a = r.merged.single { it.uuid == "a" }
        assertEquals("Buy oat milk", a.title)
        assertTrue(a.done)
        assertEquals(setOf("a", "b", "c"), r.merged.map { it.uuid }.toSet())
        assertTrue(r.remoteNeedsUpdate)
        assertEquals(setOf("a", "c"), r.localChanges.map { it.uuid }.toSet())
    }

    @Test fun newerDeleteWinsAndNewerEditResurrects() {
        val now = 1_000_000L
        val deleted = TaskMerge.merge(listOf(t("a", "x", 10)), listOf(t("a", "x", 20, deleted = true)), now).merged.single()
        assertTrue(deleted.deleted)
        val back = TaskMerge.merge(listOf(t("a", "x edited", 30)), listOf(t("a", "x", 20, deleted = true)), now).merged.single()
        assertFalse(back.deleted)
    }

    @Test fun convergesOnTies() {
        val a = t("a", "one", 10)
        val b = t("a", "two", 10)
        assertEquals(TaskMerge.mergeOne(a, b), TaskMerge.mergeOne(b, a))
    }

    @Test fun dropsOldTombstones() {
        val now = TaskMerge.TOMBSTONE_TTL_MS * 3
        val r = TaskMerge.merge(listOf(t("a", "x", 1, deleted = true)), emptyList(), now)
        assertTrue(r.merged.isEmpty())
    }

    @Test fun nothingToDoWhenEqual() {
        val list = listOf(t("a", "x", 10))
        val r = TaskMerge.merge(list, list, 1_000_000L)
        assertFalse(r.remoteNeedsUpdate)
        assertTrue(r.localChanges.isEmpty())
    }

    @Test fun encryptsAndRejectsWrongPassphrase() {
        val doc = TaskDoc(writtenBy = "dev", writtenAt = 5, tasks = listOf(TaskDto.of(t("a", "Zahnarzt 歯医者", 10))))
        val h = SyncCrypto.Header(1000, ByteArray(16) { it.toByte() })
        val key = SyncCrypto.deriveKey("correct horse battery", h)
        val blob = SyncCrypto.encrypt(TaskDoc.encode(doc), key, h)
        assertEquals(1000, SyncCrypto.header(blob).iterations)
        assertEquals(doc, TaskDoc.decode(SyncCrypto.decrypt(blob, key)))
        try {
            SyncCrypto.decrypt(blob, SyncCrypto.deriveKey("wrong", h))
            throw AssertionError("wrong passphrase accepted")
        } catch (_: WrongPassphraseException) {
        }
        blob[blob.size - 1] = (blob[blob.size - 1] + 1).toByte()
        try {
            SyncCrypto.decrypt(blob, key)
            throw AssertionError("tampering not detected")
        } catch (_: WrongPassphraseException) {
        }
    }

    @Test fun projectsMergeAndTravelInTheFile() {
        val now = 1_000_000L
        val a = ProjectEntity("p1", "Uni", 1, createdAt = 1, updatedAt = 10)
        val b = ProjectEntity("p1", "University", 2, createdAt = 1, updatedAt = 20)
        val r = TaskMerge.mergeProjects(listOf(a), listOf(b, ProjectEntity("p2", "Gym", 3, 5, 5)), now)
        assertEquals("University", r.merged.single { it.uuid == "p1" }.name)
        assertEquals(2, r.merged.size)
        val task = t("x", "Read chapter 3", 10).copy(projectId = "p1")
        val doc = TaskDoc(tasks = listOf(TaskDto.of(task)), projects = r.merged.map { com.lamboorg.calendar.tasks.sync.ProjectDto.of(it) })
        val back = TaskDoc.decode(TaskDoc.encode(doc))
        assertEquals("p1", back.tasks.single().projectId)
        assertEquals(setOf("p1", "p2"), back.projects.map { it.uuid }.toSet())
        // Files written before projects existed still read fine.
        val old = TaskDoc.decode("""{"format":"lamboorg-tasks","version":1,"tasks":[{"uuid":"a","title":"x","createdAt":1,"updatedAt":1,"doneChangedAt":1}]}""".toByteArray())
        assertEquals(null, old.tasks.single().projectId)
    }

    /** File written by the Linux app (linux/test/sync.test.ts) must open on Android. */
    @Test fun readsLinuxFile() {
        val blob = javaClass.getResource("/linux-sync-vector.lmb")!!.readBytes()
        val h = SyncCrypto.header(blob)
        assertEquals(1000, h.iterations)
        val doc = TaskDoc.decode(SyncCrypto.decrypt(blob, SyncCrypto.deriveKey("interop passphrase ü 日本", h)))
        val task = doc.tasks.single()
        assertEquals("From Linux 歯医者", task.title)
        assertEquals("line1\nline2", task.notes)
        assertEquals("p1", task.projectId)
        assertTrue(task.dueHasTime)
        assertEquals(0xFF3D9BFF.toInt(), doc.projects.single().color)
    }

    /** v2 file from the Linux app: urgent, timer entries, event reminders, shared settings. */
    @Test fun readsLinuxV2File() {
        val blob = javaClass.getResource("/linux-sync-vector-v2.lmb")!!.readBytes()
        val doc = TaskDoc.decode(SyncCrypto.decrypt(blob, SyncCrypto.deriveKey("interop passphrase ü 日本", SyncCrypto.header(blob))))
        assertTrue(doc.tasks.single().urgent)
        assertEquals(1765001800000L, doc.timeEntries.single().endUtc)
        assertEquals(listOf(10, 60), doc.eventMeta.single().reminders)
        assertTrue(doc.eventMeta.single().urgent)
        val st = doc.settings!!.toSettings()
        assertEquals(15, st.defaultTaskReminder)
        assertEquals(listOf(30), st.defaultEventReminder)
        assertEquals(5, st.snoozeMinutes)
        // Same tie-break string as the Linux app (JSON.stringify).
        assertEquals("[15,[30],5]", st.tieKey())
    }

    @Test fun mergesV2Records() {
        val e = { id: String, end: Long?, upd: Long -> com.lamboorg.calendar.data.db.TimeEntryEntity(id, "a", 100, end, upd) }
        val te = TaskMerge.mergeTimeEntries(listOf(e("x", null, 10)), listOf(e("x", 500, 20), e("y", 300, 5)), 1_000_000)
        assertEquals(500L, te.merged.first { it.uuid == "x" }.endUtc)
        assertEquals(2, te.merged.size)
        val em = TaskMerge.mergeEventMeta(
            listOf(com.lamboorg.calendar.data.db.EventMetaEntity("uid1", "10", true, 30)),
            listOf(com.lamboorg.calendar.data.db.EventMetaEntity("uid1", null, false, 20)),
        )
        assertTrue(em.merged.single().urgent)
        assertTrue(em.remoteNeedsUpdate)
        val st = TaskMerge.mergeSettings(com.lamboorg.calendar.data.SyncedSettings(15, null, 10, 5), com.lamboorg.calendar.data.SyncedSettings(30, null, 10, 9))
        assertEquals(30, st.merged.defaultTaskReminder)
        assertTrue(st.localChanged)
        assertEquals("[0,null,10]", com.lamboorg.calendar.data.SyncedSettings().tieKey())
    }
}
