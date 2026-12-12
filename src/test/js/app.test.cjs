const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const web = path.resolve(__dirname, '../../main/resources/web');
const source = fs.readFileSync(path.join(web, 'app.js'), 'utf8');
const html = fs.readFileSync(path.join(web, 'index.html'), 'utf8');

// A small DOM substitute: tests the actual application script without a browser or network.
class Element {
  constructor(tag = 'div') {
    this.tagName = tag.toUpperCase(); this.children = []; this.events = {};
    this.files = []; this.hidden = false; this.disabled = false; this.dataset = {};
    this.classList = { add() {}, remove() {}, toggle() {} };
  }
  get value() { return this._value ?? (this.tagName === 'SELECT' ? this.children[0]?.value || '' : ''); }
  set value(value) { this._value = value; }
  append(...children) { this.children.push(...children); }
  replaceChildren(...children) { this.children = children; this._value = undefined; }
  addEventListener(name, callback) { this.events[name] = callback; }
  setAttribute(name, value) { this[name] = value; }
  removeAttribute(name) { delete this[name]; }
  querySelectorAll(tag) { return this.children.filter(child => child.tagName === tag.toUpperCase()); }
  showModal() { this.open = true; }
  close() { this.open = false; }
}
async function app({ saved = '', hash = '', hostname = '192.168.1.25', response } = {}) {
  const elements = new Map();
  for (const match of html.matchAll(/<(\w+)[^>]*\bid="([^"]+)"[^>]*>/g)) {
    const element = new Element(match[1]); element.hidden = /\bhidden\b/.test(match[0]);
    elements.set(match[2], element);
  }
  const calls = []; const storage = new Map(saved ? [['mac-remote-token', saved]] : []);
  const browserStorage = {
    getItem: key => storage.get(key) || null,
    setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key)
  };
  const location = { hostname, hash, pathname: '/' };
  const context = vm.createContext({
    console, URL, URLSearchParams, AbortController, setTimeout, clearTimeout, setInterval() {},
    localStorage: browserStorage, sessionStorage: { getItem() { return null; }, removeItem() {} }, location,
    window: { history: { replaceState(_state, _title, url) { location.hash = ''; location.replacedWith = url; } } },
    document: {
      hidden: false, addEventListener() {}, createElement: tag => new Element(tag), createTextNode: text => ({ text }),
      getElementById(id) { assert.ok(elements.has(id), 'Missing HTML element: ' + id); return elements.get(id); }
    },
    async fetch(url, options) {
      calls.push({ url, options });
      const answer = response ? await response(url, options) : {};
      return { status: 200, ok: true, headers: { get: () => 'application/json' }, json: async () => answer, ...answer };
    }
  });
  await vm.runInContext(source, context);
  return { context, elements, calls, storage, location };
}
function connectedResponse(url) {
  if (url === '/api/actions') return [];
  return { maxUploadBytes: 25 * 1024 * 1024, actionTimeoutMs: 120000, computer: {
    system: 'macOS test', cpuPercent: 12, memoryUsedBytes: 8 * 1024 ** 3,
    memoryTotalBytes: 16 * 1024 ** 3, diskFreeBytes: 50 * 1024 ** 3, serverUptimeSeconds: 100
  } };
}
test('new phone asks for a six-digit code and makes no unauthenticated status requests', async () => {
  const result = await app();
  assert.equal(result.calls.length, 0);
  assert.match(html, /inputmode="numeric"/);
  assert.match(html, /maxlength="6"/);
});
test('QR code is removed from the URL, exchanged once, and connection is remembered', async () => {
  const result = await app({ hash: '#code=012345', response(url, options) {
    if (url === '/api/pair') { assert.equal(options.body, '012345'); return { token: 'long-private-token' }; }
    return connectedResponse(url);
  } });
  assert.equal(result.location.hash, '');
  assert.equal(result.location.replacedWith, '/');
  assert.equal(result.calls[0].url, '/api/pair');
  assert.equal(result.calls[1].options.headers.Authorization, 'Bearer long-private-token');
  assert.equal(result.storage.get('mac-remote-token'), 'long-private-token');
  assert.equal(result.elements.get('dashboard').hidden, false);
  assert.equal(result.elements.get('computer-cpu').textContent, '12%');
});
test('remembered phone reconnects without entering a code', async () => {
  const result = await app({ saved: 'saved-token', response: connectedResponse });
  assert.deepEqual(result.calls.map(call => call.url), ['/api/status', '/api/actions']);
  assert.equal(result.elements.get('login').hidden, true);
  result.context.logout();
  assert.equal(result.storage.has('mac-remote-token'), false);
  assert.equal(result.elements.get('dashboard').hidden, true);
});
test('already connected phone can reopen a used QR without trying to reuse its code', async () => {
  const result = await app({ saved: 'saved-token', hash: '#code=012345', response: connectedResponse });
  assert.equal(result.location.hash, '');
  assert.equal(result.calls.some(call => call.url === '/api/pair'), false);
  assert.equal(result.elements.get('dashboard').hidden, false);
});
test('revoked token is forgotten and login form is shown', async () => {
  const result = await app({ saved: 'revoked-token', response() {
    return { status: 401, ok: false, error: 'invalid' };
  } });
  assert.equal(result.storage.has('mac-remote-token'), false);
  assert.equal(result.elements.get('login').hidden, false);
  assert.match(result.elements.get('message').textContent, /Подключение сброшено/);
});
test('sleep requires confirmation and only confirm sends the command', async () => {
  const result = await app({ saved: 'token', response(url) {
    if (url === '/api/actions') return [{ id: 'sleep', title: 'Усыпить Mac', description: 'Сон', enabled: true }];
    return connectedResponse(url);
  } });
  const button = result.elements.get('actions').children[0];
  button.events.click();
  assert.equal(result.elements.get('confirm-dialog').open, true);
  assert.equal(result.calls.some(call => call.url.includes('/api/actions/')), false);
  result.elements.get('cancel-action').events.click();
  assert.equal(result.elements.get('confirm-dialog').open, false);
  button.events.click();
  await result.elements.get('confirm-action').events.click();
  assert.equal(result.elements.get('confirm-dialog').open, false);
  assert.equal(result.calls.at(-1).url, '/api/actions/sleep');
});
