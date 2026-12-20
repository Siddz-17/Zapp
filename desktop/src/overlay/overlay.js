'use strict';
/* Floating papers: arrivals fly in from the bottom of the screen and settle as cards.
   The window is click-through except where a paper, offer or ribbon is under the pointer. */

const desk = document.getElementById('desk');
const clearAll = document.getElementById('clear-all');
const stacks = new Map(); // sessionId -> stack
const offers = new Map(); // offerId -> el
let ribbon = null;
let dragging = false;

/* ---------- click-through management ---------- */
let lastInteractive = false;
function setInteractive(on) {
  if (on === lastInteractive) return;
  lastInteractive = on;
  window.zapp.send('overlay:set-interactive', on);
}
document.addEventListener('mousemove', (e) => {
  if (dragging) return setInteractive(true);
  const el = document.elementFromPoint(e.clientX, e.clientY);
  setInteractive(!!(el && el.closest('.stack, .offer, .ribbon, .scrim, .interactive')));
});
document.addEventListener('mouseleave', () => { if (!dragging) setInteractive(false); });

/* ---------- helpers ---------- */
function h(tag, cls, text) {
  const el = document.createElement(tag);
  if (cls) el.className = cls;
  if (text != null) el.textContent = text;
  return el;
}
function fmtSize(n) {
  if (n == null) return '';
  if (n < 1024) return `${n} B`;
  const u = ['KB', 'MB', 'GB', 'TB']; let i = -1;
  do { n /= 1024; i++; } while (n >= 1024 && i < u.length - 1);
  return `${n.toFixed(n < 10 ? 1 : 0)} ${u[i]}`;
}
function extOf(name = '') { const m = /\.([a-z0-9]{1,6})$/i.exec(name); return m ? m[1].toUpperCase() : 'FILE'; }
function kindOf(item) {
  if (item.kind !== 'file') return item.kind;
  const m = item.mime || '';
  return m.startsWith('image/') ? 'image' : m.startsWith('video/') ? 'video' : 'file';
}
function fileUrl(p) {
  let s = p.replace(/\\/g, '/');
  if (!s.startsWith('/')) s = '/' + s;
  return 'file://' + encodeURI(s).replace(/#/g, '%23').replace(/\?/g, '%3F');
}
function hostOf(u) { try { return new URL(u).hostname.replace(/^www\./, ''); } catch { return 'Link'; } }
function initial(name = '?') { return (name.trim()[0] || '?').toUpperCase(); }

/* ---------- layout slots ---------- */
const SLOT_W = 270, SLOT_H = 312, MARGIN = 28;
function freeSlot() {
  const W = window.innerWidth, H = window.innerHeight;
  const rows = Math.max(1, Math.floor((H - MARGIN * 2 - 36) / SLOT_H));
  const used = new Set([...stacks.values()].map((s) => s.slot));
  for (let i = 0; i < 200; i++) {
    if (used.has(i)) continue;
    const col = Math.floor(i / rows), row = i % rows;
    return { slot: i, x: W - 232 - MARGIN - 8 - col * SLOT_W, y: H - 290 - MARGIN - 36 - row * SLOT_H };
  }
  return { slot: -1, x: W / 2, y: H / 2 };
}

/* ---------- papers ---------- */
function buildPaper(stack, item) {
  const p = h('div', 'paper pending');
  const k = kindOf(item);
  if (k === 'url' || k === 'text') p.classList.remove('pending');

  const grip = h('div', 'grip');
  grip.append(h('span', 'from', `from ${stack.sender.name}`));
  const x = h('button', 'x', '×');
  x.title = 'Dismiss without deleting files';
  x.setAttribute('aria-label', 'Dismiss transfer');
  x.addEventListener('click', (e) => { e.stopPropagation(); removeStack(stack); });
  grip.append(x);
  attachMove(grip, stack);

  const face = h('div', 'face');
  if (k === 'url') {
    face.classList.add('link');
    const wrap = h('div');
    wrap.append(h('div', 'host', hostOf(item.text)), h('div', 'url', item.text));
    face.append(wrap);
  } else if (k === 'text') {
    face.classList.add('text');
    face.textContent = item.text.slice(0, 400);
  } else {
    face.append(h('div', 'ext', extOf(item.name)));
    if (k === 'video') face.append(h('div', 'play'));
  }

  const meta = h('div', 'meta');
  const name = k === 'url' ? item.text : k === 'text' ? 'Text' : item.name;
  meta.append(h('div', 'name', name));
  const sub = h('div', 'sub');
  if (item.kind === 'file') sub.append(h('span', null, fmtSize(item.size)));
  else sub.append(h('span', null, k === 'url' ? 'Link' : 'Copied to clipboard'));
  meta.append(sub);

  const prog = h('div', 'progress'); prog.append(h('i'));
  p.append(grip, face, meta);
  if (item.kind === 'file') face.append(prog);

  return { el: p, face, sub, prog, item, kind: k, path: null, status: item.kind === 'file' ? 'pending' : 'arrived' };
}

function paperActions(stack, entry) {
  const row = h('div', 'actions');
  const add = (label, fn) => { const b = h('button', null, label); b.addEventListener('click', (e) => { e.stopPropagation(); fn(); }); row.append(b); };
  const { item, kind } = entry;
  if (kind === 'url') { add('Open', () => window.zapp.send('overlay:open-url', item.text)); add('Copy', () => window.zapp.send('overlay:copy-text', item.text)); }
  else if (kind === 'text') { add('Copy', () => window.zapp.send('overlay:copy-text', item.text)); }
  else {
    add('Open', () => entry.path && window.zapp.send('overlay:open', entry.path));
    add(window.zapp.platform === 'darwin' ? 'Finder' : 'Folder', () => entry.path && window.zapp.send('overlay:reveal', entry.path));
    add('Copy', () => entry.path && window.zapp.send('overlay:copy-file', entry.path));
  }
  return row;
}

function wireFace(stack, entry, { asStack }) {
  const { face } = entry;
  face.draggable = true;
  face.addEventListener('dragstart', (e) => {
    e.preventDefault();
    const paths = asStack ? stackPaths(stack) : (entry.path ? [entry.path] : []);
    if (paths.length) window.zapp.send('overlay:start-drag', paths);
  });
  face.addEventListener('click', () => {
    if (asStack) return openRibbon(stack);
    if (entry.kind === 'url') window.zapp.send('overlay:open-url', entry.item.text);
    else if (entry.path) window.zapp.send('overlay:open', entry.path);
  });
}

async function showThumb(entry) {
  if (!entry.path || entry.kind === 'url' || entry.kind === 'text') return;
  const data = await window.zapp.invoke('overlay:thumb', entry.path).catch(() => null);
  const setImg = (src, onFail) => {
    const img = new Image();
    img.onload = () => { [...entry.face.querySelectorAll('.ext, img, video')].forEach((n) => n.remove()); entry.face.prepend(img); };
    img.onerror = onFail || (() => {});
    img.src = src;
  };
  if (data) return setImg(data);
  if (entry.kind === 'image') return setImg(fileUrl(entry.path));
  if (entry.kind === 'video') {
    const v = document.createElement('video');
    v.muted = true; v.preload = 'metadata'; v.src = fileUrl(entry.path) + '#t=0.5';
    v.onloadeddata = () => { entry.face.querySelector('.ext')?.remove(); entry.face.prepend(v); };
  }
}

/* ---------- stacks ---------- */
function stackPaths(stack) { return [...stack.entries.values()].filter((e) => e.path).map((e) => e.path); }

function createStack({ sessionId, sender, items }) {
  const { slot, x, y } = freeSlot();
  const rot = (Math.random() * 6 - 3).toFixed(1);
  const el = h('div', 'stack');
  el.style.left = `${x}px`; el.style.top = `${y}px`; el.style.transform = `rotate(${rot}deg)`;
  const stack = { sessionId, sender, el, slot, rot, entries: new Map(), done: false };

  for (const item of items) stack.entries.set(item.id, buildPaper(stack, item));
  const list = [...stack.entries.values()];
  const multi = list.length > 1;

  list.forEach((entry, i) => {
    if (i === 0) {
      wireFace(stack, entry, { asStack: multi });
      if (multi) {
        entry.el.querySelector('.meta .name').textContent = `${list.length} items`;
        entry.sub.textContent = summarize(list);
        const row = h('div', 'actions');
        const b1 = h('button', null, 'Browse'); b1.addEventListener('click', (e) => { e.stopPropagation(); openRibbon(stack); });
        const b2 = h('button', null, 'Save as folder'); b2.addEventListener('click', async (e) => { e.stopPropagation(); await saveStackAs(stack); });
        row.append(b1, b2);
        entry.el.append(row);
      } else {
        entry.el.append(paperActions(stack, entry));
      }
    }
    if (i > 0) entry.el.inert = true;
    el.append(entry.el);
  });
  if (multi) list[0].el.querySelector('.x').before(h('span', 'count', String(list.length)));

  desk.append(el);
  stacks.set(sessionId, stack);
  arrive(el, rot);
  updateClearAll();
  return stack;
}

function summarize(list) {
  const total = list.reduce((a, e) => a + (e.item.size || 0), 0);
  const kinds = new Set(list.map((e) => e.kind));
  const label = kinds.size === 1 ? ({ image: 'photos', video: 'videos', url: 'links', text: 'notes', file: 'files' })[[...kinds][0]] : 'mixed';
  return total ? `${label} · ${fmtSize(total)}` : label;
}

function arrive(el, rot) {
  const H = window.innerHeight;
  const dx = (Math.random() * 120 - 60) | 0;
  el.animate([
    { transform: `translate(${dx}px, ${H}px) rotate(${rot - 24}deg) scale(.9)`, opacity: .3 },
    { transform: `translate(0, -16px) rotate(${+rot + 3}deg) scale(1.03)`, opacity: 1, offset: .72 },
    { transform: `translate(0, 0) rotate(${rot}deg) scale(1)`, opacity: 1 },
  ], { duration: 720, easing: 'cubic-bezier(.2,.8,.2,1)' });
}

function removeStack(stack) {
  stacks.delete(stack.sessionId);
  const a = stack.el.animate([{ opacity: 1 }, { opacity: 0, transform: `rotate(${stack.rot}deg) translateY(30px) scale(.95)` }], { duration: 220, easing: 'ease-in' });
  a.onfinish = () => stack.el.remove();
  if (ribbon && ribbon.stack === stack) closeRibbon();
  updateClearAll();
  setTimeout(() => setInteractive(false), 240);
}

function updateClearAll() {
  clearAll.hidden = stacks.size === 0;
  clearAll.textContent = stacks.size === 1 ? 'Dismiss' : 'Dismiss all';
}
clearAll.addEventListener('click', () => { for (const s of [...stacks.values()]) removeStack(s); });

function attachMove(handle, stack) {
  handle.addEventListener('pointerdown', (e) => {
    if (e.target.closest('button')) return;
    dragging = true;
    handle.setPointerCapture(e.pointerId);
    const startX = e.clientX, startY = e.clientY;
    const left = parseFloat(stack.el.style.left), top = parseFloat(stack.el.style.top);
    stack.el.style.zIndex = String(Date.now() % 1e6);
    const move = (ev) => {
      const nx = Math.min(window.innerWidth - 60, Math.max(-170, left + ev.clientX - startX));
      const ny = Math.min(window.innerHeight - 40, Math.max(0, top + ev.clientY - startY));
      stack.el.style.left = `${nx}px`; stack.el.style.top = `${ny}px`;
    };
    const up = () => { dragging = false; handle.removeEventListener('pointermove', move); handle.removeEventListener('pointerup', up); };
    handle.addEventListener('pointermove', move);
    handle.addEventListener('pointerup', up);
  });
}

async function saveStackAs(stack) {
  const moved = await window.zapp.invoke('overlay:save-stack-as', stackPaths(stack));
  if (moved) removeStack(stack);
}

/* ---------- ribbon ---------- */
function openRibbon(stack) {
  closeRibbon();
  const scrim = h('div', 'scrim interactive');
  scrim.style.position = 'fixed'; scrim.style.inset = '0';
  scrim.addEventListener('click', closeRibbon);
  const r = h('div', 'ribbon');
  const head = h('div', 'head');
  const t = h('div');
  t.append(h('h2', null, `${stack.entries.size} items from ${stack.sender.name}`), h('div', 'sub', 'Drag a card out to save it anywhere'));
  const btns = h('div', 'btns');
  const all = h('button', 'btn ghost', 'Drag all'); all.draggable = true;
  all.addEventListener('dragstart', (e) => { e.preventDefault(); window.zapp.send('overlay:start-drag', stackPaths(stack)); });
  const save = h('button', 'btn primary', 'Save as folder'); save.addEventListener('click', () => saveStackAs(stack));
  const close = h('button', 'btn ghost', 'Close'); close.addEventListener('click', closeRibbon);
  btns.append(all, save, close);
  head.append(t, btns);
  const track = h('div', 'track');
  [...stack.entries.values()].forEach((entry, i) => {
    const card = buildPaper(stack, entry.item);
    card.el.classList.toggle('pending', entry.status === 'pending');
    card.el.classList.toggle('failed', entry.status === 'failed');
    card.el.style.transform = `rotate(${((i % 5) - 2) * 1.6}deg)`;
    card.el.querySelector('.grip .x').remove();
    card.path = entry.path;
    card.el.append(paperActions(stack, card));
    wireFace(stack, card, { asStack: false });
    if (card.path) { card.el.classList.remove('pending'); showThumb(card); }
    track.append(card.el);
  });
  r.append(head, track);
  document.body.append(scrim, r);
  ribbon = { el: r, scrim, stack };
  setInteractive(true);
}
function closeRibbon() {
  if (!ribbon) return;
  ribbon.el.remove(); ribbon.scrim.remove(); ribbon = null;
  setInteractive(false);
}
document.addEventListener('keydown', (e) => {
  if (e.key !== 'Escape' || e.repeat) return;
  if (ribbon) return closeRibbon();
  const stack = [...stacks.values()].find(s => s.el.contains(document.activeElement) || s.el.matches(':hover'));
  if (stack) removeStack(stack);
  else if (stacks.size === 1) removeStack(stacks.values().next().value);
});

/* ---------- offers ---------- */
function showOffer(o) {
  const el = h('div', 'offer');
  const top = h('div', 'top');
  const av = h('div', 'avatar', initial(o.sender.name));
  const t = h('div');
  const what = o.count === 1 ? '1 item' : `${o.count} items`;
  t.append(h('h3', null, `${o.sender.name} wants to send ${what}`), h('div', 'sub', [o.kinds.join(', '), o.totalSize ? fmtSize(o.totalSize) : ''].filter(Boolean).join(' · ')));
  top.append(av, t);
  const ul = h('ul');
  o.preview.forEach((p) => ul.append(h('li', null, p)));
  if (o.count > o.preview.length) ul.append(h('li', null, `+ ${o.count - o.preview.length} more`));
  const lab = h('label');
  const cb = document.createElement('input'); cb.type = 'checkbox';
  lab.append(cb, document.createTextNode(`Always accept from ${o.sender.name}`));
  const row = h('div', 'row');
  const no = h('button', 'btn ghost', 'Decline');
  const yes = h('button', 'btn primary', 'Accept');
  no.addEventListener('click', () => respond(o.offerId, false, false));
  yes.addEventListener('click', () => respond(o.offerId, true, cb.checked));
  row.append(no, yes);
  const timer = h('div', 'timer'); timer.append(h('i'));
  el.append(top, ul, lab, row, timer);

  const y = MARGIN + offers.size * 230;
  el.style.left = `${window.innerWidth - 300 - MARGIN}px`;
  el.style.top = `${y}px`;
  desk.append(el);
  offers.set(o.offerId, el);
  el.animate([{ transform: 'translateY(-20px) scale(.96)', opacity: 0 }, { transform: 'none', opacity: 1 }], { duration: 260, easing: 'cubic-bezier(.2,.9,.3,1.2)' });
}
function respond(offerId, accepted, always) {
  window.zapp.send('overlay:respond-offer', { offerId, accepted, always });
  dropOffer(offerId);
}
function dropOffer(offerId) {
  const el = offers.get(offerId);
  if (!el) return;
  offers.delete(offerId);
  const a = el.animate([{ opacity: 1 }, { opacity: 0, transform: 'translateY(-10px)' }], { duration: 180 });
  a.onfinish = () => el.remove();
  setTimeout(() => setInteractive(false), 200);
}

/* ---------- events from main ---------- */
window.zapp.on('overlay:offer', showOffer);
window.zapp.on('overlay:offer-closed', dropOffer);
window.zapp.on('overlay:session-start', (s) => createStack(s));
window.zapp.on('overlay:progress', ({ sessionId, itemId, bytes, total }) => {
  const st = stacks.get(sessionId); const e = st && st.entries.get(itemId);
  if (e) e.prog.firstChild.style.width = `${total ? Math.round((bytes / total) * 100) : 100}%`;
});
window.zapp.on('overlay:item', ({ sessionId, itemId, path, copied }) => {
  const st = stacks.get(sessionId); const e = st && st.entries.get(itemId);
  if (!e) return;
  e.path = path || null; e.status = 'arrived';
  e.el.classList.remove('pending');
  e.prog.remove();
  if (copied && e.item.kind === 'file') e.sub.append(h('span', 'badge-copied', 'Copied'));
  showThumb(e);
});
window.zapp.on('overlay:session-done', ({ sessionId }) => {
  const st = stacks.get(sessionId);
  if (!st) return;
  st.done = true;
  for (const e of st.entries.values()) if (e.status === 'pending') { e.status = 'failed'; e.el.classList.add('failed'); }
});
window.zapp.on('overlay:session-cancel', ({ sessionId }) => {
  const st = stacks.get(sessionId);
  if (!st) return;
  const any = [...st.entries.values()].some((e) => e.status === 'arrived' && e.path);
  if (!any) return removeStack(st);
  for (const e of st.entries.values()) if (e.status === 'pending') { e.status = 'failed'; e.el.classList.add('failed'); }
});
