'use strict';
const { app, BrowserWindow, Tray, Menu, ipcMain, screen, shell, clipboard, nativeImage, dialog, Notification } = require('electron');
const path = require('path');
const os = require('os');
const fs = require('fs');
const { ZappServer } = require('./core/server');
const { Discovery } = require('./core/discovery');
const { Settings } = require('./core/settings');
const { prepareItems, sendItems } = require('./core/client');

if (!app.requestSingleInstanceLock()) { app.quit(); process.exit(0); }

const PLATFORM = process.platform === 'darwin' ? 'mac' : process.platform === 'win32' ? 'windows' : 'linux';
const ASSETS = path.join(__dirname, '..', 'assets');

let settings, server, discovery, tray, overlay, senderWin;
let peers = [];
const direct = new Map();
function publishPeers() {
  const nearby = new Map(discovery.list().map(p => [p.id, p]));
  for (const { peer } of direct.values()) nearby.set(peer.id, peer);
  peers = [...nearby.values()];
  send(senderWin, 'sender:peers', peers);
  rebuildTrayMenu();
}

function photoFolder() {
  return path.join(app.getPath('downloads'), 'Zappy');
}

function receiverInfo() {
  const addresses = Object.values(os.networkInterfaces()).flat()
    .filter(n => !n.internal && n.family === 'IPv4')
    .map(n => n.address + ':' + settings.get('port'));
  return { addresses, folder: settings.get('saveDir'), remembered: settings.get('lastPeer') };
}

function rememberPeer(peer) {
  settings.set('lastPeer', { id: peer.id, name: peer.name });
  send(senderWin, 'sender:receiver', receiverInfo());
}
const pendingOffers = new Map(); // offerId -> respond
const sessionsForUi = new Map(); // sessionId -> {urls:[], onlyLinks:boolean}

function defaultName() {
  const h = os.hostname().replace(/\.local$/i, '').replace(/[-_]/g, ' ');
  return h || (PLATFORM === 'mac' ? 'Mac' : 'PC');
}

function identity() {
  return { id: settings.get('id'), name: settings.get('name'), platform: PLATFORM };
}

app.whenReady().then(async () => {
  if (PLATFORM === 'mac' && app.dock) app.dock.hide();

  settings = new Settings(app.getPath('userData'), {
    name: defaultName(),
    saveDir: path.join(app.getPath('downloads'), 'Zapp'),
  });

  server = new ZappServer({
    identity: identity(),
    photoDir: photoFolder(),
    getSaveDir: () => settings.get('saveDir'),
    isTrusted: (id) => settings.isTrusted(id),
    trust: (sender) => settings.trust(sender),
  });
  wireServer();
  let port;
  try { port = await server.start(settings.get('port') || 0); }
  catch (err) {
    if (err.code !== 'EADDRINUSE') throw err;
    port = await server.start(0);
  }
  settings.set('port', port);
  if (process.env.ZAPP_DEV_PORT_FILE) fs.writeFileSync(process.env.ZAPP_DEV_PORT_FILE, String(port));

  discovery = new Discovery(identity());
  discovery.on('change', publishPeers);
  server.on('nearby', peer => {
    if (!direct.has(peer.id) && direct.size >= 32) return;
    clearTimeout(direct.get(peer.id)?.timer);
    const timer = setTimeout(() => { direct.delete(peer.id); publishPeers(); }, 46000);
    direct.set(peer.id, { peer, timer });
    publishPeers();
  });
  setInterval(() => send(senderWin, 'sender:receiver', receiverInfo()), 15000).unref();
  discovery.start(port);

  createOverlay();
  createTray();
  if (PLATFORM === 'mac') {
    // Finder and Dock reopen the existing process, even with the overlay still visible.
    app.on('activate', () => openSender());
    if (!app.getLoginItemSettings().wasOpenedAtLogin) openSender();
  }
  require('./updates').watchUpdates(app, Notification);

  screen.on('display-metrics-changed', positionOverlay);
  screen.on('display-added', positionOverlay);
  screen.on('display-removed', positionOverlay);
});

app.on('second-instance', () => openSender());
app.on('window-all-closed', () => { /* tray app: keep running */ });
app.on('before-quit', async () => {
  try { await discovery?.stop(); } catch { /* ignore */ }
  try { await server?.stop(); } catch { /* ignore */ }
});

/* ---------------- receiving ---------------- */

function wireServer() {
  server.on('offer', (offer, respond) => {
    pendingOffers.set(offer.id, respond);
    const files = offer.items.filter((i) => i.kind === 'file');
    send(overlay, 'overlay:offer', {
      offerId: offer.id,
      sender: offer.sender,
      count: offer.items.length,
      totalSize: files.reduce((a, f) => a + f.size, 0),
      preview: offer.items.slice(0, 3).map((i) => (i.kind === 'file' ? i.name : i.text.slice(0, 80))),
      kinds: [...new Set(offer.items.map((i) => (i.kind === 'file' ? kindOfMime(i.mime) : i.kind)))],
    });
    if (overlay && !overlay.isVisible()) overlay.showInactive();
    notify(`${offer.sender.name} wants to send ${offer.items.length} item${offer.items.length === 1 ? '' : 's'}`, 'Accept or decline on your screen.');
  });

  server.on('offer-closed', (offerId) => {
    pendingOffers.delete(offerId);
    send(overlay, 'overlay:offer-closed', offerId);
  });

  server.on('session-start', (s) => {
    sessionsForUi.set(s.id, { urls: [], onlyLinks: s.items.every((i) => i.kind === 'url') });
    send(overlay, 'overlay:session-start', {
      sessionId: s.id,
      sender: s.sender,
      items: s.items.map((i) => ({ id: i.id, kind: i.kind, name: i.name, size: i.size, mime: i.mime, text: i.text })),
    });
  });

  server.on('progress', (p) => send(overlay, 'overlay:progress', p));

  server.on('item', ({ session, item, path: filePath }) => {
    const mode = settings.get('saveMode');
    let copied = false;
    if (item.kind === 'text') { clipboard.writeText(item.text); copied = true; }
    if (item.kind === 'url') {
      sessionsForUi.get(session.id)?.urls.push(item.text);
      if (mode === 'clipboard') { clipboard.writeText(item.text); copied = true; }
    }
    if (item.kind === 'file' && mode === 'clipboard' && kindOfMime(item.mime) === 'image') {
      const img = nativeImage.createFromPath(filePath);
      if (!img.isEmpty()) { clipboard.writeImage(img); copied = true; }
    }
    send(overlay, 'overlay:item', { sessionId: session.id, itemId: item.id, kind: item.kind, path: filePath, copied });
  });

  server.on('session-done', (s) => {
    const ui = sessionsForUi.get(s.id);
    // A flicked link (or a couple) opens straight in the browser, like tapping it on the phone.
    if (ui && ui.onlyLinks && ui.urls.length <= 3 && settings.get('saveMode') === 'folder') {
      for (const u of ui.urls) shell.openExternal(u);
    }
    if (s.received.size) rememberPeer(s.sender);
    sessionsForUi.delete(s.id);
    send(overlay, 'overlay:session-done', { sessionId: s.id });
  });

  server.on('session-cancel', (s) => send(overlay, 'overlay:session-cancel', { sessionId: s.id }));
}

function kindOfMime(mime = '') {
  if (mime.startsWith('image/')) return 'image';
  if (mime.startsWith('video/')) return 'video';
  if (mime.startsWith('audio/')) return 'audio';
  return 'file';
}

/* ---------------- overlay (floating papers) ---------------- */

function createOverlay() {
  const opts = {
    show: false,
    transparent: true,
    frame: false,
    hasShadow: false,
    resizable: false,
    movable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    fullscreenable: false,
    backgroundColor: '#00000000',
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: true, nodeIntegration: false },
  };
  if (PLATFORM === 'mac') opts.type = 'panel';
  if (PLATFORM === 'windows') opts.type = 'toolbar';
  overlay = new BrowserWindow(opts);
  overlay.setAlwaysOnTop(true, PLATFORM === 'mac' ? 'floating' : 'screen-saver');
  if (PLATFORM === 'mac') overlay.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
  overlay.setIgnoreMouseEvents(true, { forward: true });
  positionOverlay();
  overlay.loadFile(path.join(__dirname, 'overlay', 'index.html'));
  overlay.once('ready-to-show', () => overlay.showInactive());
}

function positionOverlay() {
  if (!overlay) return;
  const { workArea } = screen.getPrimaryDisplay();
  overlay.setBounds(workArea);
}

let interactive = false;
ipcMain.on('overlay:set-interactive', (_e, on) => {
  if (!overlay || on === interactive) return;
  interactive = on;
  overlay.setIgnoreMouseEvents(!on, { forward: true });
});

ipcMain.on('overlay:respond-offer', (_e, { offerId, accepted, always }) => {
  const respond = pendingOffers.get(offerId);
  pendingOffers.delete(offerId);
  if (respond) respond({ accepted, always });
});

ipcMain.handle('overlay:thumb', async (_e, filePath) => {
  if (!isInsideSaveDir(filePath)) return null;
  try {
    const img = await nativeImage.createThumbnailFromPath(filePath, { width: 440, height: 440 });
    if (!img.isEmpty()) return img.toDataURL();
  } catch { /* not supported on this platform/type */ }
  try {
    const img = nativeImage.createFromPath(filePath);
    if (!img.isEmpty()) return img.resize({ width: 440 }).toDataURL();
  } catch { /* ignore */ }
  return null;
});

ipcMain.on('overlay:start-drag', async (e, paths) => {
  const files = (paths || []).filter(isInsideSaveDir).filter((p) => fs.existsSync(p));
  if (!files.length) return;
  let icon = nativeImage.createFromPath(path.join(ASSETS, 'drag.png'));
  try {
    const t = await nativeImage.createThumbnailFromPath(files[0], { width: 96, height: 96 });
    if (!t.isEmpty()) icon = t;
  } catch { /* use default */ }
  e.sender.startDrag({ files, file: files[0], icon });
});

ipcMain.on('overlay:open', (_e, p) => { if (isInsideSaveDir(p)) shell.openPath(p); });
ipcMain.on('overlay:reveal', (_e, p) => { if (isInsideSaveDir(p)) shell.showItemInFolder(p); });
ipcMain.on('overlay:open-url', (_e, u) => { if (/^https?:\/\//i.test(u)) shell.openExternal(u); });
ipcMain.on('overlay:copy-text', (_e, t) => clipboard.writeText(String(t)));
ipcMain.on('overlay:copy-file', (_e, p) => {
  if (!isInsideSaveDir(p)) return;
  const img = nativeImage.createFromPath(p);
  if (!img.isEmpty()) clipboard.writeImage(img);
  else clipboard.writeText(p);
});
ipcMain.handle('overlay:save-stack-as', async (_e, paths) => {
  const files = (paths || []).filter(isInsideSaveDir);
  if (!files.length) return null;
  const r = await dialog.showSaveDialog({ title: 'Save stack into a new folder', defaultPath: path.join(app.getPath('desktop'), 'Zapp stack'), buttonLabel: 'Create folder' });
  if (r.canceled || !r.filePath) return null;
  fs.mkdirSync(r.filePath, { recursive: true });
  const moved = [];
  for (const f of files) {
    const dest = path.join(r.filePath, path.basename(f));
    try { fs.renameSync(f, dest); } catch { fs.copyFileSync(f, dest); fs.unlinkSync(f); }
    moved.push(dest);
  }
  shell.openPath(r.filePath);
  return moved;
});

function isInsideSaveDir(p) {
  if (typeof p !== 'string') return false;
  return [settings.get('saveDir'), photoFolder()].some(folder => {
    const rel = path.relative(folder, path.resolve(p));
    return !!rel && !rel.startsWith('..') && !path.isAbsolute(rel);
  });
}

/* ---------------- sending ---------------- */

function openSender(initialPaths = []) {
  if (senderWin && !senderWin.isDestroyed()) {
    if (senderWin.isMinimized()) senderWin.restore();
    senderWin.show(); senderWin.focus();
    if (initialPaths.length) send(senderWin, 'sender:add-paths', initialPaths.map(fileInfo).filter(Boolean));
    return;
  }
  senderWin = new BrowserWindow({
    width: 440, height: 760, minWidth: 380, minHeight: 660,
    title: 'Zapp',
    backgroundColor: '#0E0F12',
    minimizable: true,
    autoHideMenuBar: true,
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: true, nodeIntegration: false },
  });
  senderWin.loadFile(path.join(__dirname, 'sender', 'index.html'));
  senderWin.webContents.once('did-finish-load', () => {
    send(senderWin, 'sender:hello', { me: identity(), peers, receiver: receiverInfo() });
    if (initialPaths.length) send(senderWin, 'sender:add-paths', initialPaths.map(fileInfo).filter(Boolean));
  });
  if (PLATFORM === 'mac' && app.dock) { app.dock.show(); senderWin.on('closed', () => app.dock.hide()); }
}

function fileInfo(p) {
  try {
    const st = fs.statSync(p);
    if (!st.isFile()) return null;
    return { path: p, name: path.basename(p), size: st.size };
  } catch { return null; }
}

ipcMain.handle('sender:open-folder', async (_event, kind) => {
  const folder = kind === 'photos' ? photoFolder() : settings.get('saveDir');
  fs.mkdirSync(folder, { recursive: true });
  return shell.openPath(folder);
});

ipcMain.handle('sender:pick-files', async () => {
  const r = await dialog.showOpenDialog(senderWin, { properties: ['openFile', 'multiSelections'] });
  return r.canceled ? [] : r.filePaths.map(fileInfo).filter(Boolean);
});

ipcMain.handle('sender:file-info', (_e, paths) => (paths || []).map(fileInfo).filter(Boolean));

ipcMain.handle('sender:thumb', async (_e, p) => {
  try {
    const img = await nativeImage.createThumbnailFromPath(p, { width: 300, height: 300 });
    if (!img.isEmpty()) return img.toDataURL();
  } catch { /* ignore */ }
  try {
    const img = nativeImage.createFromPath(p);
    if (!img.isEmpty()) return img.resize({ width: 300 }).toDataURL();
  } catch { /* ignore */ }
  return null;
});

ipcMain.handle('sender:send', async (_e, { peerId, inputs }) => {
  const peer = peers.find((p) => p.id === peerId);
  if (!peer) return { ok: false, error: 'That device is no longer nearby.' };
  const emit = (ev) => send(senderWin, 'sender:event', ev);
  try {
    emit({ type: 'preparing' });
    const items = await prepareItems(inputs, (p) => emit({ type: 'preparing', ...p }));
    if (!items.length) return { ok: false, error: 'Nothing to send.' };
    await sendItems(peer, identity(), items, emit);
    rememberPeer(peer);
    return { ok: true };
  } catch (err) {
    return { ok: false, error: err.message || String(err) };
  }
});

/* ---------------- tray ---------------- */

function createTray() {
  const icon = nativeImage.createFromPath(path.join(ASSETS, PLATFORM === 'mac' ? 'trayTemplate.png' : 'tray.png'));
  if (PLATFORM === 'mac') icon.setTemplateImage(true);
  tray = new Tray(icon);
  tray.setToolTip('Zapp');
  tray.on('drop-files', (_e, files) => openSender(files)); // macOS: drop files on the menu-bar icon
  if (PLATFORM === 'windows') tray.on('click', () => openSender());
  rebuildTrayMenu();
}

function rebuildTrayMenu() {
  if (!tray) return;
  const mode = settings.get('saveMode');
  const login = app.getLoginItemSettings().openAtLogin;
  const menu = Menu.buildFromTemplate([
    { label: `Zapp · ${settings.get('name')}`, enabled: false },
    { label: 'Send to a device…', click: () => openSender() },
    { label: 'Hide Zapp window', visible: PLATFORM === 'mac', click: () => {
      if (senderWin && !senderWin.isDestroyed()) senderWin.hide();
    } },
    {
      label: peers.length ? `Nearby (${peers.length})` : 'No devices nearby yet',
      enabled: peers.length > 0,
      submenu: peers.length ? peers.map((p) => ({ label: `${p.name} — ${p.platform}`, click: () => openSender() })) : undefined,
    },
    { type: 'separator' },
    { label: 'When something arrives', enabled: false },
    { label: 'Save to folder', type: 'radio', checked: mode === 'folder', click: () => settings.set('saveMode', 'folder') },
    { label: 'Copy to clipboard (and save)', type: 'radio', checked: mode === 'clipboard', click: () => settings.set('saveMode', 'clipboard') },
    { label: 'Open Zappy photos', click: () => { fs.mkdirSync(photoFolder(), { recursive: true }); shell.openPath(photoFolder()); } },
    { label: 'Open received folder', click: () => { fs.mkdirSync(settings.get('saveDir'), { recursive: true }); shell.openPath(settings.get('saveDir')); } },
    { label: 'Change save folder…', click: chooseSaveDir },
    { type: 'separator' },
    { label: 'Forget trusted devices', enabled: Object.keys(settings.get('trusted')).length > 0, click: () => { settings.forgetAll(); settings.set('lastPeer', null); send(senderWin, 'sender:receiver', receiverInfo()); rebuildTrayMenu(); } },
    { label: 'Open at login', type: 'checkbox', checked: login, click: (mi) => app.setLoginItemSettings({ openAtLogin: mi.checked }) },
    { type: 'separator' },
    { label: 'Quit Zapp', role: 'quit' },
  ]);
  tray.setContextMenu(menu);
}

async function chooseSaveDir() {
  const r = await dialog.showOpenDialog({ properties: ['openDirectory', 'createDirectory'], defaultPath: settings.get('saveDir') });
  if (!r.canceled && r.filePaths[0]) { settings.set('saveDir', r.filePaths[0]); send(senderWin, 'sender:receiver', receiverInfo()); rebuildTrayMenu(); }
}

/* ---------------- helpers ---------------- */

function send(win, channel, payload) {
  if (win && !win.isDestroyed()) win.webContents.send(channel, payload);
}

function notify(title, body) {
  if (Notification.isSupported()) new Notification({ title, body, silent: true }).show();
}

module.exports = { openSender };
