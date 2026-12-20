'use strict';
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const API = '/zapp/v1';
const MAX_ITEMS = 500;
const MAX_OFFER_BYTES = 2 * 1024 * 1024;
const MAX_TEXT = 256 * 1024;

function sanitizeName(name) {
  let base = path.basename(String(name || '')).replace(/[\u0000-\u001f<>:"/\\|?*]/g, '_').trim();
  base = base.replace(/^\.+/, ''); // no hidden / relative names
  if (!base) base = 'file';
  if (base.length > 180) {
    const ext = path.extname(base).slice(0, 20);
    base = base.slice(0, 180 - ext.length) + ext;
  }
  return base;
}

function uniquePath(dir, name) {
  const ext = path.extname(name);
  const stem = name.slice(0, name.length - ext.length);
  let candidate = path.join(dir, name);
  let i = 1;
  while (fs.existsSync(candidate)) {
    candidate = path.join(dir, `${stem} (${i})${ext}`);
    i++;
  }
  return candidate;
}

function sha256File(filePath) {
  return new Promise((resolve, reject) => {
    const h = crypto.createHash('sha256');
    fs.createReadStream(filePath)
      .on('data', (c) => h.update(c))
      .on('error', reject)
      .on('end', () => resolve(h.digest('hex')));
  });
}

function guessMime(name) {
  const ext = path.extname(name).toLowerCase().slice(1);
  const map = {
    jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', gif: 'image/gif', webp: 'image/webp',
    avif: 'image/avif', dng: 'image/x-adobe-dng', tif: 'image/tiff', tiff: 'image/tiff', heic: 'image/heic', heif: 'image/heif', bmp: 'image/bmp', svg: 'image/svg+xml',
    mp4: 'video/mp4', mov: 'video/quicktime', webm: 'video/webm', mkv: 'video/x-matroska', m4v: 'video/mp4',
    mp3: 'audio/mpeg', m4a: 'audio/mp4', wav: 'audio/wav',
    pdf: 'application/pdf', txt: 'text/plain', md: 'text/markdown', csv: 'text/csv',
    zip: 'application/zip', doc: 'application/msword',
    docx: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
    xlsx: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    pptx: 'application/vnd.openxmlformats-officedocument.presentationml.presentation',
    apk: 'application/vnd.android.package-archive',
  };
  return map[ext] || 'application/octet-stream';
}

function isUrl(text) {
  return /^https?:\/\/\S+$/i.test(String(text || '').trim());
}

module.exports = { API, MAX_ITEMS, MAX_OFFER_BYTES, MAX_TEXT, sanitizeName, uniquePath, sha256File, guessMime, isUrl };
