import { createHash } from 'node:crypto'
import { ProtonApi, ProtonError, type Json, protonFetch } from '../proton/api'
import type { Keyring } from '../proton/keyring'
import {
  b64,
  bytes,
  decryptArmored,
  decryptArmoredText,
  decryptWithSessionKey,
  e64,
  encryptAndSignArmored,
  encryptArmored,
  encryptData,
  encryptSessionKey,
  generateKey,
  hmacSha256Hex,
  newSessionKey,
  randomPassphrase,
  sessionKeyOf,
  signDetached,
  signDetachedBinary,
  unlock,
  type Key
} from '../proton/pgp'
import type { Remote, SyncBackend } from './backends'

/**
 * The to-do file in your own Proton Drive (My files › Lamboorg › lamboorg-tasks.lmb), with
 * the Proton sign-in. Same steps as the Android ProtonDriveBackend.kt / Proton's Drive SDK.
 */
const FOLDER = 'Lamboorg'
const FILE = 'lamboorg-tasks.lmb'
const TYPE_FOLDER = 1
const TYPE_FILE = 2
const ALREADY_EXISTS = 2500
const NOT_FOUND = 2501
const MAX_BLOCK = 4 * 1024 * 1024

/** Storage answers errors as JSON; keep its message so a failure says what went wrong. */
async function errorText(r: Response): Promise<string> {
  const text = await r.text().catch(() => '')
  try {
    const j = JSON.parse(text)
    if (j?.Error) return `: ${j.Error}`
  } catch {
    /* not JSON */
  }
  return text ? `: ${text.slice(0, 120)}` : ''
}
const FRESH_DRAFT_SECONDS = 90

interface Node {
  link: Json
  key: Key
  id: string
}

interface Ctx {
  volumeId: string
  shareId: string
  addressId: string
  email: string
  address: Key
  folder: Node
  folderHashKey: Uint8Array
}

export class ProtonDriveBackend implements SyncBackend {
  readonly label = 'Proton Drive'
  private cached: Ctx | null = null

  constructor(
    private api: ProtonApi,
    private keyring: Keyring
  ) {}

  private async links(volumeId: string, ids: string[]): Promise<Json[]> {
    const out: Json[] = []
    for (let i = 0; i < ids.length; i += 50) out.push(...((await this.api.post(`/drive/v2/volumes/${volumeId}/links`, { LinkIDs: ids.slice(i, i + 50) })).Links ?? []))
    return out
  }

  private async unlockNode(link: Json, parents: Key[]): Promise<Node> {
    const l = link.Link
    if (!l?.NodePassphrase || !l?.NodeKey) throw new Error('Bad Drive link')
    const pass = await decryptArmoredText(l.NodePassphrase, parents)
    return { link, key: await unlock(l.NodeKey, pass), id: l.LinkID }
  }

  private async hashKey(link: Json, key: Key): Promise<Uint8Array> {
    if (!link.Folder?.NodeHashKey) throw new Error('No hash key')
    return decryptArmored(link.Folder.NodeHashKey, [key])
  }

  private async findChild(volumeId: string, parentId: string, hash: string, type: number): Promise<Json | null> {
    try {
      const r = await this.api.post(`/drive/v2/volumes/${volumeId}/links/${parentId}/checkAvailableHashes`, { Hashes: [hash] })
      if ((r.AvailableHashes ?? []).includes(hash)) return null
    } catch {
      /* fall back to listing */
    }
    let anchor: string | null = null
    for (;;) {
      const r: Json = await this.api.get(`/drive/v2/volumes/${volumeId}/folders/${parentId}/children`, anchor ? { AnchorID: anchor } : {})
      const hit = (await this.links(volumeId, r.LinkIDs ?? [])).find((l) => l.Link?.NameHash === hash && l.Link?.Type === type && (l.Link?.State ?? 1) === 1)
      if (hit) return hit
      if (!r.More || !r.AnchorID) return null
      anchor = r.AnchorID
    }
  }

  private async ctx(create: boolean): Promise<Ctx | null> {
    if (this.cached) return this.cached
    const c = await this.context(create)
    if (c) this.cached = c
    return c
  }

  private async context(create: boolean): Promise<Ctx | null> {
    let my: Json
    try {
      my = await this.api.get('/drive/v2/shares/my-files')
    } catch (e) {
      if (e instanceof ProtonError && e.code === NOT_FOUND) throw new Error("Your Proton Drive isn't set up yet. Open drive.proton.me once, then sync again.")
      throw e
    }
    const volumeId: string = my.Volume?.VolumeID
    const share = my.Share
    if (!volumeId || !share?.AddressID) throw new Error('No Drive volume')
    const addressKeys = await this.keyring.addressKeys(share.AddressID)
    const email = (await this.keyring.addressEmail(share.AddressID)) ?? share.CreatorEmail
    if (!email) throw new Error('No address email')
    const shareKey = await unlock(share.Key, await decryptArmoredText(share.Passphrase, addressKeys))
    const rootId: string = my.Link?.Link?.LinkID
    const [rootLink] = await this.links(volumeId, [rootId])
    if (!rootLink) throw new Error('Root folder not found')
    const root = await this.unlockNode(rootLink, [shareKey])
    const rootHash = await this.hashKey(rootLink, root.key)
    const folderHash = hmacSha256Hex(rootHash, FOLDER)
    let folderLink = await this.findChild(volumeId, root.id, folderHash, TYPE_FOLDER)
    if (!folderLink) {
      if (!create) return null
      await this.createFolder(volumeId, root, rootHash, email, addressKeys[0])
      folderLink = await this.findChild(volumeId, root.id, folderHash, TYPE_FOLDER)
      if (!folderLink) throw new Error("Couldn't create the Lamboorg folder")
    }
    const folder = await this.unlockNode(folderLink, [root.key])
    return { volumeId, shareId: share.ShareID ?? '', addressId: share.AddressID, email, address: addressKeys[0], folder, folderHashKey: await this.hashKey(folderLink, folder.key) }
  }

  private async createFolder(volumeId: string, parent: Node, parentHashKey: Uint8Array, email: string, address: Key): Promise<void> {
    const pass = randomPassphrase()
    const { armored, key } = await generateKey(pass)
    const parentPub = parent.key.toPublic()
    try {
      await this.api.post(`/drive/v2/volumes/${volumeId}/folders`, {
        ParentLinkID: parent.id,
        NodeKey: armored,
        NodeHashKey: await encryptAndSignArmored(bytes(randomPassphrase()), key.toPublic(), key),
        NodePassphrase: await encryptArmored(bytes(pass), parentPub),
        NodePassphraseSignature: await signDetached(address, bytes(pass)),
        SignatureEmail: email,
        Name: await encryptAndSignArmored(bytes(FOLDER), parentPub, address),
        Hash: hmacSha256Hex(parentHashKey, FOLDER)
      })
    } catch (e) {
      if (!(e instanceof ProtonError && e.code === ALREADY_EXISTS)) throw e
    }
  }

  async read(): Promise<Remote | null> {
    const c = await this.ctx(false)
    if (!c) return null
    const file = await this.findChild(c.volumeId, c.folder.id, hmacSha256Hex(c.folderHashKey, FILE), TYPE_FILE)
    const linkId: string | undefined = file?.Link?.LinkID
    const revisionId: string | undefined = file?.File?.ActiveRevision?.RevisionID
    if (!file || !linkId || !revisionId) return null
    const node = await this.unlockNode(file, [c.folder.key])
    const sk = await sessionKeyOf(b64(file.File.ContentKeyPacket), [node.key])
    const blocks: Json[] = []
    for (let from = 1; ; ) {
      const rev = await this.api.get(`/drive/v2/volumes/${c.volumeId}/files/${linkId}/revisions/${revisionId}`, { PageSize: 20, FromBlockIndex: from })
      const page: Json[] = rev.Revision?.Blocks ?? []
      if (!page.length) break
      blocks.push(...page)
      from = Math.max(...page.map((b) => b.Index ?? 0)) + 1
      if (page.length < 20) break
    }
    const parts: Buffer[] = []
    for (const b of blocks.sort((x, y) => (x.Index ?? 0) - (y.Index ?? 0))) {
      const enc = await this.download(b.BareURL ?? b.URL, b.Token ?? '')
      parts.push(Buffer.from(await decryptWithSessionKey(enc, sk)))
    }
    const out = Buffer.concat(parts)
    return out.length ? { bytes: out, version: revisionId } : null
  }

  async write(plain: Buffer, expectedVersion: string | null): Promise<boolean> {
    if (plain.length > MAX_BLOCK) throw new Error('To-do file too big for one Drive block')
    const c = await this.ctx(true)
    if (!c) throw new Error('No Drive folder')
    const fileHash = hmacSha256Hex(c.folderHashKey, FILE)
    const existing = await this.findChild(c.volumeId, c.folder.id, fileHash, TYPE_FILE)
    let linkId: string
    let revisionId: string
    let key: Key
    let draftFile = false
    if (!existing) {
      if (expectedVersion) return false
      const pass = randomPassphrase()
      const gen = await generateKey(pass)
      const folderPub = c.folder.key.toPublic()
      const sk = newSessionKey()
      let res: Json
      try {
        res = await this.api.post(`/drive/v2/volumes/${c.volumeId}/files`, {
          ParentLinkID: c.folder.id,
          Name: await encryptAndSignArmored(bytes(FILE), folderPub, c.address),
          Hash: fileHash,
          MIMEType: 'application/octet-stream',
          ClientUID: null,
          IntendedUploadSize: null,
          NodeKey: gen.armored,
          NodePassphrase: await encryptArmored(bytes(pass), folderPub),
          NodePassphraseSignature: await signDetached(c.address, bytes(pass)),
          ContentKeyPacket: e64(await encryptSessionKey(sk, gen.key.toPublic())),
          ContentKeyPacketSignature: await signDetached(gen.key, sk.data),
          SignatureAddress: c.email
        })
      } catch (e) {
        if (e instanceof ProtonError && e.code === ALREADY_EXISTS) {
          const conflict: string | undefined = e.body?.Details?.ConflictLinkID
          if (conflict) {
            const [l] = await this.links(c.volumeId, [conflict])
            if (!l?.File?.ActiveRevision) await this.deleteDraft(c.volumeId, conflict)
          }
          return false
        }
        throw e
      }
      linkId = res.File?.ID
      revisionId = res.File?.RevisionID
      if (!linkId || !revisionId) throw new Error('Drive returned no file ID')
      key = gen.key
      draftFile = true
    } else {
      const active: string | undefined = existing.File?.ActiveRevision?.RevisionID
      if (expectedVersion && active !== expectedVersion) return false
      linkId = existing.Link.LinkID
      key = (await this.unlockNode(existing, [c.folder.key])).key
      revisionId = await this.newRevision(c, linkId, active ?? null)
    }
    try {
      await this.uploadAndCommit(c, linkId, revisionId, key, plain)
    } catch (e) {
      try {
        if (draftFile) await this.deleteDraft(c.volumeId, linkId)
        else await this.deleteRevision(c, linkId, revisionId)
      } catch {
        /* best effort */
      }
      throw e
    }
    return true
  }

  /**
   * Starts a new revision. An upload that died half-way leaves a draft revision behind and
   * Drive refuses new ones while it exists, so stale drafts get deleted and we try once more.
   */
  private async newRevision(c: Ctx, linkId: string, active: string | null): Promise<string> {
    const create = async (): Promise<string> => {
      const res = await this.api.post(`/drive/v2/volumes/${c.volumeId}/files/${linkId}/revisions`, { CurrentRevisionID: active, ClientUID: null, IntendedUploadSize: null })
      const id: string | undefined = res.Revision?.ID
      if (!id) throw new Error('Drive returned no revision ID')
      return id
    }
    try {
      return await create()
    } catch (e) {
      if (!(e instanceof ProtonError) || !(e.code === ALREADY_EXISTS || /draft/i.test(e.message))) throw e
      await this.clearDrafts(c, linkId, e)
      return create()
    }
  }

  private async clearDrafts(c: Ctx, linkId: string, cause: ProtonError): Promise<void> {
    let listed: Json | null = await this.api.get(`/drive/v2/volumes/${c.volumeId}/files/${linkId}/revisions`).catch(() => null)
    if (!listed && c.shareId) listed = await this.api.get(`/drive/shares/${c.shareId}/files/${linkId}/revisions`).catch(() => null)
    const stale = new Set<string>()
    let fresh = false
    const now = Date.now() / 1000
    for (const r of (listed?.Revisions ?? []) as Json[]) {
      if (!r?.ID || !(r.State === 0 || String(r.State).toLowerCase() === 'draft' || r.State === '0')) continue
      if (now - (Number(r.CreateTime) || 0) < FRESH_DRAFT_SECONDS) fresh = true
      else stale.add(r.ID)
    }
    const fromDetails: string | undefined = cause.body?.Details?.ConflictDraftRevisionID
    if (!listed && fromDetails) stale.add(fromDetails)
    if (!stale.size) {
      if (fresh) throw new Error('Another device is saving to Proton Drive right now, trying again shortly')
      throw cause
    }
    for (const id of stale) await this.deleteRevision(c, linkId, id).catch(() => undefined)
  }

  private async deleteRevision(c: Ctx, linkId: string, revisionId: string): Promise<void> {
    await this.api.delete(`/drive/v2/volumes/${c.volumeId}/files/${linkId}/revisions/${revisionId}`)
  }

  private async uploadAndCommit(c: Ctx, linkId: string, revisionId: string, key: Key, plain: Buffer): Promise<void> {
    const v = await this.api.get(`/drive/v2/volumes/${c.volumeId}/links/${linkId}/revisions/${revisionId}/verification`)
    const sk = await sessionKeyOf(b64(v.ContentKeyPacket), [key])
    const code = b64(v.VerificationCode)
    const encrypted = await encryptData(sk, plain)
    const encSignature = await encryptArmored(await signDetachedBinary(c.address, plain), key.toPublic(), sk)
    const token = new Uint8Array(code.length).map((_, i) => code[i] ^ (encrypted[i] ?? 0))
    const links = await this.api.post('/drive/blocks', {
      AddressID: c.addressId,
      VolumeID: c.volumeId,
      LinkID: linkId,
      RevisionID: revisionId,
      BlockList: [{ Index: 1, EncSignature: encSignature, Verifier: { Token: e64(token) } }],
      ThumbnailList: []
    })
    const link = links.UploadLinks?.[0]
    if (!link) throw new Error('No upload link')
    await this.upload(link.BareURL ?? link.URL, link.Token ?? '', encrypted)
    const manifest = createHash('sha256').update(encrypted).digest()
    const sha1 = createHash('sha1').update(plain).digest('hex')
    const xattr = JSON.stringify({ Common: { ModificationTime: new Date().toISOString(), Size: plain.length, BlockSizes: [plain.length], Digests: { SHA1: sha1 } } })
    await this.api.put(`/drive/v2/volumes/${c.volumeId}/files/${linkId}/revisions/${revisionId}`, {
      ManifestSignature: await signDetached(c.address, manifest),
      SignatureAddress: c.email,
      XAttr: await encryptAndSignArmored(bytes(xattr), key.toPublic(), c.address),
      ChecksumVerified: false,
      Photo: null
    })
  }

  private async deleteDraft(volumeId: string, linkId: string): Promise<void> {
    await this.api.post(`/drive/v2/volumes/${volumeId}/delete_multiple`, { LinkIDs: [linkId] })
  }

  private async download(url: string, token: string): Promise<Uint8Array> {
    const r = await protonFetch(url, { headers: { 'pm-storage-token': token }, signal: AbortSignal.timeout(60_000) })
    if (!r.ok) throw new Error(`Drive block download failed (${r.status}${await errorText(r)})`)
    return new Uint8Array(await r.arrayBuffer())
  }

  private async upload(url: string, token: string, data: Uint8Array): Promise<void> {
    const form = new FormData()
    form.append('Block', new Blob([data as BlobPart], { type: 'application/octet-stream' }), 'blob')
    const r = await protonFetch(url, { method: 'POST', headers: { 'pm-storage-token': token }, body: form, signal: AbortSignal.timeout(60_000) })
    if (!r.ok) throw new Error(`Drive block upload failed (${r.status}${await errorText(r)})`)
  }
}
