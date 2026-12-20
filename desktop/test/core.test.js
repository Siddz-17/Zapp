'use strict';
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const http = require('http');
const { ZappServer } = require('../src/core/server');
const { prepareItems, sendItems } = require('../src/core/client');

function tmpdir(tag) { return fs.mkdtempSync(path.join(os.tmpdir(), `zapp-${tag}-`)); }

async function setup({ trusted = false, decide } = {}) {
  const saveDir = tmpdir('recv');
  const trustedIds = new Set(trusted ? ['phone-1'] : []);
  const server = new ZappServer({
    identity: { id: 'mac-1', name: 'Test Mac', platform: 'mac' },
    getSaveDir: () => saveDir,
    isTrusted: (id) => trustedIds.has(id),
    trust: (s) => trustedIds.add(s.id),
    offerTimeoutMs: 1500,
  });
  const events = [];
  for (const e of ['session-start', 'item', 'session-done', 'session-cancel']) server.on(e, (x) => events.push([e, x]));
  if (decide) server.on('offer', (offer, respond) => decide(offer, respond));
  const port = await server.start(0);
  return { server, port, saveDir, events, trustedIds };
}

const phone = { id: 'phone-1', name: 'Pixel', platform: 'android' };

test('sends files, a link and text after the user accepts; files verified and saved', async () => {
  const { server, port, saveDir, events } = await setup({ decide: (o, r) => r({ accepted: true }) });
  const src = tmpdir('send');
  const big = crypto.randomBytes(3 * 1024 * 1024 + 17);
  fs.writeFileSync(path.join(src, 'photo.jpg'), big);
  fs.writeFileSync(path.join(src, 'notes.pdf'), 'pdf-ish');
  fs.writeFileSync(path.join(src, 'empty.txt'), '');
  const items = await prepareItems([
    { path: path.join(src, 'photo.jpg') }, { path: path.join(src, 'notes.pdf') }, { path: path.join(src, 'empty.txt') },
    { text: 'https://example.com/a?b=c' }, { text: 'hello there' },
  ]);
  assert.deepStrictEqual(items.map((i) => i.kind), ['file', 'file', 'file', 'url', 'text']);
  const seen = [];
  await sendItems({ host: '127.0.0.1', port }, phone, items, (e) => seen.push(e.type));
  assert.ok(seen.includes('accepted') && seen.at(-1) === 'done');
  const [batch] = fs.readdirSync(path.join(saveDir, 'Zappy'));
  assert.ok(fs.readFileSync(path.join(saveDir, 'Zappy', batch, 'photo.jpg')).equals(big));
  assert.strictEqual(fs.readFileSync(path.join(saveDir, 'notes.pdf'), 'utf8'), 'pdf-ish');
  assert.strictEqual(fs.statSync(path.join(saveDir, 'empty.txt')).size, 0);
  assert.deepStrictEqual(fs.readdirSync(saveDir).filter((f) => f.endsWith('.part')), []);
  const done = events.filter(([e]) => e === 'session-done');
  assert.strictEqual(done.length, 1);
  assert.strictEqual(events.filter(([e]) => e === 'item').length, 5);
  await server.stop();
});

test('decline is reported to the sender and nothing is saved', async () => {
  const { server, port, saveDir } = await setup({ decide: (o, r) => r({ accepted: false }) });
  const items = await prepareItems([{ text: 'hi' }]);
  await assert.rejects(sendItems({ host: '127.0.0.1', port }, phone, items), /Declined/);
  assert.deepStrictEqual(fs.readdirSync(saveDir), []);
  await server.stop();
});

test('no answer times out', async () => {
  const { server, port } = await setup({ decide: () => {} });
  const items = await prepareItems([{ text: 'hi' }]);
  await assert.rejects(sendItems({ host: '127.0.0.1', port }, phone, items), /No answer/);
  await server.stop();
});

test('"always accept" trusts the sender for next time', async () => {
  let asked = 0;
  const { server, port } = await setup({ decide: (o, r) => { asked++; r({ accepted: true, always: true }); } });
  const items = await prepareItems([{ text: 'one' }]);
  await sendItems({ host: '127.0.0.1', port }, phone, items);
  await sendItems({ host: '127.0.0.1', port }, phone, items);
  assert.strictEqual(asked, 1);
  await server.stop();
});

test('corrupted upload (hash mismatch) is rejected and discarded; duplicate names get suffixes', async () => {
  const { server, port, saveDir } = await setup({ trusted: true });
  fs.writeFileSync(path.join(saveDir, 'a.txt'), 'existing');
  const body = JSON.stringify({ sender: phone, items: [
    { id: 'x', kind: 'file', name: '../../a.txt', size: 5, sha256: crypto.createHash('sha256').update('hello').digest('hex') },
    { id: 'y', kind: 'file', name: 'b.txt', size: 5, sha256: crypto.createHash('sha256').update('hello').digest('hex') },
  ] });
  const offer = await raw(port, 'POST', '/offer', {}, body);
  assert.strictEqual(offer.data.accepted, true);
  const h = { 'X-Zapp-Token': offer.data.token };
  const good = await raw(port, 'PUT', `/upload/${offer.data.sessionId}/x`, h, 'hello');
  assert.strictEqual(good.status, 200);
  assert.strictEqual(fs.readFileSync(path.join(saveDir, 'a (1).txt'), 'utf8'), 'hello'); // path traversal stripped, de-duplicated
  const bad = await raw(port, 'PUT', `/upload/${offer.data.sessionId}/y`, h, 'HELLO');
  assert.strictEqual(bad.status, 422);
  assert.ok(!fs.existsSync(path.join(saveDir, 'b.txt')));
  const again = await raw(port, 'PUT', `/upload/${offer.data.sessionId}/x`, h, 'hello');
  assert.strictEqual(again.status, 409);
  const wrongTok = await raw(port, 'PUT', `/upload/${offer.data.sessionId}/y`, { 'X-Zapp-Token': 'nope' }, 'hello');
  assert.strictEqual(wrongTok.status, 401);
  assert.deepStrictEqual(fs.readdirSync(saveDir).filter((f) => f.endsWith('.part')), []);
  await server.stop();
});

test('rejects malformed offers', async () => {
  const { server, port } = await setup({ trusted: true });
  assert.strictEqual((await raw(port, 'POST', '/offer', {}, '{nope')).status, 400);
  assert.strictEqual((await raw(port, 'POST', '/offer', {}, JSON.stringify({ sender: phone, items: [] }))).status, 400);
  assert.strictEqual((await raw(port, 'POST', '/offer', {}, JSON.stringify({ sender: phone, items: [{ id: 'a', kind: 'exe' }] }))).status, 400);
  const info = await raw(port, 'GET', '/info');
  assert.strictEqual(info.data.platform, 'mac');
  await server.stop();
});

function raw(port, method, p, headers = {}, body = '') {
  return new Promise((resolve, reject) => {
    const b = Buffer.from(body);
    const req = http.request({ host: '127.0.0.1', port, method, path: '/zapp/v1' + p, headers: { ...headers, 'Content-Length': b.length } }, (res) => {
      const c = []; res.on('data', (x) => c.push(x));
      res.on('end', () => { let data = null; try { data = JSON.parse(Buffer.concat(c)); } catch {} resolve({ status: res.statusCode, data }); });
    });
    req.on('error', reject); req.end(b);
  });
}

test('direct connection advertises the real return address without approving transfers', async (t) => {
  const { server, port, trustedIds } = await setup();
  t.after(() => server.stop());
  const nearby = [];
  server.on('nearby', p => nearby.push(p));
  const connect = (portNumber) => fetch('http://127.0.0.1:' + port + '/zapp/v1/connect', {
    method: 'POST', body: JSON.stringify({ ...phone, port: portNumber, host: 'invalid.example' }),
  });
  assert.equal((await connect(80)).status, 400);
  assert.deepEqual(nearby, []);
  assert.equal((await (await connect(45678)).json()).id, 'mac-1');
  assert.deepEqual(nearby, [{ ...phone, host: '127.0.0.1', port: 45678 }]);
  assert.equal(trustedIds.size, 0);
  await assert.rejects(sendItems({ host: '127.0.0.1', port }, phone, await prepareItems([{ text: 'test' }])), /busy/);
});

test('only incoming photos go to Zappy, grouped per transfer with distinct filenames', async t => {
  const { server, port, saveDir } = await setup({ trusted: true });
  t.after(() => server.stop());
  const src = tmpdir('pictures');
  const input = path.join(src, 'one.heic');
  fs.writeFileSync(input, 'original');
  const photos = await prepareItems([{ path: input }, { path: input }]);
  photos[0].mime = 'application/octet-stream';
  const root = tmpdir('custom');
  server.photoDir = path.join(root, 'Zappy');
  for (let i = 0; i < 2; i++) await sendItems({ host: '127.0.0.1', port }, phone, photos);
  const batches = fs.readdirSync(server.photoDir);
  assert.equal(batches.length, 2);
  for (const batch of batches) {
    assert.match(batch, /^\d{4}-\d\d-\d\d \d\d-\d\d-\d\d - [a-f0-9]{8}$/);
    const folder = path.join(server.photoDir, batch);
    assert.deepEqual(fs.readdirSync(folder).sort(), ['one (1).heic', 'one.heic']);
    assert.equal(fs.readFileSync(path.join(folder, 'one.heic'), 'utf8'), 'original');
  }
  assert.deepEqual(fs.readdirSync(src), ['one.heic']);
  assert.deepEqual(fs.readdirSync(saveDir), []);
});
