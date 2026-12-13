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
  focus() { this.focused = true; }
  select() { this.selected = true; }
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
    console, URL, URLSearchParams, AbortController, TextEncoder, setTimeout, clearTimeout, setInterval() {},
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
  return { maxUploadBytes: 25 * 1024 * 1024, actionTimeoutMs: 120000, keepAwake: false,
    battery: { available: true, percent: 51, state: 'discharging', pluggedIn: true }, computer: {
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
test('clipboard is fetched only on demand, sends exact text and clears it on logout', async () => {
  const text = "  Текст\n$(whoami) 'quotes'";
  const result = await app({ saved: 'token', response(url, options) {
    if (url === '/api/clipboard') {
      if (options.method === 'POST') assert.equal(options.body, text);
      return { text };
    }
    return connectedResponse(url);
  } });
  await result.context.poll();
  assert.equal(result.calls.some(call => call.url === '/api/clipboard'), false);
  await result.elements.get('clipboard-get').events.click();
  assert.equal(result.elements.get('clipboard-text').value, text);
  await result.elements.get('clipboard-send').events.click();
  assert.equal(result.calls.at(-1).options.method, 'POST');
  assert.equal([...result.storage.values()].includes(text), false);
  result.context.logout(); assert.equal(result.elements.get('clipboard-text').value, '');
});
test('clipboard counts UTF-8 bytes and local HTTP copy offers native selection', async () => {
  const result = await app({ saved: 'token', response: connectedResponse });
  const field = result.elements.get('clipboard-text');
  field.value = 'я'.repeat(32769); field.events.input();
  assert.equal(result.elements.get('clipboard-send').disabled, true);
  field.value = 'Привет'; field.events.input();
  assert.equal(result.elements.get('clipboard-send').disabled, false);
  await result.elements.get('clipboard-copy').events.click();
  assert.equal(field.selected, true);
  assert.match(result.elements.get('message').textContent, /Текст выделен/);
});
test('awake switch applies server state and battery does not confuse AC power with charging', async () => {
  const result = await app({ saved: 'token', response(url, options) {
    if (url === '/api/awake') return { keepAwake: options.body === 'on' };
    return connectedResponse(url);
  } });
  assert.equal(result.elements.get('computer-battery').textContent, '51%');
  assert.equal(result.elements.get('computer-power').textContent, 'От сети · Разряжается');
  const button = result.elements.get('awake-toggle');
  await button.events.click(); assert.equal(button['aria-checked'], 'true');
  assert.equal(result.calls.at(-1).options.body, 'on');
  await button.events.click(); assert.equal(button['aria-checked'], 'false');
  assert.equal(result.calls.at(-1).options.body, 'off');
});
test('failed awake request does not show success or change the switch', async () => {
  const result = await app({ saved: 'token', response(url) {
    if (url === '/api/awake') return { ok: false, status: 502, error: 'Ошибка caffeinate' };
    return connectedResponse(url);
  } });
  const button = result.elements.get('awake-toggle');
  await button.events.click(); assert.equal(button['aria-checked'], 'false');
  assert.match(result.elements.get('message').textContent, /Ошибка caffeinate/);
});
test('a late status response cannot undo a confirmed awake change', async () => {
  let delayed = false;
  let release;
  const result = await app({ saved: 'token', response(url, options) {
    if (url === '/api/status' && delayed) return new Promise(resolve => { release = () => resolve(connectedResponse(url)); });
    if (url === '/api/awake') return { keepAwake: options.body === 'on' };
    return connectedResponse(url);
  } });
  delayed = true;
  const poll = result.context.poll();
  await result.elements.get('awake-toggle').events.click();
  release(); await poll;
  assert.equal(result.elements.get('awake-toggle')['aria-checked'], 'true');
});
test('clipboard arriving after logout is discarded', async () => {
  let release;
  const result = await app({ saved: 'token', response(url) {
    if (url === '/api/clipboard') return new Promise(resolve => { release = () => resolve({ text: 'private text' }); });
    return connectedResponse(url);
  } });
  const pending = result.elements.get('clipboard-get').events.click();
  result.context.logout(); release(); await pending;
  assert.equal(result.elements.get('clipboard-text').value, '');
  assert.equal(result.elements.get('dashboard').hidden, true);
});
test('warnings and project state update after a successful status poll', async () => {
  let healthy=false;
  const result=await app({ saved:'token', response(url) {
    const data=connectedResponse(url);
    if(url==='/api/actions') return data;
    return { ...data, project:{ state:healthy ? 'running' : 'unavailable', message:healthy ? 'Проект отвечает' : 'HTTP 503' },
      alerts:healthy ? [] : [{ id:'project-unavailable', message:'HTTP 503' },{ id:'low-battery',message:'Низкий заряд' }] };
  } });
  assert.equal(result.elements.get('alerts-panel').hidden,false);
  assert.equal(result.elements.get('alerts-list').children.length,2);
  assert.equal(result.elements.get('project-status').textContent,'Не отвечает');
  healthy=true; await result.context.poll();
  assert.equal(result.elements.get('alerts-panel').hidden,true);
  assert.equal(result.elements.get('project-status').textContent,'Отвечает');
});
test('project restart asks for confirmation before sending a single action', async () => {
  const result=await app({ saved:'token', response(url) {
    if(url==='/api/actions') return [{ id:'project-restart',title:'Перезапустить проект',description:'Стоп, затем старт',enabled:true }];
    return connectedResponse(url);
  } });
  const button=result.elements.get('actions').children[0]; button.events.click();
  assert.equal(result.elements.get('confirm-dialog').open,true);
  assert.equal(result.calls.some(call => call.url==='/api/actions/project-restart'),false);
  await result.elements.get('confirm-action').events.click();
  assert.equal(result.calls.filter(call => call.url==='/api/actions/project-restart').length,1);
});
