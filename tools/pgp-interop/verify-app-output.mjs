// Verifies event parts produced by the Kotlin unit test (PgpInteropTest) with openpgp.js.
import * as openpgp from 'openpgp';
import { readFileSync } from 'node:fs';

const vec = JSON.parse(readFileSync(process.argv[2], 'utf8'));
const app = JSON.parse(readFileSync(process.argv[3], 'utf8'));
const calKey = await openpgp.decryptKey({ privateKey: await openpgp.readPrivateKey({ armoredKey: vec.calendarKey }), passphrase: vec.calendarPassphrase });
const addrKey = await openpgp.readPrivateKey({ armoredKey: vec.addressKey.PrivateKey });

let failures = 0;
const check = (ok, what) => { console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); if (!ok) failures++; };

for (const part of app.parts) {
  const keyPacket = Buffer.from(part.keyPacket, 'base64');
  const data = Buffer.from(part.dataPacket, 'base64');
  const message = await openpgp.readMessage({ binaryMessage: new Uint8Array(Buffer.concat([keyPacket, data])) });
  const { data: clear } = await openpgp.decrypt({ message, decryptionKeys: calKey, format: 'binary' });
  const text = new TextDecoder().decode(clear);
  check(text === part.plaintext, `${part.name}: decrypts to the expected plaintext`);
  const sig = await openpgp.readSignature({ armoredSignature: part.signature });
  const v = await openpgp.verify({ message: await openpgp.createMessage({ binary: new TextEncoder().encode(part.plaintext) }), signature: sig, verificationKeys: addrKey.toPublic() });
  let verified = false;
  try { verified = await v.signatures[0].verified; } catch (e) { console.log('   ', e.message); }
  check(verified, `${part.name}: signature verifies with the address key`);
}
for (const s of app.signatures ?? []) {
  const sig = await openpgp.readSignature({ armoredSignature: s.signature });
  const v = await openpgp.verify({ message: await openpgp.createMessage({ binary: new TextEncoder().encode(s.plaintext) }), signature: sig, verificationKeys: addrKey.toPublic() });
  let verified = false;
  try { verified = await v.signatures[0].verified; } catch (e) { console.log('   ', e.message); }
  check(verified, `${s.name}: detached signature verifies`);
}
if (failures) { console.error(`${failures} interop check(s) failed`); process.exit(1); }
console.log('openpgp.js interop: all good');
