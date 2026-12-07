import { createHash, randomBytes } from 'node:crypto'
import bcrypt from 'bcryptjs'
import { readVerifiedCleartext } from './pgp'

/**
 * Proton's SRP-6a variant (as in ProtonMail/go-srp, same as the Android ProtonSrp.kt):
 * 2048-bit modulus signed by Proton, little-endian numbers, SHA-512 expandHash, bcrypt.
 * The password never leaves this computer; Proton only gets a proof.
 */
const BITS = 2048
const LEN = BITS / 8
const G = 2n

export const MODULUS_KEY = `-----BEGIN PGP PUBLIC KEY BLOCK-----

xjMEXAHLgxYJKwYBBAHaRw8BAQdAFurWXXwjTemqjD7CXjXVyKf0of7n9Ctm
L8v9enkzggHNEnByb3RvbkBzcnAubW9kdWx1c8J3BBAWCgApBQJcAcuDBgsJ
BwgDAgkQNQWFxOlRjyYEFQgKAgMWAgECGQECGwMCHgEAAPGRAP9sauJsW12U
MnTQUZpsbJb53d0Wv55mZIIiJL2XulpWPQD/V6NglBd96lZKBmInSXX/kXat
Sv+y0io+LR8i2+jV+AbOOARcAcuDEgorBgEEAZdVAQUBAQdAeJHUz1c9+KfE
kSIgcBRE3WuXC4oj5a2/U3oASExGDW4DAQgHwmEEGBYIABMFAlwBy4MJEDUF
hcTpUY8mAhsMAAD/XQD8DxNI6E78meodQI+wLsrKLeHn32iLvUqJbVDhfWSU
WO4BAMcm1u02t4VKw++ttECPt+HUgPUq5pqQWe5Q2cW4TMsE
=Y4Mw
-----END PGP PUBLIC KEY BLOCK-----
`

export function expandHash(data: Uint8Array): Buffer {
  const parts: Buffer[] = []
  for (let i = 0; i < 4; i++) parts.push(createHash('sha512').update(data).update(Buffer.from([i])).digest())
  return Buffer.concat(parts)
}

const BCRYPT_ALPHABET = './ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789'

/** bcrypt's own base64 (no padding). */
function bcryptBase64(b: Uint8Array): string {
  let out = ''
  let i = 0
  while (i < b.length) {
    const c1 = b[i++]
    out += BCRYPT_ALPHABET[(c1 >> 2) & 0x3f]
    let c = (c1 & 0x03) << 4
    if (i >= b.length) {
      out += BCRYPT_ALPHABET[c]
      break
    }
    const c2 = b[i++]
    c |= (c2 >> 4) & 0x0f
    out += BCRYPT_ALPHABET[c]
    c = (c2 & 0x0f) << 2
    if (i >= b.length) {
      out += BCRYPT_ALPHABET[c]
      break
    }
    const c3 = b[i++]
    c |= (c3 >> 6) & 0x03
    out += BCRYPT_ALPHABET[c] + BCRYPT_ALPHABET[c3 & 0x3f]
  }
  return out
}

/** bcrypt cost 10 with "$2y$" prefix; returns the 60-character string. */
export function bcryptHash(password: string, salt16: Uint8Array): string {
  const salt = '$2a$10$' + bcryptBase64(salt16.subarray(0, 16)).slice(0, 22)
  return '$2y$' + bcrypt.hashSync(password, salt).slice(4)
}

export function hashPassword(password: string, saltB64: string, modulus: Uint8Array): Buffer {
  const salt = Buffer.concat([Buffer.from(saltB64, 'base64'), Buffer.from('proton', 'ascii')]).subarray(0, 16)
  const crypted = Buffer.from(bcryptHash(password, salt), 'ascii')
  return expandHash(Buffer.concat([crypted, Buffer.from(modulus)]))
}

export function mailboxPassword(password: string, keySaltB64: string): string {
  const h = bcryptHash(password, Buffer.from(keySaltB64, 'base64'))
  return h.slice(h.length - 31)
}

export function toBig(le: Uint8Array): bigint {
  let n = 0n
  for (let i = le.length - 1; i >= 0; i--) n = (n << 8n) | BigInt(le[i])
  return n
}

export function toLe(n: bigint, len = LEN): Buffer {
  const out = Buffer.alloc(len)
  let x = n
  for (let i = 0; i < len && x > 0n; i++) {
    out[i] = Number(x & 0xffn)
    x >>= 8n
  }
  return out
}

export function modPow(base: bigint, exp: bigint, mod: bigint): bigint {
  let result = 1n
  let b = ((base % mod) + mod) % mod
  let e = exp
  while (e > 0n) {
    if (e & 1n) result = (result * b) % mod
    b = (b * b) % mod
    e >>= 1n
  }
  return result
}

const mod = (a: bigint, m: bigint) => ((a % m) + m) % m

export async function readModulus(signedModulus: string): Promise<Buffer> {
  let textOut: string
  try {
    textOut = await readVerifiedCleartext(signedModulus, MODULUS_KEY)
  } catch {
    throw new Error("Proton's SRP modulus signature didn't verify")
  }
  return Buffer.from(textOut.trim(), 'base64')
}

export interface Proofs {
  clientEphemeral: Buffer
  clientProof: Buffer
  expectedServerProof: Buffer
}

function bitLength(n: bigint): number {
  return n.toString(2).length
}

export function proofs(modulusLe: Uint8Array, serverEphemeralLe: Uint8Array, hashedPassword: Uint8Array, secret?: bigint): Proofs {
  const n = toBig(modulusLe)
  const nMinus1 = n - 1n
  const b = toBig(serverEphemeralLe)
  if (bitLength(n) !== BITS) throw new Error('SRP modulus has the wrong size')
  if ((n & 7n) !== 3n) throw new Error('SRP modulus is not 3 mod 8')
  if (!(b > 1n && b < nMinus1)) throw new Error('SRP server ephemeral out of bounds')
  const k = mod(toBig(expandHash(Buffer.concat([toLe(G), toLe(n)]))), n)
  if (!(k > 1n && k < nMinus1)) throw new Error('SRP multiplier out of bounds')
  const x = toBig(hashedPassword)
  const lower = BigInt(BITS * 2)
  for (;;) {
    const a = secret ?? mod(toBig(randomBytes(LEN)), nMinus1)
    if (a <= lower || a >= nMinus1) {
      if (secret != null) throw new Error('bad test secret')
      continue
    }
    const aLe = toLe(modPow(G, a, n))
    const bLe = toLe(b)
    const u = toBig(expandHash(Buffer.concat([aLe, bLe])))
    if (u === 0n) {
      if (secret != null) throw new Error('bad test secret')
      continue
    }
    const base = mod(b - mod(k * modPow(G, x, n), n), n)
    const exponent = mod(mod(u * x, nMinus1) + a, nMinus1)
    const s = toLe(modPow(base, exponent, n))
    const m1 = expandHash(Buffer.concat([aLe, bLe, s]))
    const m2 = expandHash(Buffer.concat([aLe, m1, s]))
    return { clientEphemeral: aLe, clientProof: m1, expectedServerProof: m2 }
  }
}
