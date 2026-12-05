import { createCipheriv, createDecipheriv, pbkdf2, randomBytes } from 'node:crypto'
import { gunzipSync, gzipSync } from 'node:zlib'
import { promisify } from 'node:util'

/**
 * End-to-end encryption of the to-do sync file, byte-for-byte the same as Android (SyncCrypto.kt):
 *   "LMB1" | kdf=1 | iterations u32 BE | salt[16] | nonce[12] | AES-256-GCM(gzip(json)) + tag[16]
 *   key = PBKDF2-HMAC-SHA256(passphrase, salt, iterations), AAD = the 37-byte header
 */
export const HEADER = 37
export const DEFAULT_ITERATIONS = 600_000
const MAGIC = Buffer.from('LMB1', 'ascii')

export class WrongPassphraseError extends Error {
  constructor() {
    super('Wrong sync passphrase (the data was encrypted with a different one)')
  }
}

export class NotSyncFileError extends Error {
  constructor() {
    super('Not a Lamboorg sync file')
  }
}

export interface Header {
  iterations: number
  salt: Buffer
}

export function readHeader(blob: Buffer): Header {
  if (blob.length < HEADER + 16 || !blob.subarray(0, 4).equals(MAGIC) || blob[4] !== 1) throw new NotSyncFileError()
  return { iterations: blob.readUInt32BE(5), salt: Buffer.from(blob.subarray(9, 25)) }
}

export function newHeader(): Header {
  return { iterations: DEFAULT_ITERATIONS, salt: randomBytes(16) }
}

export async function deriveKey(passphrase: string, h: Header): Promise<Buffer> {
  return promisify(pbkdf2)(Buffer.from(passphrase, 'utf8'), h.salt, h.iterations, 32, 'sha256')
}

export function encrypt(plain: Buffer, key: Buffer, h: Header): Buffer {
  const nonce = randomBytes(12)
  const header = Buffer.alloc(HEADER)
  MAGIC.copy(header, 0)
  header[4] = 1
  header.writeUInt32BE(h.iterations, 5)
  h.salt.copy(header, 9)
  nonce.copy(header, 25)
  const c = createCipheriv('aes-256-gcm', key, nonce)
  c.setAAD(header)
  const body = Buffer.concat([c.update(gzipSync(plain)), c.final(), c.getAuthTag()])
  return Buffer.concat([header, body])
}

export function decrypt(blob: Buffer, key: Buffer): Buffer {
  readHeader(blob)
  const nonce = blob.subarray(25, 37)
  const tag = blob.subarray(blob.length - 16)
  const d = createDecipheriv('aes-256-gcm', key, nonce)
  d.setAAD(blob.subarray(0, HEADER))
  d.setAuthTag(tag)
  let plain: Buffer
  try {
    plain = Buffer.concat([d.update(blob.subarray(HEADER, blob.length - 16)), d.final()])
  } catch {
    throw new WrongPassphraseError()
  }
  return gunzipSync(plain)
}
