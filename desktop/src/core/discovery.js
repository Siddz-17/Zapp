'use strict';
const { EventEmitter } = require('events');
const net = require('net');

/** mDNS advertise + browse for _zapp._tcp. Emits 'change' with the peer list. */
class Discovery extends EventEmitter {
  constructor(identity) {
    super();
    this.identity = identity;
    this.peers = new Map();
  }

  start(port) {
    const { Bonjour } = require('bonjour-service');
    this.bonjour = new Bonjour();
    const { id, name, platform } = this.identity;
    this.publication = this.bonjour.publish({
      name: `${name} · ${id.slice(0, 6)}`,
      type: 'zapp',
      port,
      txt: { id, name, platform, v: '1' },
    });
    this.browser = this.bonjour.find({ type: 'zapp' });
    this.browser.on('up', (s) => this._up(s));
    this.browser.on('down', (s) => this._down(s));
    this.refresh = setInterval(() => { try { this.browser.update(); } catch { /* ignore */ } }, 8000);
  }

  _up(s) {
    const txt = s.txt || {};
    if (!txt.id || txt.id === this.identity.id) return;
    const addrs = (s.addresses || []).filter((a) => net.isIPv4(a));
    const source = s.referer?.address;
    const host = addrs.includes(source) ? source : addrs[0] || source;
    if (!host) return;
    this.peers.set(txt.id, { id: txt.id, name: txt.name || s.name, platform: txt.platform || 'unknown', host, port: s.port, fqdn: s.fqdn });
    this.emit('change', this.list());
  }

  _down(s) {
    const txt = s.txt || {};
    for (const [id, p] of this.peers) {
      if (id === txt.id || p.fqdn === s.fqdn) this.peers.delete(id);
    }
    this.emit('change', this.list());
  }

  list() { return [...this.peers.values()].sort((a, b) => a.name.localeCompare(b.name)); }

  stop() {
    clearInterval(this.refresh);
    try { this.browser && this.browser.stop(); } catch { /* ignore */ }
    return new Promise((r) => {
      if (!this.bonjour) return r();
      this.bonjour.unpublishAll(() => { this.bonjour.destroy(); r(); });
    });
  }
}

module.exports = { Discovery };
