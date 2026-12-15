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
  getAttribute(name) { return this[name]; }
  removeAttribute(name) { delete this[name]; }
  querySelectorAll(tag) { return this.children.filter(child => child.tagName === tag.toUpperCase()); }
  showModal() { this.open = true; }
  close() { this.open = false; }
  focus() { this.focused = true; }
  select() { this.selected = true; }
}
async function app({ layout, saved = '', hash = '', hostname = '192.168.1.25', response } = {}) {
  const elements = new Map();
  for (const match of html.matchAll(/<(\w+)[^>]*\bid="([^"]+)"[^>]*>/g)) {
    const element = new Element(match[1]); element.hidden = /\bhidden\b/.test(match[0]);
    elements.set(match[2], element);
  }
  const calls = []; const storage = new Map(saved ? [['mac-remote-token', saved]] : []);
  if (layout) storage.set('mac-remote-pins', layout);
  const session = new Map();
  const browserStorage = {
    getItem: key => storage.get(key) || null,
    setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key)
  };
  const location = { hostname, hash, pathname: '/' };
  const context = vm.createContext({
    console, URL, URLSearchParams, AbortController, TextEncoder, setTimeout: (...args) => setTimeout(...args).unref(), clearTimeout, setInterval() {},
    localStorage: browserStorage, sessionStorage: { getItem:key=>session.get(key), setItem:(key,value)=>session.set(key,value), removeItem:key=>session.delete(key) }, location,
    window: { scrollTo() {}, history: { replaceState(_state, _title, url) { location.hash = ''; location.replacedWith = url; } } },
    document: {
      hidden: false, listeners: {}, addEventListener(name, fn) { (this.listeners[name] ??= []).push(fn); }, createElementNS: (namespaceURI, tag) => Object.assign(new Element(tag), {namespaceURI}), createElement: tag => new Element(tag), createTextNode: text => ({ text }),
      getElementById(id) { assert.ok(elements.has(id), 'Missing HTML element: ' + id); return elements.get(id); }
    },
    async fetch(url, options) {
      calls.push({ url, options });
      const answer = response ? await response(url, options) : {};
      return { status: 200, ok: true, headers: { get: () => 'application/json' }, json: async () => answer, ...answer };
    }
  });
  await vm.runInContext(source, context);
  return { context, elements, calls, storage, session, location };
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
  result.elements.get('open-project').events.click();
  assert.equal(result.elements.get('project-dialog').open,true);
  const button=result.elements.get('project-actions').children[0]; button.events.click();
  assert.equal(result.elements.get('confirm-dialog').open,true);
  assert.equal(result.calls.some(call => call.url==='/api/actions/project-restart'),false);
  await result.elements.get('confirm-action').events.click();
  assert.equal(result.calls.filter(call => call.url==='/api/actions/project-restart').length,1);
});

function fullResponse(url) {
  if (url !== '/api/actions') return connectedResponse(url);
  return ['workspace','project','project-stop','project-restart','lock','display-off','sleep','uploads',
    'volume-down','volume-up','volume-mute'].map(id => ({ id, title:id, enabled:true }));
}
test('tabs and exchange modes preserve drafts without reading the Mac', async () => {
  const { elements, calls } = await app({saved:'token',response:fullResponse});
  const get = id => elements.get(id);
  assert.equal(get('home').hidden, false);
  assert.equal(get('mac').hidden, true);
  assert.equal(get('charge').textContent, '51%');
  get('actions').children.find(b => b.dataset.id === 'file').events.click();
  assert.equal(get('share').hidden,false);
  assert.equal(get('file-panel').hidden,false);
  get('mode-clipboard').events.click();
  get('clipboard-text').value='draft';
  get('battery').events.click();
  assert.equal(get('mac').hidden,false);
  get('tab-share').events.click();
  assert.equal(get('clipboard-panel').hidden,false);
  assert.equal(get('clipboard-text').value,'draft');
  assert.equal(calls.length,2);
});
test('editing pins reorders locally, survives reload and keeps unpinned commands available', async () => {
  const {elements,storage,calls} = await app({saved:'token',response:fullResponse});
  const get = id => elements.get(id);
  const choice = id => get('choices').children.find(b => b.dataset.id === id);
  get('customize').events.click();
  assert.equal(choice('sleep').disabled,true);
  choice('workspace').events.click();
  choice('sleep').events.click();
  get('save').events.click();
  const layout = storage.get('mac-remote-pins');
  const ids = ['project','lock','display-off','screenshot','file','sleep'];
  assert.deepEqual(JSON.parse(layout),ids);
  assert.equal(calls.length,2);
  get('all').events.click();
  await choice('workspace').events.click();
  assert.equal(calls.at(-1).url,'/api/actions/workspace');
  const second=await app({saved:'token',layout,response:fullResponse});
  assert.deepEqual(second.elements.get('actions').children.map(b=>b.dataset.id),ids);
});
test('unknown and repeated pins cannot add arbitrary commands', async () => {
  const {elements}=await app({saved:'token',layout:'["other","__proto__","lock","lock"]',response:fullResponse});
  assert.deepEqual(elements.get('actions').children.map(b=>b.dataset.id),['lock']);
});
test('sound buttons send a single POST and prevent competing actions', async () => {
  let release;
  const { elements,calls }=await app({saved:'token',response(url) {
    if(url.endsWith('/volume-mute')) return new Promise(resolve=>{ release=()=>resolve({keepAwake:false}); });
    return fullResponse(url);
  }});
  const request = elements.get('volume-mute').events.click();
  assert.equal(elements.get('volume-up').disabled,true);
  assert.equal(elements.get('awake-toggle').disabled,true);
  await elements.get('volume-up').events.click();
  assert.equal(calls.length,3);
  assert.equal(calls.at(-1).options.method,'POST');
  assert.equal(calls.at(-1).url,'/api/actions/volume-mute');
  release(); await request;
  assert.equal(elements.get('volume-up').disabled,false);
});
test('disabling a project keeps its explanation reachable without offering a broken shortcut', async () => {
  const {elements}=await app({saved:'token',response(url) {
    const data=fullResponse(url);
    if(url==='/api/actions') for(const action of data) if(action.id.startsWith('project')) action.enabled=false;
    return data;
  }});
  assert.equal(elements.get('actions').children[1].dataset.id,'sleep');
  elements.get('all').events.click();
  elements.get('choices').children.find(b=>b.dataset.id==='project').events.click();
  assert.equal(elements.get('project-dialog').open,true);
  assert.ok(elements.get('project-actions').children.every(b=>b.disabled));
});
test('a late screenshot cannot reappear after logout', async () => {
  let release;
  const {elements,context}=await app({saved:'token',response(url) {
    if(url==='/api/screenshot') return new Promise(resolve=>{release=()=>resolve({headers:{get:()=> 'image/png'},blob:async()=>new Blob(['abc'])});});
    return fullResponse(url);
  }});
  const pending = elements.get('actions').children.find(b=>b.dataset.id==='screenshot').events.click();
  assert.equal(elements.get('screenshot-panel').hidden,false);
  context.logout(); release(); await pending;
  assert.equal(elements.get('screenshot-preview').hidden,true);
  assert.equal(elements.get('screenshot-image').src,undefined);
});

test('restarting the server reloads changed shortcuts and upload limit without losing drafts', async () => {
  let restarted=false;
  const {elements,context,calls}=await app({saved:'token',response(url) {
    const data=fullResponse(url);
    if(url==='/api/actions') {
      for(const action of data) if(action.id.startsWith('project')) action.enabled=restarted;
      return data;
    }
    return {...data,instanceId:restarted?'second':'first',maxUploadBytes:(restarted?5:25)*1024*1024};
  }});
  elements.get('clipboard-text').value='draft';
  assert.equal(elements.get('actions').children[1].dataset.id,'sleep');
  restarted=true;
  await context.poll(); await context.poll();
  assert.equal(elements.get('actions').children[1].dataset.id,'project');
  assert.match(elements.get('upload-limit').textContent,/До 5 МБ/);
  assert.equal(elements.get('clipboard-text').value,'draft');
  assert.equal(calls.filter(call=>call.url==='/api/actions').length,2);
});

test('Telegram invitation uses the fragment once and keeps the owner key private',async()=>{
  const key='a'.repeat(43);
  const result=await app({saved:'owner',hash:'#invite='+key,response(url,options) {
    if(url==='/api/invite') {
      assert.equal(options.body,key);
      assert.equal(options.headers.Authorization,undefined);
      return {token:'tg.temporary'};
    }
    assert.equal(options.headers.Authorization,'Bearer tg.temporary');
    return connectedResponse(url);
  }});
  assert.equal(result.location.hash,'');
  assert.equal(result.elements.get('dashboard').hidden,false);
  assert.deepEqual(result.calls.map(call=>call.url),['/api/invite','/api/status','/api/actions']);
  assert.equal(result.storage.get('mac-remote-token'),'owner');
  assert.equal(result.session.get('mac-remote-guest'),'tg.temporary');
  result.context.logout();
  assert.equal(result.session.size,0);
  assert.equal(result.storage.get('mac-remote-token'),'owner');
});
test('expired Telegram invitation shows a useful error without attempting QR login',async()=>{
  const result=await app({hash:'#invite='+'a'.repeat(43),response(){
    return {ok:false,status:410,error:'Ссылка истекла'};
  }});
  assert.equal(result.calls.length,1);
  assert.equal(result.elements.get('dashboard').hidden,true);
  assert.match(result.elements.get('message').textContent,/истекла/);
});

test('live pin draws the newest frame and stops when the page is hidden', async () => {
  let finish;
  const waiting = new Promise(resolve => { finish = resolve; });
  const result = await app({ saved: 'owner', layout: '["live"]', response(url, options) {
    if (url === '/api/live/start') return { id: 'one' };
    if (url === '/api/live/frame') {
      if (options.headers['X-Live-After'] === '0') return { headers: { get: () => '8' }, blob: async () => new Blob(['image']) };
      finish(options);
      return new Promise((_,reject) => options.signal.addEventListener('abort', () => reject(new Error('abort'))));
    }
    return connectedResponse(url);
  } });
  const get = id => result.elements.get(id);
  let draws = 0;
  result.context.createImageBitmap = async () => ({width:960, height:600, close() {}});
  get('live-image').getContext = () => ({drawImage() { draws++; }});
  get('live-quality').value = 'fast';
  assert.equal(result.calls.length, 2);
  const showing = get('actions').children[0].events.click();
  const next = await waiting;
  assert.equal(next.headers['X-Live-Id'], 'one');
  assert.equal(next.headers['X-Live-After'], '8');
  assert.equal(draws, 1);
  assert.equal(get('live-image').hidden, false);
  get('live-expand').events.click();
  assert.equal(get('live-expand')['aria-pressed'], 'true');
  result.context.document.hidden = true;
  for (const fn of result.context.document.listeners.visibilitychange) fn();
  await showing;
  assert.equal(result.calls.at(-1).url, '/api/live/stop');
  assert.equal(get('live-image').width, 0);
  assert.equal(get('live-image').hidden, true);
  assert.equal(get('live-expand')['aria-pressed'], 'false');
});
test('leaving the screen before launch completes closes the late session', async () => {
  let accept;
  const { elements, calls } = await app({saved:'owner', response(url) {
    if (url === '/api/live/start') return new Promise(resolve => { accept = resolve; });
    return connectedResponse(url);
  }});
  elements.get('tab-share').events.click();
  elements.get('mode-screenshot').events.click();
  assert.equal(calls.length, 2);
  const started = elements.get('live-toggle').events.click();
  elements.get('mode-file').events.click();
  accept({id:'late'});
  await started;
  assert.equal(calls.at(-1).options.headers['X-Live-Id'],'late');
  assert.equal(calls.at(-1).url,'/api/live/stop');
  assert.ok(!calls.some(c => c.url === '/api/live/frame'));
});
test('stopping on Mac clears the viewer and shows the reason', async () => {
  const { elements } = await app({ saved:'owner', response(url) {
    if (url === '/api/live/start') return { id:'s' };
    if (url === '/api/live/frame') return {ok:false, status:410, error:'Показ остановлен на Mac.'};
    return connectedResponse(url);
  }});
  await elements.get('live-toggle').events.click();
  assert.equal(elements.get('live-status').textContent,'Показ остановлен на Mac.');
  assert.equal(elements.get('live-quality').hidden,false);
  assert.equal(elements.get('live-image').hidden,true);
});
