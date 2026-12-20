'use strict';
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const DEFAULTS = {
  id: null,
  name: null,
  saveMode: 'folder', // 'folder' | 'clipboard'
  saveDir: null,
  trusted: {}, // id -> {name, platform}
};

class Settings {
  constructor(dir, defaults = {}) {
    this.file = path.join(dir, 'zapp-settings.json');
    let data = {};
    try { data = JSON.parse(fs.readFileSync(this.file, 'utf8')); } catch { /* first run */ }
    this.data = { ...DEFAULTS, ...defaults, ...data };
    if (!this.data.id) this.data.id = crypto.randomUUID();
    this.save();
  }
  get(k) { return this.data[k]; }
  set(k, v) { this.data[k] = v; this.save(); }
  trust(sender) { this.data.trusted[sender.id] = { name: sender.name, platform: sender.platform }; this.save(); }
  isTrusted(id) { return !!this.data.trusted[id]; }
  forgetAll() { this.data.trusted = {}; this.save(); }
  save() {
    fs.mkdirSync(path.dirname(this.file), { recursive: true });
    fs.writeFileSync(this.file, JSON.stringify(this.data, null, 2));
  }
}

module.exports = { Settings };
