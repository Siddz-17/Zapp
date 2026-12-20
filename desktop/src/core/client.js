'use strict';
const http = require('http');
const fs = require('fs');
const path = require('path');
const { API, sha256File, guessMime, isUrl } = require('./util');

/**
 * Turn user selections into offer items.
 * input: [{path}] | [{text}]  — text that looks like a URL becomes a url item.
 */
async function prepareItems(inputs, onPrepare = () => {}) {
  const items = [];
  let n = 0;
  for (const inp of inputs) {
    const id = `i${n++}`;
    if (inp.path) {
      const st = await fs.promises.stat(inp.path);
      if (!st.isFile()) throw new Error(`${path.basename(inp.path)} is not a file`);
      onPrepare({ index: items.length, name: path.basename(inp.path) });
      const sha256 = await sha256File(inp.path);
      items.push({ id, kind: 'file', name: path.basename(inp.path), size: st.size, mime: guessMime(inp.path), sha256, _path: inp.path });
    } else if (inp.text != null) {
      const text = String(inp.text).trim();
      if (!text) continue;
      items.push({ id, kind: isUrl(text) ? 'url' : 'text', text });
    }
  }
  return items;
}

function request({ host, port, method, path: p, headers = {}, body, bodyStream, timeoutMs = 30000, onSent }) {
  return new Promise((resolve, reject) => {
    const req = http.request({ host, port, method, path: API + p, headers }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const text = Buffer.concat(chunks).toString('utf8');
        let data = null; try { data = JSON.parse(text); } catch { /* not json */ }
        resolve({ status: res.statusCode, data });
      });
    });
    req.setTimeout(timeoutMs, () => req.destroy(new Error('timed out')));
    req.on('error', reject);
    if (bodyStream) {
      let sent = 0;
      bodyStream.on('data', (c) => { sent += c.length; onSent && onSent(sent); });
      bodyStream.on('error', (e) => req.destroy(e));
      bodyStream.pipe(req);
    } else {
      req.end(body);
    }
  });
}

/**
 * Send prepared items to a peer {host, port}.
 * onEvent: ({type:'waiting'|'accepted'|'progress'|'item-done'|'done', ...})
 */
async function sendItems(peer, sender, items, onEvent = () => {}) {
  const offerBody = Buffer.from(JSON.stringify({
    sender,
    items: items.map(({ _path, ...rest }) => rest),
  }));
  onEvent({ type: 'waiting' });
  const offer = await request({
    host: peer.host, port: peer.port, method: 'POST', path: '/offer',
    headers: { 'Content-Type': 'application/json', 'Content-Length': offerBody.length },
    body: offerBody, timeoutMs: 75000,
  });
  if (offer.status !== 200 || !offer.data) throw new Error(`Offer failed (${offer.status})`);
  if (!offer.data.accepted) {
    const reason = offer.data.reason || 'declined';
    const err = new Error(reason === 'timeout' ? 'No answer from the other device' : reason === 'busy' ? 'The other device is busy' : 'Declined');
    err.code = reason;
    throw err;
  }
  const { sessionId, token } = offer.data;
  onEvent({ type: 'accepted' });

  const totalBytes = items.reduce((a, i) => a + (i.kind === 'file' ? i.size : 0), 0);
  let doneBytes = 0;
  try {
    for (const item of items) {
      if (item.kind !== 'file') continue;
      const r = await request({
        host: peer.host, port: peer.port, method: 'PUT', path: `/upload/${sessionId}/${encodeURIComponent(item.id)}`,
        headers: { 'X-Zapp-Token': token, 'Content-Type': 'application/octet-stream', 'Content-Length': item.size },
        bodyStream: fs.createReadStream(item._path), timeoutMs: 120000,
        onSent: (sent) => onEvent({ type: 'progress', itemId: item.id, bytes: doneBytes + sent, total: totalBytes }),
      });
      if (r.status !== 200) throw new Error(`${item.name} failed (${r.status}${r.data && r.data.error ? ': ' + r.data.error : ''})`);
      doneBytes += item.size;
      onEvent({ type: 'item-done', itemId: item.id });
    }
  } catch (e) {
    await request({ host: peer.host, port: peer.port, method: 'POST', path: `/cancel/${sessionId}`, headers: { 'X-Zapp-Token': token, 'Content-Length': 0 }, body: '' }).catch(() => {});
    throw e;
  }
  await request({ host: peer.host, port: peer.port, method: 'POST', path: `/done/${sessionId}`, headers: { 'X-Zapp-Token': token, 'Content-Length': 0 }, body: '' });
  onEvent({ type: 'done' });
}

module.exports = { prepareItems, sendItems };
