'use strict';
const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { EventEmitter } = require('events');
const { API, MAX_ITEMS, MAX_OFFER_BYTES, MAX_TEXT, guessMime, sanitizeName, uniquePath } = require('./util');

/**
 * Zapp receiver. Events:
 *  'offer'          (offer, respond({accepted, always}))   — only for untrusted senders
 *  'offer-closed'   (offerId)                              — sender gave up / timed out
 *  'session-start'  (session)
 *  'progress'       ({sessionId, itemId, bytes, total})
 *  'item'           ({session, item, path?})               — a file finished, or a text/url arrived
 *  'session-done'   (session)
 *  'session-cancel' (session)
 */
class ZappServer extends EventEmitter {
  constructor({ identity, getSaveDir, photoDir, isTrusted, trust, offerTimeoutMs = 60000 }) {
    super();
    this.identity = identity;
    this.getSaveDir = getSaveDir;
    this.photoDir = photoDir;
    this.isTrusted = isTrusted || (() => false);
    this.trust = trust || (() => {});
    this.offerTimeoutMs = offerTimeoutMs;
    this.sessions = new Map();
    this.server = http.createServer((req, res) => this._handle(req, res).catch((err) => {
      if (!res.headersSent) json(res, 500, { error: String(err && err.message || err) });
      else res.destroy();
    }));
    this.server.requestTimeout = 0; // uploads can be long; offers wait for a human
    this.server.headersTimeout = 30000;
  }

  start(port = 0) {
    return new Promise((resolve, reject) => {
      this.server.once('error', reject);
      this.server.listen(port, '0.0.0.0', () => resolve(this.server.address().port));
    });
  }

  stop() {
    for (const s of this.sessions.values()) this._cleanupPartials(s);
    this.sessions.clear();
    return new Promise((r) => this.server.close(() => r()));
  }

  async _handle(req, res) {
    const url = new URL(req.url, 'http://x');
    const p = url.pathname;
    if (!p.startsWith(API)) return json(res, 404, { error: 'not found' });
    const route = p.slice(API.length).split('/').filter(Boolean);

    if (req.method === 'GET' && route[0] === 'info') {
      return json(res, 200, { ...this.identity, v: 1 });
    }
    if (req.method === 'POST' && route[0] === 'connect') {
      let device;
      try { device = JSON.parse(await readBody(req, 2048)); }
      catch { return json(res, 400, { error: 'invalid device' }); }
      if (!device || typeof device.id !== 'string' || !device.id || device.id.length > 100 ||
          typeof device.name !== 'string' || !Number.isInteger(device.port) ||
          device.port < 1024 || device.port > 65535 || device.id === this.identity.id) {
        return json(res, 400, { error: 'invalid device' });
      }
      // Discovery only. Never authorize a transfer or accept a caller-supplied host.
      this.emit('nearby', { id: device.id, name: device.name.slice(0, 80), platform: 'android',
        host: req.socket.remoteAddress, port: device.port });
      return json(res, 200, { ...this.identity, v: 1 });
    }
    if (req.method === 'POST' && route[0] === 'offer') return this._offer(req, res);
    if (req.method === 'PUT' && route[0] === 'upload' && route.length === 3) return this._upload(req, res, route[1], route[2]);
    if (req.method === 'POST' && route[0] === 'done' && route.length === 2) return this._done(req, res, route[1]);
    if (req.method === 'POST' && route[0] === 'cancel' && route.length === 2) return this._cancel(req, res, route[1]);
    return json(res, 404, { error: 'not found' });
  }

  async _offer(req, res) {
    let body;
    try { body = JSON.parse(await readBody(req, MAX_OFFER_BYTES)); } catch { return json(res, 400, { error: 'bad json' }); }
    const offer = validateOffer(body);
    if (!offer) return json(res, 400, { error: 'invalid offer' });

    offer.id = crypto.randomUUID();
    offer.remoteAddress = req.socket.remoteAddress;

    let decision;
    if (this.isTrusted(offer.sender.id)) {
      decision = { accepted: true };
    } else {
      decision = await new Promise((resolve) => {
        let settled = false;
        const finish = (d) => { if (!settled) { settled = true; clearTimeout(timer); resolve(d); } };
        const timer = setTimeout(() => { finish({ accepted: false, reason: 'timeout' }); this.emit('offer-closed', offer.id); }, this.offerTimeoutMs);
        res.on('close', () => { if (!settled) { finish({ accepted: false, reason: 'gone' }); this.emit('offer-closed', offer.id); } });
        if (this.listenerCount('offer') === 0) return finish({ accepted: false, reason: 'busy' });
        this.emit('offer', offer, (d) => finish({ accepted: !!d.accepted, always: !!d.always, reason: d.accepted ? undefined : 'declined' }));
      });
    }

    if (!decision.accepted) {
      if (!res.writableEnded && !res.destroyed) json(res, 200, { accepted: false, reason: decision.reason });
      return;
    }
    if (decision.always) this.trust(offer.sender);

    const session = {
      id: crypto.randomUUID(),
      token: crypto.randomBytes(24).toString('hex'),
      sender: offer.sender,
      items: offer.items,
      received: new Map(), // itemId -> {item, path}
      partials: new Set(),
      saveDir: this.getSaveDir(),
      createdAt: Date.now(),
      done: false,
    };
    // One local folder per accepted photo batch. No sender-provided directory names.
    const date = new Date(session.createdAt);
    const stamp = new Date(date.getTime() - date.getTimezoneOffset() * 60000)
      .toISOString().slice(0, 19).replace('T', ' ').replace(/:/g, '-');
    session.photoDir = path.join(this.photoDir || path.join(session.saveDir, 'Zappy'),
      stamp + ' - ' + session.id.slice(0, 8));
    this.sessions.set(session.id, session);
    this.emit('session-start', session);

    // Inline items arrive with the offer.
    for (const item of session.items) {
      if (item.kind !== 'file') {
        session.received.set(item.id, { item });
        this.emit('item', { session, item });
      }
    }
    json(res, 200, { accepted: true, sessionId: session.id, token: session.token });

    if (!session.items.some((i) => i.kind === 'file')) this._finish(session);
  }

  _auth(req, res, sessionId) {
    const s = this.sessions.get(sessionId);
    if (!s) { json(res, 404, { error: 'no session' }); return null; }
    const tok = String(req.headers['x-zapp-token'] || '');
    if (!timingSafeEq(tok, s.token)) { json(res, 401, { error: 'bad token' }); return null; }
    return s;
  }

  async _upload(req, res, sessionId, itemId) {
    const s = this._auth(req, res, sessionId);
    if (!s) return req.resume();
    const item = s.items.find((i) => i.id === itemId && i.kind === 'file');
    if (!item) { req.resume(); return json(res, 404, { error: 'no item' }); }
    if (s.received.has(itemId)) { req.resume(); return json(res, 409, { error: 'already received' }); }

    const photo = item.mime.toLowerCase().startsWith('image/') ||
      (item.mime === 'application/octet-stream' && guessMime(item.name).startsWith('image/'));
    const dir = photo ? s.photoDir : s.saveDir;
    fs.mkdirSync(dir, { recursive: true });
    const tmp = path.join(dir, `.zapp-${crypto.randomUUID()}.part`);
    s.partials.add(tmp);
    const hash = crypto.createHash('sha256');
    let bytes = 0;
    let lastEmit = 0;
    const out = fs.createWriteStream(tmp);

    const ok = await new Promise((resolve) => {
      let failed = false;
      const fail = () => { if (!failed) { failed = true; out.destroy(); resolve(false); } };
      req.on('data', (chunk) => {
        bytes += chunk.length;
        if (bytes > item.size) { fail(); req.destroy(); return; }
        hash.update(chunk);
        if (!out.write(chunk)) { req.pause(); out.once('drain', () => req.resume()); }
        const now = Date.now();
        if (now - lastEmit > 100) { lastEmit = now; this.emit('progress', { sessionId, itemId, bytes, total: item.size }); }
      });
      req.on('end', () => { if (!failed) out.end(() => resolve(true)); });
      req.on('aborted', fail);
      req.on('error', fail);
      out.on('error', fail);
    });

    const digest = hash.digest('hex');
    if (!ok || bytes !== item.size || (item.sha256 && digest !== item.sha256)) {
      safeUnlink(tmp); s.partials.delete(tmp);
      if (!res.destroyed) json(res, 422, { error: 'size or hash mismatch' });
      return;
    }

    const finalPath = uniquePath(dir, item.name);
    fs.renameSync(tmp, finalPath);
    s.partials.delete(tmp);
    s.received.set(itemId, { item, path: finalPath });
    this.emit('progress', { sessionId, itemId, bytes, total: item.size });
    this.emit('item', { session: s, item, path: finalPath });
    json(res, 200, { ok: true });
  }

  async _done(req, res, sessionId) {
    const s = this._auth(req, res, sessionId);
    if (!s) return req.resume();
    req.resume();
    const missing = s.items.filter((i) => !s.received.has(i.id)).map((i) => i.id);
    this._finish(s);
    json(res, 200, { ok: true, missing });
  }

  async _cancel(req, res, sessionId) {
    const s = this._auth(req, res, sessionId);
    if (!s) return req.resume();
    req.resume();
    this._cleanupPartials(s);
    this.sessions.delete(sessionId);
    this.emit('session-cancel', s);
    json(res, 200, { ok: true });
  }

  _finish(s) {
    if (s.done) return;
    s.done = true;
    this.emit('session-done', s);
    // keep briefly so late duplicate calls get a sane answer
    setTimeout(() => this.sessions.delete(s.id), 60000).unref();
  }

  _cleanupPartials(s) {
    for (const p of s.partials) safeUnlink(p);
    s.partials.clear();
  }
}

function validateOffer(body) {
  if (!body || typeof body !== 'object') return null;
  const sender = body.sender || {};
  if (typeof sender.id !== 'string' || !sender.id || sender.id.length > 100) return null;
  const items = Array.isArray(body.items) ? body.items : null;
  if (!items || items.length === 0 || items.length > MAX_ITEMS) return null;
  const seen = new Set();
  const clean = [];
  for (const it of items) {
    if (!it || typeof it.id !== 'string' || !it.id || it.id.length > 64 || seen.has(it.id)) return null;
    seen.add(it.id);
    if (it.kind === 'file') {
      const size = Number(it.size);
      if (!Number.isSafeInteger(size) || size < 0) return null;
      if (it.sha256 != null && !/^[0-9a-f]{64}$/.test(String(it.sha256))) return null;
      clean.push({ id: it.id, kind: 'file', name: sanitizeName(it.name), size, mime: String(it.mime || 'application/octet-stream').slice(0, 120), sha256: it.sha256 || null });
    } else if (it.kind === 'url' || it.kind === 'text') {
      const text = String(it.text || '');
      if (!text || text.length > MAX_TEXT) return null;
      clean.push({ id: it.id, kind: it.kind, text });
    } else return null;
  }
  return {
    sender: { id: sender.id, name: String(sender.name || 'Unknown device').slice(0, 80), platform: String(sender.platform || 'unknown').slice(0, 20) },
    items: clean,
  };
}

function readBody(req, limit) {
  return new Promise((resolve, reject) => {
    const chunks = []; let n = 0;
    req.on('data', (c) => { n += c.length; if (n > limit) { reject(new Error('too large')); req.destroy(); } else chunks.push(c); });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function json(res, status, obj) {
  const b = Buffer.from(JSON.stringify(obj));
  res.writeHead(status, { 'Content-Type': 'application/json', 'Content-Length': b.length });
  res.end(b);
}

function timingSafeEq(a, b) {
  const ab = Buffer.from(a); const bb = Buffer.from(b);
  return ab.length === bb.length && crypto.timingSafeEqual(ab, bb);
}

function safeUnlink(p) { try { fs.unlinkSync(p); } catch { /* ignore */ } }

module.exports = { ZappServer, validateOffer };
