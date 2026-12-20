'use strict';
/* Dev-only: launches the real app, plays a phone sending a stack, accepts it, and saves screenshots.
   Usage: SAMPLES=<dir> SHOTS=<dir> xvfb-run -s "-screen 0 1440x900x24" electron test/visual-harness.js */
const { app, BrowserWindow } = require('electron');
const fs = require('fs');
const os = require('os');
const path = require('path');

const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'zapp-harness-'));
app.setPath('userData', path.join(tmp, 'user'));
app.setPath('downloads', path.join(tmp, 'downloads'));
process.env.ZAPP_DEV_PORT_FILE = path.join(tmp, 'port');
app.commandLine.appendSwitch('enable-transparent-visuals');

const { openSender } = require('../src/main.js');
const { prepareItems, sendItems } = require('../src/core/client');

const SAMPLES = process.env.SAMPLES;
const SHOTS = process.env.SHOTS;
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const phone = { id: 'pixel-9-demo', name: "Karthik's Pixel 9", platform: 'android' };

async function shot(win, name) {
  const img = await win.webContents.capturePage();
  fs.writeFileSync(path.join(SHOTS, name), img.toPNG());
  console.log('shot', name);
}
function overlayWin() { return BrowserWindow.getAllWindows().find((w) => w.webContents.getURL().includes('overlay')); }

app.whenReady().then(async () => {
  try {
    await wait(2500);
    const port = Number(fs.readFileSync(process.env.ZAPP_DEV_PORT_FILE, 'utf8'));
    const peer = { host: '127.0.0.1', port };
    const ov = overlayWin();

    // 1) a stack of 4 photos + a PDF
    const photos = fs.readdirSync(SAMPLES).filter((f) => f.endsWith('.jpg')).sort().map((f) => ({ path: path.join(SAMPLES, f) }));
    const items = await prepareItems([...photos, { path: path.join(SAMPLES, 'Trip itinerary.pdf') }]);
    const sending = sendItems(peer, phone, items);
    await wait(900);
    await shot(ov, '1-offer.png');
    await ov.webContents.executeJavaScript(`document.querySelector('.offer .btn.primary').click()`);
    await sending;
    await wait(1200);

    // 2) a single photo (trusted? no — accept again) and a text snippet
    const one = sendItems(peer, phone, await prepareItems([{ path: photos[2].path }]));
    await wait(500);
    await ov.webContents.executeJavaScript(`document.querySelector('.offer .btn.primary').click()`);
    await one;
    const txt = sendItems(peer, phone, await prepareItems([{ text: 'Gate B14 · boarding 18:40 · seat 23A' }]));
    await wait(500);
    await ov.webContents.executeJavaScript(`document.querySelector('.offer .btn.primary').click()`);
    await txt;
    await wait(1200);
    await shot(ov, '2-papers.png');

    // 3) open the ribbon for the stack
    await ov.webContents.executeJavaScript(`[...document.querySelectorAll('.actions button')].find(b => b.textContent === 'Browse').click()`);
    await wait(700);
    await shot(ov, '3-ribbon.png');

    // 4) sender window with a fake nearby phone and queued files
    openSender([photos[0].path, photos[1].path, path.join(SAMPLES, 'Trip itinerary.pdf')]);
    await wait(1800);
    const sw = BrowserWindow.getAllWindows().find((w) => w.webContents.getURL().includes('sender'));
    sw.webContents.send('sender:peers', [
      { id: 'p1', name: "Karthik's Pixel 9", platform: 'android', host: '127.0.0.1', port },
      { id: 'p2', name: 'Work PC', platform: 'windows', host: '127.0.0.1', port },
    ]);
    await wait(400);
    await sw.webContents.executeJavaScript(`document.querySelector('.peer').click()`);
    await wait(700);
    await shot(sw, '4-sender.png');

    const received = fs.readdirSync(path.join(tmp, 'downloads', 'Zapp'));
    console.log('RECEIVED', JSON.stringify(received));
  } catch (e) {
    console.error('HARNESS ERROR', e);
  }
  app.exit(0);
});
