import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { decodeDoc, encodeDoc, mergeEventMeta, mergeOne, mergeProjects, mergeSettings, mergeTasks, mergeTimeEntries, TOMBSTONE_TTL_MS } from '@shared/merge'
import { DEFAULT_SYNCED } from '@shared/types'
import type { Project, Task } from '@shared/types'
import { decrypt, deriveKey, encrypt, readHeader, WrongPassphraseError } from '../src/main/sync/crypto'

// Same cases as the Android TaskSyncTest.
const t = (uuid: string, title: string, updated: number, done = false, doneAt = 0, deleted = false): Task => ({
  uuid, title, notes: '', dueUtc: null, dueHasTime: false, remindAtUtc: null, done, doneAt: null, createdAt: 1,
  updatedAt: updated, doneChangedAt: doneAt, deleted, deletedAt: deleted ? updated : null, projectId: null, urgent: false
})
const doc = (tasks: Task[], projects: Project[] = []) => encodeDoc({ tasks, projects, timeEntries: [], eventMeta: [], synced: DEFAULT_SYNCED }, 'dev')
const p = (uuid: string, name: string, color: number, createdAt: number, updatedAt: number): Project => ({
  uuid, name, color, createdAt, updatedAt, sortOrder: createdAt, archived: false, deleted: false, deletedAt: null
})

test('merges without losing edits', () => {
  const r = mergeTasks([t('a', 'Buy oat milk', 20), t('b', 'Only on phone', 5)], [t('a', 'Buy milk', 10, true, 30), t('c', 'Only on laptop', 7)], 1_000_000)
  const a = r.merged.find((x) => x.uuid === 'a')!
  assert.equal(a.title, 'Buy oat milk')
  assert.equal(a.done, true)
  assert.deepEqual(new Set(r.merged.map((x) => x.uuid)), new Set(['a', 'b', 'c']))
  assert.equal(r.remoteNeedsUpdate, true)
  assert.deepEqual(new Set(r.localChanges.map((x) => x.uuid)), new Set(['a', 'c']))
})

test('newer delete wins, newer edit resurrects', () => {
  assert.equal(mergeTasks([t('a', 'x', 10)], [t('a', 'x', 20, false, 0, true)], 1_000_000).merged[0].deleted, true)
  assert.equal(mergeTasks([t('a', 'x edited', 30)], [t('a', 'x', 20, false, 0, true)], 1_000_000).merged[0].deleted, false)
})

test('converges on ties', () => {
  assert.deepEqual(mergeOne(t('a', 'one', 10), t('a', 'two', 10)), mergeOne(t('a', 'two', 10), t('a', 'one', 10)))
})

test('drops old tombstones', () => {
  assert.equal(mergeTasks([t('a', 'x', 1, false, 0, true)], [], TOMBSTONE_TTL_MS * 3).merged.length, 0)
})

test('nothing to do when equal', () => {
  const r = mergeTasks([t('a', 'x', 10)], [t('a', 'x', 10)], 1_000_000)
  assert.equal(r.remoteNeedsUpdate, false)
  assert.equal(r.localChanges.length, 0)
})

test('encrypts and rejects wrong passphrase', async () => {
  const h = { iterations: 1000, salt: Buffer.from(Array.from({ length: 16 }, (_, i) => i)) }
  const key = await deriveKey('correct horse battery', h)
  const blob = encrypt(Buffer.from(doc([t('a', 'Zahnarzt 歯医者', 10)])), key, h)
  assert.equal(readHeader(blob).iterations, 1000)
  assert.equal(decodeDoc(decrypt(blob, key).toString()).tasks[0].title, 'Zahnarzt 歯医者')
  assert.throws(() => decrypt(blob, Buffer.alloc(32)), WrongPassphraseError)
  blob[blob.length - 1] ^= 1
  assert.throws(() => decrypt(blob, key), WrongPassphraseError)
})

test('projects merge and travel in the file', () => {
  const r = mergeProjects([p('p1', 'Uni', 1, 1, 10)], [p('p1', 'University', 2, 1, 20), p('p2', 'Gym', 3, 5, 5)], 1_000_000)
  assert.equal(r.merged.find((x) => x.uuid === 'p1')!.name, 'University')
  assert.equal(r.merged.length, 2)
  const back = decodeDoc(doc([{ ...t('x', 'Read chapter 3', 10), projectId: 'p1' }], r.merged))
  assert.equal(back.tasks[0].projectId, 'p1')
  const old = decodeDoc('{"format":"lamboorg-tasks","version":1,"tasks":[{"uuid":"a","title":"x","createdAt":1,"updatedAt":1,"doneChangedAt":1}]}')
  assert.equal(old.tasks[0].projectId, null)
})

// A file the Android app wrote must open here, and ours must open there (TaskSyncTest reads this one).
test('android interop vector', async () => {
  const dir = join(process.cwd(), '../app/src/test/resources')
  const pass = 'interop passphrase ü 日本'
  const h = { iterations: 1000, salt: Buffer.from('lamboorg-linux-1') }
  const key = await deriveKey(pass, h)
  const file = join(dir, 'linux-sync-vector.lmb')
  let blob: Buffer
  try {
    blob = readFileSync(file)
  } catch {
    const task = { ...t('11111111-2222-3333-4444-555555555555', 'From Linux 歯医者', 1765000000000), projectId: 'p1', notes: 'line1\nline2', dueUtc: 1765011600000, dueHasTime: true }
    blob = encrypt(Buffer.from(encodeDoc({ tasks: [task], projects: [p('p1', 'Uni', 0xff3d9bff | 0, 1764000000000, 1764000000000)], timeEntries: [], eventMeta: [], synced: DEFAULT_SYNCED }, 'linux-test')), key, h)
    mkdirSync(dir, { recursive: true })
    writeFileSync(file, blob)
  }
  const doc = decodeDoc(decrypt(blob, key).toString())
  assert.equal(doc.tasks[0].title, 'From Linux 歯医者')
  assert.equal(doc.projects[0].color, 0xff3d9bff | 0)
})

test('v2: time entries, event reminders, synced settings', () => {
  const e = (uuid: string, end: number | null, updated: number) => ({ uuid, taskUuid: 'a', startUtc: 100, endUtc: end, updatedAt: updated, deleted: false, deletedAt: null })
  const te = mergeTimeEntries([e('x', null, 10)], [e('x', 500, 20), e('y', 300, 5)], 1_000_000)
  assert.equal(te.merged.find((x) => x.uuid === 'x')!.endUtc, 500)
  assert.equal(te.merged.length, 2)
  const em = mergeEventMeta([{ key: 'uid1', reminders: [10], urgent: true, updatedAt: 30 }], [{ key: 'uid1', reminders: null, urgent: false, updatedAt: 20 }])
  assert.equal(em.merged[0].urgent, true)
  assert.equal(em.remoteNeedsUpdate, true)
  const st = mergeSettings({ ...DEFAULT_SYNCED, defaultTaskReminder: 15, updatedAt: 5 }, { ...DEFAULT_SYNCED, defaultTaskReminder: 30, updatedAt: 9 })
  assert.equal(st.merged.defaultTaskReminder, 30)
  assert.equal(st.localChanged, true)
  assert.equal(st.remoteNeedsUpdate, false)
  assert.equal(mergeSettings(DEFAULT_SYNCED, null).remoteNeedsUpdate, false)
})

// v2 file for Android (TaskSyncTest.readsLinuxV2File).
test('android interop vector v2', async () => {
  const dir = join(process.cwd(), '../app/src/test/resources')
  const h = { iterations: 1000, salt: Buffer.from('lamboorg-linux-2') }
  const key = await deriveKey('interop passphrase ü 日本', h)
  const file = join(dir, 'linux-sync-vector-v2.lmb')
  let blob: Buffer
  try {
    blob = readFileSync(file)
  } catch {
    const task = { ...t('22222222-2222-3333-4444-555555555555', 'Urgent from Linux', 1765000000000), urgent: true }
    blob = encrypt(
      Buffer.from(
        encodeDoc(
          {
            tasks: [task],
            projects: [],
            timeEntries: [{ uuid: 'te1', taskUuid: task.uuid, startUtc: 1765000000000, endUtc: 1765001800000, updatedAt: 1765001800000, deleted: false, deletedAt: null }],
            eventMeta: [{ key: 'event-uid@proton.me', reminders: [10, 60], urgent: true, updatedAt: 1765000000000 }],
            synced: { defaultTaskReminder: 15, defaultEventReminder: [30], snoozeMinutes: 5, updatedAt: 1765000000000 }
          },
          'linux-test'
        )
      ),
      key,
      h
    )
    writeFileSync(file, blob)
  }
  const d = decodeDoc(decrypt(blob, key).toString())
  assert.equal(d.tasks[0].urgent, true)
  assert.equal(d.timeEntries[0].endUtc, 1765001800000)
  assert.deepEqual(d.eventMeta[0].reminders, [10, 60])
  assert.equal(d.settings!.snoozeMinutes, 5)
})
