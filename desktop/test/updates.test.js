const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const { validate } = require('../src/updates');
const { publicKey, privateKey } = crypto.generateKeyPairSync('ed25519');
const manifest = JSON.stringify({ tag: 'v1.1.21', hashes: {
  'Zapp-arm64.zip': 'a'.repeat(64), 'Zapp-Windows.exe': 'b'.repeat(64),
} });
const signature = crypto.sign(null, Buffer.from(manifest), privateKey).toString('base64');
const check = (version, platform, arch, body = manifest) => validate(body, signature, version, platform, arch, publicKey);

test('signed updates select the correct package and skip equal or older builds', () => {
  assert.equal(check('1.1.9', 'darwin', 'arm64').name, 'Zapp-arm64.zip');
  assert.equal(check('1.1.9', 'win32', 'x64').name, 'Zapp-Windows.exe');
  assert.equal(check('1.1.21', 'darwin', 'arm64'), null);
  assert.equal(check('1.1.22', 'darwin', 'arm64'), null);
});
test('rejects modified or missing update entries', () => {
  assert.throws(() => check('1.1.1', 'win32', 'x64', manifest + ' '), /signature/);
  assert.throws(() => check('1.1.1', 'darwin', 'x64'), /digest/);
});
