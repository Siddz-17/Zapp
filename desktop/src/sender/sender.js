'use strict';
const $ = (id) => document.getElementById(id);
if (window.zapp.platform === 'darwin') document.body.classList.add('mac');

let peers = [];
let selected = null;
let remembered = null;
let queue = []; // {path,name,size} | {text}
let busy = false;

/* ---------- peers ---------- */
function renderPeers() {
  const box = $('peers');
  box.textContent = '';
  if (!peers.length) {
    const p = document.createElement('div');
    p.className = 'no-peers';
    p.textContent = (remembered ? remembered.name + ' is offline. ' : '') +
      'On your phone, open Zapp on the same Wi-Fi or tap Connect and enter the address above.';
    box.append(p);
    selected = null;
  }
  if (selected && !peers.some((p) => p.id === selected)) selected = null;
  if (!selected && remembered) selected = peers.find(p => p.id === remembered.id)?.id || null;
  if (!selected && !remembered && peers.length === 1) selected = peers[0].id;
  for (const p of peers) {
    const b = document.createElement('button');
    b.className = 'peer';
    b.setAttribute('role', 'radio');
    b.setAttribute('aria-checked', String(p.id === selected));
    const dot = document.createElement('span'); dot.className = 'dot';
    dot.textContent = p.platform === 'android' ? 'A' : p.platform === 'mac' ? 'M' : p.platform === 'windows' ? '⊞' : '•';
    b.append(dot, document.createTextNode(p.name));
    b.addEventListener('click', () => { selected = p.id; renderPeers(); refresh(); });
    box.append(b);
  }
  refresh();
}

/* ---------- queue ---------- */
function fmtSize(n) {
  if (n < 1024) return `${n} B`;
  const u = ['KB', 'MB', 'GB']; let i = -1;
  do { n /= 1024; i++; } while (n >= 1024 && i < u.length - 1);
  return `${n.toFixed(n < 10 ? 1 : 0)} ${u[i]}`;
}
function ext(name) { const m = /\.([a-z0-9]{1,6})$/i.exec(name); return m ? m[1].toUpperCase() : 'FILE'; }

function addPaths(infos) {
  for (const f of infos) if (!queue.some((q) => q.path === f.path)) queue.push(f);
  render();
}
function addText(t) {
  t = String(t || '').trim();
  if (!t) return;
  queue.push({ text: t });
  render();
}

async function render() {
  const list = $('list');
  list.textContent = '';
  queue.forEach((q, i) => {
    const li = document.createElement('li');
    const n = document.createElement('span'); n.className = 'n'; n.textContent = q.text != null ? q.text : q.name;
    const s = document.createElement('span'); s.className = 's'; s.textContent = q.text != null ? (/^https?:/i.test(q.text) ? 'link' : 'text') : fmtSize(q.size);
    const x = document.createElement('button'); x.textContent = '×'; x.title = 'Remove';
    x.addEventListener('click', () => { queue.splice(i, 1); render(); });
    li.append(n, s, x);
    list.append(li);
  });

  const has = queue.length > 0;
  $('empty').hidden = has;
  $('paper').hidden = !has;
  $('hint').hidden = !has || !selected;
  if (has) {
    const first = queue[0];
    $('paper').classList.toggle('single', queue.length === 1);
    $('paper-title').textContent = queue.length === 1 ? (first.text ?? first.name) : `${queue.length} items`;
    const bytes = queue.reduce((a, q) => a + (q.size || 0), 0);
    $('paper-sub').textContent = bytes ? fmtSize(bytes) : (first.text != null ? 'Link / text' : '');
    const face = $('paper-face');
    face.textContent = '';
    if (first.text != null) {
      const d = document.createElement('div'); d.className = 'lnk';
      try { d.textContent = new URL(first.text).hostname; } catch { d.textContent = first.text.slice(0, 40); }
      face.append(d);
    } else {
      const e = document.createElement('div'); e.className = 'ext'; e.textContent = ext(first.name); face.append(e);
      const data = await window.zapp.invoke('sender:thumb', first.path).catch(() => null);
      if (data && queue[0] === first) { face.textContent = ''; const img = new Image(); img.src = data; face.append(img); }
    }
  }
  refresh();
}

function refresh() {
  $('send').disabled = busy || !queue.length || !selected;
  $('clear').disabled = busy || !queue.length;
  $('hint').hidden = !queue.length || !selected || busy;
}

function status(text, cls = '') { const s = $('status'); s.textContent = text; s.className = `status ${cls}`; }

/* ---------- drop / paste / pick ---------- */
const stage = $('stage');
['dragenter', 'dragover'].forEach((t) => stage.addEventListener(t, (e) => { e.preventDefault(); stage.classList.add('over'); }));
['dragleave', 'drop'].forEach((t) => stage.addEventListener(t, () => stage.classList.remove('over')));
stage.addEventListener('drop', async (e) => {
  e.preventDefault();
  const files = [...e.dataTransfer.files];
  if (files.length) {
    const paths = files.map((f) => window.zapp.pathForFile(f)).filter(Boolean);
    addPaths(await window.zapp.invoke('sender:file-info', paths));
  } else {
    addText(e.dataTransfer.getData('text/uri-list') || e.dataTransfer.getData('text/plain'));
  }
});
document.addEventListener('paste', async (e) => {
  if (document.activeElement === $('text')) return;
  const files = [...(e.clipboardData?.files || [])];
  const paths = files.map((f) => window.zapp.pathForFile(f)).filter(Boolean);
  if (paths.length) return addPaths(await window.zapp.invoke('sender:file-info', paths));
  addText(e.clipboardData?.getData('text'));
});
$('add-files').addEventListener('click', async () => addPaths(await window.zapp.invoke('sender:pick-files')));
$('text-form').addEventListener('submit', (e) => { e.preventDefault(); addText($('text').value); $('text').value = ''; });
$('clear').addEventListener('click', () => { queue = []; render(); status(''); });

/* ---------- flick: drag the paper upward fast, or press the button ---------- */
const paper = $('paper');
paper.addEventListener('pointerdown', (e) => {
  if (busy) return;
  paper.setPointerCapture(e.pointerId);
  paper.style.transition = 'none';
  const y0 = e.clientY, x0 = e.clientX;
  let lastY = y0, lastT = performance.now(), vy = 0;
  const move = (ev) => {
    const now = performance.now();
    vy = (ev.clientY - lastY) / Math.max(1, now - lastT); // px per ms, negative = upward
    lastY = ev.clientY; lastT = now;
    const dy = Math.min(40, ev.clientY - y0), dx = (ev.clientX - x0) * 0.4;
    paper.style.transform = `translate(${dx}px, ${dy}px) rotate(${-2 + dx / 20}deg)`;
  };
  const up = (ev) => {
    paper.removeEventListener('pointermove', move); paper.removeEventListener('pointerup', up);
    paper.style.transition = '';
    const dy = ev.clientY - y0;
    if ((dy < -90 || (vy < -0.8 && dy < -30)) && selected) flick();
    else paper.style.transform = '';
  };
  paper.addEventListener('pointermove', move);
  paper.addEventListener('pointerup', up);
});
$('send').addEventListener('click', flick);
document.addEventListener('keydown', (e) => { if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') flick(); });

async function flick() {
  if (busy || !queue.length || !selected) return;
  busy = true; refresh();
  const peer = peers.find((p) => p.id === selected);
  paper.animate([{ transform: getComputedStyle(paper).transform }, { transform: 'translateY(-520px) rotate(8deg) scale(.8)', opacity: 0 }], { duration: 420, easing: 'cubic-bezier(.5,0,.75,0)', fill: 'forwards' });
  status(`Getting ${peer ? peer.name : 'the device'} ready…`);
  $('bar').style.width = '0';
  const inputs = queue.map((q) => (q.path ? { path: q.path } : { text: q.text }));
  const res = await window.zapp.invoke('sender:send', { peerId: selected, inputs });
  busy = false;
  paper.getAnimations().forEach((a) => a.cancel());
  paper.style.transform = '';
  if (res.ok) {
    status(`Sent to ${peer ? peer.name : 'device'} ⚡`, 'ok');
    $('bar').style.width = '100%';
    queue = []; render();
    setTimeout(() => { $('bar').style.width = '0'; }, 1500);
  } else {
    status(res.error || 'Something went wrong', 'err');
    refresh();
  }
}

/* ---------- events ---------- */
function showReceiver(info) {
  remembered = info.remembered;
  $('folder').textContent = info.folder.split(/[\\/]/).slice(-2).join('/');
  $('folder').title = info.folder;
  $('address').textContent = info.addresses.length ? 'Connect via ' + info.addresses.join(' or ') : 'Connect to Wi-Fi to receive';
}
$('open-folder').onclick = () => openFolder('files');
$('open-photos').onclick = () => openFolder('photos');
async function openFolder(kind) {
  try { $('status').textContent = await window.zapp.invoke('sender:open-folder', kind); }
  catch { $('status').textContent = 'Could not open the received folder'; }
};
window.zapp.on('sender:receiver', info => { showReceiver(info); renderPeers(); });
window.zapp.on('sender:hello', ({ me, peers: p, receiver }) => { showReceiver(receiver); $('me').textContent = me.name; peers = p; renderPeers(); render(); });
window.zapp.on('sender:peers', (p) => { peers = p; renderPeers(); });
window.zapp.on('sender:add-paths', addPaths);
window.zapp.on('sender:event', (ev) => {
  if (ev.type === 'preparing') status(ev.name ? `Preparing ${ev.name}…` : 'Preparing…');
  else if (ev.type === 'waiting') status('Waiting for them to accept…');
  else if (ev.type === 'accepted') status('Sending…');
  else if (ev.type === 'progress') $('bar').style.width = `${ev.total ? Math.round((ev.bytes / ev.total) * 100) : 100}%`;
});
renderPeers();
