import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { gzipSync, inflateRawSync } from 'node:zlib'
import { dataDir } from './store'

/**
 * Offline speech models (Vosk, same ones as the phone app), downloaded once on first use and
 * repacked as model/… tar.gz, the shape the in-app recognizer (vosk-browser) loads.
 */
const MODELS = {
  en: { name: 'vosk-model-small-en-us-0.15', url: 'https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip', mb: 40 },
  ja: { name: 'vosk-model-small-ja-0.22', url: 'https://alphacephei.com/vosk/models/vosk-model-small-ja-0.22.zip', mb: 48 }
} as const

export type VoiceLang = keyof typeof MODELS

const dir = () => join(dataDir(), 'voice')
const fileOf = (lang: VoiceLang) => join(dir(), `${MODELS[lang].name}.tar.gz`)

export function hasModel(lang: VoiceLang): boolean {
  return existsSync(fileOf(lang))
}

const loading = new Map<VoiceLang, Promise<Uint8Array>>()

export function loadModel(lang: VoiceLang, progress: (text: string) => void): Promise<Uint8Array> {
  if (!MODELS[lang]) throw new Error('Unknown language')
  let p = loading.get(lang)
  if (!p) {
    p = fetchModel(lang, progress).finally(() => loading.delete(lang))
    loading.set(lang, p)
  }
  return p
}

async function fetchModel(lang: VoiceLang, progress: (text: string) => void): Promise<Uint8Array> {
  const file = fileOf(lang)
  if (existsSync(file)) return new Uint8Array(readFileSync(file))
  const m = MODELS[lang]
  progress(`Downloading ${lang === 'ja' ? 'Japanese' : 'English'} speech model (${m.mb} MB, once)…`)
  const res = await fetch(m.url, { signal: AbortSignal.timeout(15 * 60_000) })
  if (!res.ok || !res.body) throw new Error(`Speech model download failed (${res.status})`)
  const total = Number(res.headers.get('content-length')) || m.mb * 1_000_000
  const chunks: Uint8Array[] = []
  let got = 0
  let last = 0
  const reader = res.body.getReader()
  for (;;) {
    const { done, value } = await reader.read()
    if (done) break
    chunks.push(value)
    got += value.length
    const pct = Math.floor((got / total) * 100)
    if (pct !== last) {
      last = pct
      progress(`Downloading speech model… ${Math.min(pct, 100)}%`)
    }
  }
  progress('Unpacking speech model…')
  const tar = zipToTar(Buffer.concat(chunks))
  const gz = gzipSync(tar)
  mkdirSync(dir(), { recursive: true })
  writeFileSync(file + '.tmp', gz)
  renameSync(file + '.tmp', file)
  return new Uint8Array(gz)
}

/** Reads a zip and writes a tar with the top folder renamed to "model/". */
export function zipToTar(zip: Buffer): Buffer {
  let eocd = -1
  for (let i = zip.length - 22; i >= Math.max(0, zip.length - 65_557); i--) {
    if (zip.readUInt32LE(i) === 0x06054b50) {
      eocd = i
      break
    }
  }
  if (eocd < 0) throw new Error('Not a zip file')
  const count = zip.readUInt16LE(eocd + 10)
  let p = zip.readUInt32LE(eocd + 16)
  const parts: Buffer[] = []
  for (let n = 0; n < count; n++) {
    if (zip.readUInt32LE(p) !== 0x02014b50) throw new Error('Broken zip')
    const method = zip.readUInt16LE(p + 10)
    const compSize = zip.readUInt32LE(p + 20)
    const nameLen = zip.readUInt16LE(p + 28)
    const extraLen = zip.readUInt16LE(p + 30)
    const commentLen = zip.readUInt16LE(p + 32)
    const local = zip.readUInt32LE(p + 42)
    const name = zip.toString('utf8', p + 46, p + 46 + nameLen)
    p += 46 + nameLen + extraLen + commentLen
    const slash = name.indexOf('/')
    const rel = slash >= 0 ? name.slice(slash + 1) : name
    if (!rel || name.endsWith('/')) continue
    const lNameLen = zip.readUInt16LE(local + 26)
    const lExtraLen = zip.readUInt16LE(local + 28)
    const start = local + 30 + lNameLen + lExtraLen
    const raw = zip.subarray(start, start + compSize)
    const data = method === 0 ? raw : method === 8 ? inflateRawSync(raw) : null
    if (!data) throw new Error(`Unsupported zip compression (${method})`)
    parts.push(tarHeader(`model/${rel}`, data.length), data, Buffer.alloc((512 - (data.length % 512)) % 512))
  }
  parts.push(Buffer.alloc(1024))
  return Buffer.concat(parts)
}

function tarHeader(path: string, size: number): Buffer {
  const h = Buffer.alloc(512)
  let name = path
  let prefix = ''
  if (Buffer.byteLength(name) > 100) {
    const cut = path.lastIndexOf('/', 154)
    prefix = path.slice(0, cut)
    name = path.slice(cut + 1)
  }
  h.write(name, 0, 100, 'utf8')
  h.write('0000644\0', 100)
  h.write('0000000\0', 108)
  h.write('0000000\0', 116)
  h.write(size.toString(8).padStart(11, '0') + '\0', 124)
  h.write(Math.floor(Date.now() / 1000).toString(8).padStart(11, '0') + '\0', 136)
  h.write('        ', 148)
  h.write('0', 156)
  h.write('ustar\0', 257)
  h.write('00', 263)
  h.write(prefix, 345, 155, 'utf8')
  let sum = 0
  for (const b of h) sum += b
  h.write(sum.toString(8).padStart(6, '0') + '\0 ', 148)
  return h
}
