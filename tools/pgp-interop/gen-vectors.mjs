// Generates Proton-shaped test data with openpgp.js, mirroring WebClients'
// calendar crypto (packages/shared/lib/calendar/crypto/encrypt.ts):
// user key -> address key (Token) -> calendar key (member passphrase) -> event parts.
import * as openpgp from 'openpgp';
import { writeFileSync } from 'node:fs';

const out = process.argv[2] ?? '../../app/src/test/resources/proton-vectors.json';
const b64 = (u8) => Buffer.from(u8).toString('base64');

const keyPassword = 'user-key-password-from-fork';
const { privateKey: userArmored } = await openpgp.generateKey({
  type: 'ecc', curve: 'curve25519', userIDs: [{ email: 'not_for_email_use@example.com' }], passphrase: keyPassword,
});
const userKey = await openpgp.decryptKey({ privateKey: await openpgp.readPrivateKey({ armoredKey: userArmored }), passphrase: keyPassword });

const token = Buffer.from(crypto.getRandomValues(new Uint8Array(32))).toString('hex');
const tokenMsg = await openpgp.encrypt({ message: await openpgp.createMessage({ text: token }), encryptionKeys: userKey.toPublic(), signingKeys: userKey });
const tokenSig = await openpgp.sign({ message: await openpgp.createMessage({ text: token }), signingKeys: userKey, detached: true });
const { privateKey: addrArmored } = await openpgp.generateKey({
  type: 'ecc', curve: 'curve25519', userIDs: [{ email: 'daniel@example.com' }], passphrase: token,
});
const addrKey = await openpgp.decryptKey({ privateKey: await openpgp.readPrivateKey({ armoredKey: addrArmored }), passphrase: token });

const calPass = b64(crypto.getRandomValues(new Uint8Array(32)));
const calPassMsg = await openpgp.encrypt({ message: await openpgp.createMessage({ text: calPass }), encryptionKeys: addrKey.toPublic() });
const { privateKey: calArmored } = await openpgp.generateKey({
  type: 'ecc', curve: 'curve25519', userIDs: [{ name: 'Calendar key' }], passphrase: calPass,
});
const calKey = await openpgp.decryptKey({ privateKey: await openpgp.readPrivateKey({ armoredKey: calArmored }), passphrase: calPass });

const vcal = (body) => `BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Proton AG//WebCalendar 5.0.0//EN\r\n${body}\r\nEND:VCALENDAR`;
const sharedSigned = vcal('BEGIN:VEVENT\r\nUID:test-uid-1@proton.me\r\nDTSTAMP:20261201T090000Z\r\nDTSTART;TZID=Asia/Tokyo:20261206T100000\r\nDTEND;TZID=Asia/Tokyo:20261206T113000\r\nSEQUENCE:0\r\nRRULE:FREQ=WEEKLY;BYDAY=SA;COUNT=5\r\nEND:VEVENT');
const sharedEncrypted = vcal('BEGIN:VEVENT\r\nUID:test-uid-1@proton.me\r\nDTSTAMP:20261201T090000Z\r\nCREATED:20261201T090000Z\r\nSUMMARY:Dentist 歯医者\r\nLOCATION:Kyoto\r\nDESCRIPTION:Bring the card\\, and arrive early\r\nEND:VEVENT');

const enc = new TextEncoder();
const sessionKey = await openpgp.generateSessionKey({ encryptionKeys: calKey.toPublic() });
const keyPacket = await openpgp.encryptSessionKey({ ...sessionKey, encryptionKeys: calKey.toPublic(), format: 'binary' });
const dataPacket = await openpgp.encrypt({
  message: await openpgp.createMessage({ binary: enc.encode(sharedEncrypted) }), sessionKey, format: 'binary',
});
const encSig = await openpgp.sign({ message: await openpgp.createMessage({ binary: enc.encode(sharedEncrypted) }), signingKeys: addrKey, detached: true });
const signedSig = await openpgp.sign({ message: await openpgp.createMessage({ binary: enc.encode(sharedSigned) }), signingKeys: addrKey, detached: true });

writeFileSync(out, JSON.stringify({
  keyPassword,
  userKey: userArmored,
  addressKey: { PrivateKey: addrArmored, Token: tokenMsg, Signature: tokenSig },
  calendarKey: calArmored,
  memberPassphrase: calPassMsg,
  calendarPassphrase: calPass,
  event: {
    SharedKeyPacket: b64(keyPacket),
    SharedEvents: [
      { Type: 2, Data: sharedSigned, Signature: signedSig },
      { Type: 3, Data: b64(dataPacket), Signature: encSig },
    ],
  },
  expected: { sharedEncrypted, sessionKeyAlgorithm: sessionKey.algorithm },
}, null, 2));
console.log('wrote', out);
