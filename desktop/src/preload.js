'use strict';
const { contextBridge, ipcRenderer, webUtils } = require('electron');

const SEND = new Set([
  'overlay:set-interactive', 'overlay:respond-offer', 'overlay:start-drag', 'overlay:open', 'overlay:reveal',
  'overlay:open-url', 'overlay:copy-text', 'overlay:copy-file',
]);
const INVOKE = new Set(['overlay:thumb', 'overlay:save-stack-as', 'sender:open-folder', 'sender:pick-files', 'sender:file-info', 'sender:send', 'sender:thumb']);
const ON = new Set([
  'overlay:offer', 'overlay:offer-closed', 'overlay:session-start', 'overlay:progress', 'overlay:item',
  'overlay:session-done', 'overlay:session-cancel',
  'sender:receiver', 'sender:hello', 'sender:peers', 'sender:event', 'sender:add-paths',
]);

contextBridge.exposeInMainWorld('zapp', {
  send: (ch, payload) => { if (SEND.has(ch)) ipcRenderer.send(ch, payload); },
  invoke: (ch, payload) => (INVOKE.has(ch) ? ipcRenderer.invoke(ch, payload) : Promise.reject(new Error('blocked'))),
  on: (ch, fn) => { if (ON.has(ch)) ipcRenderer.on(ch, (_e, data) => fn(data)); },
  pathForFile: (file) => webUtils.getPathForFile(file),
  platform: process.platform,
});
