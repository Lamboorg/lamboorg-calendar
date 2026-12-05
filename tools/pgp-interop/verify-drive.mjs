// Checks Drive-style OpenPGP output from the app (node keys, signed+encrypted names, blocks).
import * as openpgp from 'openpgp';
import { readFileSync } from 'node:fs';
import { createHmac } from 'node:crypto';

const d = JSON.parse(readFileSync(process.argv[2], 'utf8'));
let fails = 0;
const check = (ok, what) => { console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); if (!ok) fails++; };

const key = await openpgp.decryptKey({ privateKey: await openpgp.readPrivateKey({ armoredKey: d.key }), passphrase: d.pass });
check(key.isDecrypted() && ['eddsa', 'eddsaLegacy'].includes(key.getAlgorithmInfo().algorithm), 'node key: EdDSA legacy, unlocks with passphrase');
check((await key.getEncryptionKey()).getAlgorithmInfo().algorithm === 'ecdh', 'node key: ECDH encryption subkey');
check(key.getUserIDs()[0] === 'Drive key', 'node key: user ID "Drive key"');
const signerPub = await openpgp.readKey({ armoredKey: d.signerPub });

const m1 = await openpgp.decrypt({ message: await openpgp.readMessage({ armoredMessage: d.signedEncrypted }), decryptionKeys: key, verificationKeys: signerPub, expectSigned: true });
check(m1.data === 'Lamboorg', 'signed+encrypted name decrypts and verifies');

const sk = { data: Buffer.from(d.sessionKey, 'base64'), algorithm: openpgp.enums.read(openpgp.enums.symmetric, d.skAlgo) };
const blockMsg = await openpgp.readMessage({ binaryMessage: Buffer.from(d.dataPacket, 'base64') });
const { data: block } = await openpgp.decrypt({ message: blockMsg, sessionKeys: sk, format: 'binary' });
check(Buffer.from(block).toString() === 'hello drive block ü', 'block decrypts with session key');

const sigMsg = await openpgp.decrypt({ message: await openpgp.readMessage({ armoredMessage: d.encryptedWithSk }), decryptionKeys: key, format: 'binary' });
const sig = await openpgp.readSignature({ binarySignature: sigMsg.data });
const v = await openpgp.verify({ message: await openpgp.createMessage({ binary: block }), signature: sig, verificationKeys: signerPub });
check(await v.signatures[0].verified.catch(() => false), 'encrypted block signature decrypts (node key) and verifies');

const skSig = await openpgp.readSignature({ armoredSignature: d.skSig });
const v2 = await openpgp.verify({ message: await openpgp.createMessage({ binary: sk.data }), signature: skSig, verificationKeys: key.toPublic() });
check(await v2.signatures[0].verified.catch(() => false), 'content key packet signature by node key verifies');

// Encrypt something to the app's key with openpgp.js, like the server/web would.
const toApp = await openpgp.encrypt({ message: await openpgp.createMessage({ text: 'from openpgp.js' }), encryptionKeys: key.toPublic() });
console.log('TO_APP=' + Buffer.from(toApp).toString('base64'));
check(createHmac('sha256', 'key').update('Lamboorg').digest('hex').length === 64, 'hmac available');
if (fails) process.exit(1);
