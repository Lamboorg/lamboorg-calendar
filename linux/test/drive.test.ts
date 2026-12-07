import { test } from 'node:test'
import assert from 'node:assert/strict'
import { ProtonDriveBackend } from '../src/main/sync/drive'
import { ProtonError } from '../src/main/proton/api'

// A dead upload leaves a draft revision behind; new revisions must clear it instead of failing forever.

type Call = [string, string]

function fakeApi(revisions: unknown[], conflictsFirst = true) {
  const calls: Call[] = []
  let created = 0
  const api = {
    post: async (path: string) => {
      calls.push(['POST', path])
      created++
      if (conflictsFirst && created === 1) throw new ProtonError(2500, 422, 'A draft revision already exists for this link', { Code: 2500 })
      return { Revision: { ID: 'new-rev' } }
    },
    get: async (path: string) => {
      calls.push(['GET', path])
      return { Revisions: revisions }
    },
    delete: async (path: string) => {
      calls.push(['DELETE', path])
      return {}
    }
  }
  return { api, calls }
}

const ctx = { volumeId: 'V', shareId: 'S', addressId: 'A', email: 'e', address: null, folder: null, folderHashKey: new Uint8Array() }
const now = Math.floor(Date.now() / 1000)

test('stale draft revision is deleted and the revision retried', async () => {
  const { api, calls } = fakeApi([
    { ID: 'active', State: 1, CreateTime: now - 9000 },
    { ID: 'stuck', State: 0, CreateTime: now - 7200 }
  ])
  const b = new ProtonDriveBackend(api as never, null as never)
  const id = await (b as never as { newRevision: (c: unknown, l: string, a: string) => Promise<string> }).newRevision(ctx, 'L', 'active')
  assert.equal(id, 'new-rev')
  assert.deepEqual(calls.filter((c) => c[0] === 'DELETE'), [['DELETE', '/drive/v2/volumes/V/files/L/revisions/stuck']])
  assert.equal(calls.filter((c) => c[0] === 'POST').length, 2)
})

test('a draft another device just started is left alone', async () => {
  const { api, calls } = fakeApi([{ ID: 'busy', State: 0, CreateTime: now - 5 }])
  const b = new ProtonDriveBackend(api as never, null as never)
  await assert.rejects(
    (b as never as { newRevision: (c: unknown, l: string, a: string) => Promise<string> }).newRevision(ctx, 'L', 'active'),
    /Another device is saving/
  )
  assert.equal(calls.filter((c) => c[0] === 'DELETE').length, 0)
})

test('no conflict, no cleanup', async () => {
  const { api, calls } = fakeApi([], false)
  const b = new ProtonDriveBackend(api as never, null as never)
  const id = await (b as never as { newRevision: (c: unknown, l: string, a: string) => Promise<string> }).newRevision(ctx, 'L', 'active')
  assert.equal(id, 'new-rev')
  assert.deepEqual(calls, [['POST', '/drive/v2/volumes/V/files/L/revisions']])
})
