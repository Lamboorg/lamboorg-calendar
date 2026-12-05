# Lamboorg to-do sync format (v1)

For other Lamboorg clients (e.g. the Linux app) to read and write the same file.

## Encryption

```
offset  size  field
0       4     magic "LMB1"
4       1     kdf = 1 (PBKDF2-HMAC-SHA256)
5       4     iterations, uint32 big-endian (600000)
9       16    salt
25      12    AES-GCM nonce (random per write)
37      ...   AES-256-GCM ciphertext + 16-byte tag, AAD = bytes 0..36
```

key = PBKDF2-HMAC-SHA256(passphrase UTF-8, salt, iterations, 32 bytes).
Plaintext = gzip(JSON). Writers keep the salt/iterations of the file they read.

## JSON

```json
{"format":"lamboorg-tasks","version":1,"writtenBy":"<device uuid>","writtenAt":1733400000000,
 "tasks":[{"uuid":"…","title":"Call mom","notes":"","dueUtc":1733493600000,"dueHasTime":true,
           "remindAtUtc":1733493600000,"done":false,"doneAt":null,"createdAt":…,"updatedAt":…,
           "doneChangedAt":…,"deleted":false,"deletedAt":null}]}
```

Times are epoch milliseconds. Unknown fields must be ignored and preserved where possible.

## Merge

Per `uuid`:
- title, notes, due, reminder and `deleted` come from the side with the larger `updatedAt`
  (ties: compare `deleted, title, notes, dueUtc, dueHasTime, remindAtUtc` joined by NUL, larger wins).
- `done`/`doneAt` come from the side with the larger `doneChangedAt`.
- `createdAt` = minimum, `doneChangedAt` = maximum.
- Deleted tasks stay as tombstones for 90 days, then are dropped.

## Transports

- HTTP file (WebDAV or the servers in `server/`): `GET` returns the file + `ETag`, `PUT` with
  `If-Match` (or `If-None-Match: *` for a new file); `412` means re-read, merge and retry.
- Local network: mDNS service `_lamboorg._tcp`, TXT `id=<device uuid>`.
  `PUT /lamboorg/tasks` with your encrypted file; the peer merges and answers with the merged,
  encrypted file (403 = different passphrase).
