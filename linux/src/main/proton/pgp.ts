import * as openpgp from 'openpgp'
import { createHmac, randomBytes } from 'node:crypto'

/** OpenPGP helpers in the shapes Proton's APIs use (same operations as the Android Pgp.kt). */

export type Key = openpgp.PrivateKey
export interface SessionKey {
  data: Uint8Array
  algorithm: 'aes256' | 'aes128' | 'aes192'
}

export const b64 = (s: string): Uint8Array => new Uint8Array(Buffer.from(s, 'base64'))
export const e64 = (b: Uint8Array): string => Buffer.from(b).toString('base64')
const utf8 = new TextEncoder()
const fromUtf8 = new TextDecoder()
export const text = (b: Uint8Array) => fromUtf8.decode(b)
export const bytes = (s: string) => utf8.encode(s)

export async function unlock(armoredKey: string, passphrase: string): Promise<Key> {
  const key = await openpgp.readPrivateKey({ armoredKey })
  return key.isDecrypted() ? key : openpgp.decryptKey({ privateKey: key, passphrase })
}

export async function decryptArmored(armoredMessage: string, keys: Key[]): Promise<Uint8Array> {
  const message = await openpgp.readMessage({ armoredMessage })
  const { data } = await openpgp.decrypt({ message, decryptionKeys: keys, format: 'binary' })
  return data as Uint8Array
}

export async function decryptArmoredText(armoredMessage: string, keys: Key[]): Promise<string> {
  return text(await decryptArmored(armoredMessage, keys))
}

/** Proton keeps the key packet and the data packet apart; glue and decrypt. */
export async function decryptSplit(keyPacket: Uint8Array, dataPacket: Uint8Array, keys: Key[]): Promise<Uint8Array> {
  const sk = await sessionKeyOf(keyPacket, keys)
  return decryptWithSessionKey(dataPacket, sk)
}

export async function sessionKeyOf(keyPacket: Uint8Array, keys: Key[]): Promise<SessionKey> {
  const message = await openpgp.readMessage({ binaryMessage: keyPacket })
  const [sk] = await openpgp.decryptSessionKeys({ message, decryptionKeys: keys })
  if (!sk) throw new Error('Could not decrypt session key')
  return { data: sk.data, algorithm: (sk.algorithm as SessionKey['algorithm']) ?? 'aes256' }
}

export async function decryptWithSessionKey(dataPacket: Uint8Array, sk: SessionKey): Promise<Uint8Array> {
  const message = await openpgp.readMessage({ binaryMessage: dataPacket })
  const { data } = await openpgp.decrypt({ message, sessionKeys: sk, format: 'binary' })
  return data as Uint8Array
}

export function newSessionKey(): SessionKey {
  return { data: new Uint8Array(randomBytes(32)), algorithm: 'aes256' }
}

export function encryptionKey(key: Key): openpgp.PublicKey {
  return key.toPublic()
}

/** PKESK packet(s) of [sk] for [recipient]. */
export async function encryptSessionKey(sk: SessionKey, recipient: openpgp.Key): Promise<Uint8Array> {
  return openpgp.encryptSessionKey({ data: sk.data, algorithm: sk.algorithm, encryptionKeys: recipient, format: 'binary' })
}

/** Just the encrypted data packet (SEIPD v1) for [sk], as plain bytes. */
export async function encryptData(sk: SessionKey, data: Uint8Array): Promise<Uint8Array> {
  const message = await openpgp.createMessage({ binary: data })
  const out = await openpgp.encrypt({ message, sessionKey: sk, format: 'binary', config: { aeadProtect: false } })
  if (!(out instanceof Uint8Array)) throw new Error('Encryption did not return bytes')
  return dataPacketOf(out)
}

const SEIPD_TAG = 18

/**
 * Cuts the encrypted data packet out of a binary message, byte for byte. (Re-serialising
 * parsed packets with openpgp gives back an internal stream object, not bytes, which ended up
 * as garbage in the Drive upload.)
 */
export function dataPacketOf(message: Uint8Array): Uint8Array {
  let pos = 0
  while (pos < message.length) {
    const start = pos
    const head = message[pos++]
    if (!(head & 0x80)) throw new Error('Not an OpenPGP packet')
    let tag: number
    let len: number
    if (head & 0x40) {
      tag = head & 0x3f
      const l = message[pos++]
      if (l < 192) len = l
      else if (l < 224) len = ((l - 192) << 8) + message[pos++] + 192
      else if (l === 255) {
        len = ((message[pos] << 24) | (message[pos + 1] << 16) | (message[pos + 2] << 8) | message[pos + 3]) >>> 0
        pos += 4
      } else throw new Error('Streamed OpenPGP packets are not supported here')
    } else {
      tag = (head >> 2) & 0x0f
      const type = head & 0x03
      if (type === 3) throw new Error('Indeterminate packet length')
      const n = type === 0 ? 1 : type === 1 ? 2 : 4
      len = 0
      for (let i = 0; i < n; i++) len = len * 256 + message[pos++]
    }
    const end = pos + len
    if (end > message.length) throw new Error('Truncated OpenPGP packet')
    if (tag === SEIPD_TAG) return message.slice(start, end)
    pos = end
  }
  throw new Error('No encrypted data packet')
}

export async function signDetached(key: Key, data: Uint8Array): Promise<string> {
  const message = await openpgp.createMessage({ binary: data })
  return (await openpgp.sign({ message, signingKeys: key, detached: true, format: 'armored' })) as string
}

export async function signDetachedBinary(key: Key, data: Uint8Array): Promise<Uint8Array> {
  const message = await openpgp.createMessage({ binary: data })
  return (await openpgp.sign({ message, signingKeys: key, detached: true, format: 'binary' })) as Uint8Array
}

export async function encryptArmored(data: Uint8Array, recipient: openpgp.Key, sk?: SessionKey): Promise<string> {
  const message = await openpgp.createMessage({ binary: data })
  return (await openpgp.encrypt({ message, encryptionKeys: recipient, sessionKey: sk, format: 'armored', config: { aeadProtect: false } })) as string
}

export async function encryptAndSignArmored(data: Uint8Array, recipient: openpgp.Key, signer: Key): Promise<string> {
  const message = await openpgp.createMessage({ binary: data })
  return (await openpgp.encrypt({ message, encryptionKeys: recipient, signingKeys: signer, format: 'armored', config: { aeadProtect: false } })) as string
}

/** A new v4 Curve25519 key like the ones Proton Drive makes for folders and files. */
export async function generateKey(passphrase: string): Promise<{ armored: string; key: Key }> {
  const { privateKey } = await openpgp.generateKey({
    type: 'ecc',
    curve: 'curve25519',
    userIDs: [{ name: 'Drive key', email: 'no-reply@proton.me' }],
    passphrase,
    format: 'armored'
  })
  return { armored: privateKey, key: await unlock(privateKey, passphrase) }
}

export function randomPassphrase(): string {
  return randomBytes(32).toString('base64')
}

export function hmacSha256Hex(key: Uint8Array, message: string): string {
  return createHmac('sha256', key).update(message, 'utf8').digest('hex')
}

/** Text of a clearsigned message, only if [armoredKey] signed it. */
export async function readVerifiedCleartext(cleartextMessage: string, armoredKey: string): Promise<string> {
  const message = await openpgp.readCleartextMessage({ cleartextMessage })
  const verificationKeys = await openpgp.readKey({ armoredKey })
  const r = await openpgp.verify({ message, verificationKeys, expectSigned: true })
  await r.signatures[0]?.verified
  return message.getText()
}
