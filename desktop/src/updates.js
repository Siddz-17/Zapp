'use strict';
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const { pipeline } = require('node:stream/promises');

const releases = 'https://github.com/Siddz-17/Zapp/releases';
const key = fs.readFileSync(path.join(__dirname, 'update-public.pem'));

function validate(manifest, signature, version, platform, arch, publicKey = key) {
  if (!crypto.verify(null, Buffer.from(manifest), publicKey, Buffer.from(signature, 'base64'))) {
    throw new Error('Invalid Zapp update signature');
  }
  const { tag, hashes } = JSON.parse(manifest);
  if (!/^v1\.1\.\d+$/.test(tag)) throw new Error('Invalid update version');
  const build = Number(tag.slice(5));
  if (build <= Number(version.split('.')[2])) return null;
  const name = platform === 'darwin' ? 'Zapp-' + arch + '.zip' : 'Zapp-Windows.exe';
  if (!/^[0-9a-f]{64}$/.test(hashes[name])) throw new Error('Missing update digest');
  return { url: releases + '/download/' + tag + '/' + name, name, digest: hashes[name] };
}

async function download(url) {
  const response = await fetch(url, { signal: AbortSignal.timeout(300000) });
  if (!response.ok) throw new Error('Zapp release unavailable: ' + response.status);
  return response;
}

async function stage(app) {
  const base = releases + '/latest/download/update.json';
  const [manifest, signature] = await Promise.all([base, base + '.sig'].map(async url => (await download(url)).text()));
  const update = validate(manifest, signature, app.getVersion(), process.platform, process.arch);
  if (!update) return;
  const root = fs.mkdtempSync(path.join(app.getPath('temp'), 'zapp-'));
  const file = path.join(root, update.name);
  try {
    await pipeline((await download(update.url)).body, fs.createWriteStream(file, { flags: 'wx' }));
    const hash = crypto.createHash('sha256');
    for await (const chunk of fs.createReadStream(file)) hash.update(chunk);
    if (hash.digest('hex') !== update.digest) throw new Error('Zapp digest mismatch');
    if (process.platform === 'win32') {
      return () => spawn(file, ['/S', '--updated'], { detached: true, stdio: 'ignore' }).unref();
    }
    const current = path.resolve(process.execPath, '../../..');
    if (path.basename(current) !== 'Zapp.app') throw new Error('Unexpected app path');
    fs.accessSync(path.dirname(current), fs.constants.W_OK);
    execFileSync('/usr/bin/ditto', ['-x', '-k', file, root]);
    const next = path.join(root, 'Zapp.app');
    fs.accessSync(path.join(next, 'Contents/MacOS/Zapp'), fs.constants.X_OK);
    fs.unlinkSync(file);
    // Replace only after Electron exits. Keep the original until the move succeeds.
    return () => spawn('/bin/sh', ['-c', [
      'while kill -0 "$1" 2>/dev/null; do sleep 1; done',
      'mv "$2" "$3/previous.app" || exit 1',
      'mv "$3/Zapp.app" "$2" || { mv "$3/previous.app" "$2"; exit 1; }',
      '/usr/bin/trash "$3/previous.app" 2>/dev/null || true',
    ].join('\n'), 'zapp', String(process.pid), current, root], { detached: true, stdio: 'ignore' }).unref();
  } catch (error) {
    fs.rmSync(root, { recursive: true, force: true });
    throw error;
  }
}

function watchUpdates(app, Notification) {
  if (!app.isPackaged || !['darwin', 'win32'].includes(process.platform)) return;
  const check = async () => {
    try {
      const install = await stage(app);
      if (install) {
        app.once('will-quit', install);
        new Notification({ title: 'Zapp update ready', body: 'The update will install when you quit Zapp.' }).show();
        return;
      }
    } catch (error) { console.warn('Zapp update check failed', error.message); }
    setTimeout(check, 15 * 60 * 1000).unref();
  };
  check();
}

module.exports = { watchUpdates, validate };
