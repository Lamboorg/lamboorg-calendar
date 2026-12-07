import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { randomBytes } from 'node:crypto'
import { bcryptHash, expandHash, hashPassword, mailboxPassword, modPow, proofs, readModulus, toBig, toLe } from '../src/main/proton/srp'

// Same checks as the Android SrpTest.
const res = (f: string) => readFileSync(`../app/src/test/resources/${f}`, 'utf8')

test('verifies Proton modulus signature', async () => {
  assert.equal((await readModulus(res('srp-modulus-signed.txt'))).toString('base64'), res('srp-modulus.txt').trim())
  await assert.rejects(readModulus(res('srp-modulus-signed.txt').replace('W2z5', 'W2z6')))
})

test('bcrypt matches reference', () => {
  assert.equal(bcryptHash('abc123', Buffer.from('0123456789abcdef')), '$2y$10$KBCwKxOzLha2MUDgW0PjXeWmAgWdbY1YxyFaXKMVS8bXIUxAv52w2')
  assert.equal(mailboxPassword('abc123', Buffer.from('0123456789abcdef').toString('base64')), 'WmAgWdbY1YxyFaXKMVS8bXIUxAv52w2')
})

test('handshake agrees with server side', async () => {
  const modulus = await readModulus(res('srp-modulus-signed.txt'))
  const n = toBig(modulus)
  const g = 2n
  const hashed = hashPassword('abc123', 'yKlc5/CvObfoiw==', modulus)
  const v = modPow(g, toBig(hashed), n)
  const k = toBig(expandHash(Buffer.concat([toLe(g), modulus]))) % n
  const b = toBig(randomBytes(256)) % n
  const bPub = toLe((k * v + modPow(g, b, n)) % n)
  const p = proofs(modulus, bPub, hashed)
  const u = toBig(expandHash(Buffer.concat([p.clientEphemeral, bPub])))
  const s = toLe(modPow((toBig(p.clientEphemeral) * modPow(v, u, n)) % n, b, n))
  const m1 = expandHash(Buffer.concat([p.clientEphemeral, bPub, s]))
  assert.deepEqual(p.clientProof, m1)
  assert.deepEqual(p.expectedServerProof, expandHash(Buffer.concat([p.clientEphemeral, m1, s])))
})
