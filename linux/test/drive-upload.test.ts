import { test } from 'node:test'
import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { ProtonDriveBackend } from '../src/main/sync/drive'
import { b64, decryptWithSessionKey, e64, encryptSessionKey, generateKey, newSessionKey } from '../src/main/proton/pgp'

// What goes to Drive storage must match the verifier token we announced, or storage answers 422.
test('uploaded block matches its verifier token and decrypts', async () => {
  const node = await generateKey('node-pass')
  const address = await generateKey('addr-pass')
  const sk = newSessionKey()
  const code = new Uint8Array(randomBytes(32))
  let blocksBody: any = null
  let uploaded: Uint8Array | null = null
  let uploadHeaders: Headers | null = null
  const api = {
    get: async (path: string) => {
      assert.match(path, /\/verification$/)
      return { ContentKeyPacket: e64(await encryptSessionKey(sk, node.key.toPublic())), VerificationCode: e64(code) }
    },
    post: async (path: string, body: any) => {
      assert.equal(path, '/drive/blocks')
      blocksBody = body
      return { UploadLinks: [{ BareURL: 'https://storage.invalid/upload', Token: 'TOKEN' }] }
    },
    put: async () => ({})
  }
  const realFetch = globalThis.fetch
  globalThis.fetch = (async (_url: string, init: RequestInit) => {
    uploadHeaders = new Headers(init.headers)
    const blob = (init.body as FormData).get('Block') as Blob
    uploaded = new Uint8Array(await blob.arrayBuffer())
    return new Response('{}', { status: 200 })
  }) as typeof fetch
  try {
    const b = new ProtonDriveBackend(api as never, null as never)
    const ctx = { volumeId: 'V', shareId: 'S', addressId: 'A', email: 'me@proton.me', address: address.key, folder: null, folderHashKey: new Uint8Array() }
    const plain = new Uint8Array(randomBytes(5000))
    await (b as any).uploadAndCommit(ctx, 'L', 'R', node.key, Buffer.from(plain))

    assert.ok(uploaded, 'nothing uploaded')
    assert.equal(uploadHeaders!.get('pm-storage-token'), 'TOKEN')
    const token = b64(blocksBody.BlockList[0].Verifier.Token)
    assert.equal(token.length, 32)
    for (let i = 0; i < 32; i++) assert.equal(token[i] ^ code[i], uploaded![i], `verifier byte ${i}`)
    assert.deepEqual(await decryptWithSessionKey(uploaded!, sk), plain)
  } finally {
    globalThis.fetch = realFetch
  }
})

test('data packet is cut out byte for byte, also with a key packet in front', async () => {
  const { dataPacketOf, encryptData } = await import('../src/main/proton/pgp')
  const { encryptSessionKey: esk } = await import('../src/main/proton/pgp')
  const node = await generateKey('p')
  const sk = newSessionKey()
  const plain = new Uint8Array(randomBytes(70000))
  const packet = await encryptData(sk, plain)
  assert.ok(packet instanceof Uint8Array)
  const keyPacket = await esk(sk, node.key.toPublic())
  const both = new Uint8Array([...keyPacket, ...packet])
  assert.deepEqual(dataPacketOf(both), packet)
  assert.deepEqual(await decryptWithSessionKey(packet, sk), plain)
})
