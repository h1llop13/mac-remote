'use strict';
const $ = id => document.getElementById(id);
const onMac = ['127.0.0.1', 'localhost'].includes(location.hostname);
let token = '';
try {
  token = sessionStorage.getItem('mac-remote-guest') || localStorage.getItem('mac-remote-token')
    || sessionStorage.getItem('mac-remote-token') || '';
} catch { }
let maxBytes = 25 * 1024 * 1024;
let actionTimeoutMs = 130000;
let loggedIn = false;
let instanceId;
let actionBusy = false;
let uploadBusy = false;
let clipboardBusy = false;
let awakeBusy = false;
let keepAwake = false;
let awakeRevision = 0;
let polling = false;
let liveView = null;
let screenshotUrl = '';
let pendingAction = null;
let pairingCode = '';
let qrAddress = '';
const history = [];

let messageTimer;
function message(text, error = false) {
  clearTimeout(messageTimer);
  messageTimer = setTimeout(() => { $('message').hidden = true; }, error ? 8500 : 3000);
  $('message').textContent = text;
  $('message').classList.toggle('error', error);
  $('message').hidden = false;
}
function connection(online) {
  $('status').textContent = online ? 'Mac на связи' : 'Нет связи с Mac';
  $('status').classList.toggle('online', online);
}
function remember(value) {
  try {
    if (value.startsWith('tg.')) {
      sessionStorage.setItem('mac-remote-guest', value);
      return;
    }
    sessionStorage.removeItem('mac-remote-guest');
    sessionStorage.removeItem('mac-remote-token');
    if (value) localStorage.setItem('mac-remote-token', value);
    else localStorage.removeItem('mac-remote-token');
  } catch { /* Without browser storage the current tab still works. */ }
}
function clearScreenshot() {
  if (screenshotUrl) URL.revokeObjectURL(screenshotUrl);
  screenshotUrl = '';
  $('screenshot-preview').hidden = true;
  $('screenshot-image').removeAttribute('src');
  $('screenshot-download').removeAttribute('href');
}
function logout() {
  stopLive();
  if (token.startsWith('tg.')) {
    try { sessionStorage.removeItem('mac-remote-guest'); } catch { }
  } else remember('');
  token = ''; loggedIn = false; clearScreenshot();
  pendingAction = null;
  for (const dialog of ['catalog', 'project-dialog', 'confirm-dialog']) if ($(dialog).open) $(dialog).close();
  $('battery').hidden = $('retry').hidden = true;
  $('alerts-panel').open = false;
  $('dashboard').hidden = true; $('login').hidden = false;
  $('status').textContent = 'Не подключён'; $('status').classList.remove('online');
  $('actions').replaceChildren(); $('code').value = ''; $('message').hidden = true;
  $('file').value = ''; history.length = 0; renderHistory();
  $('clipboard-text').value = ''; updateClipboard(); renderKeepAwake(false);
}
async function api(path, options = {}) {
  const controller = new AbortController();
  const action = path.startsWith('/api/actions/') || path === '/api/screenshot';
  const timeout = setTimeout(() => controller.abort(), action ? actionTimeoutMs : path === '/api/upload' ? 180000 : 10000);
  const usedToken = token;
  try {
    const response = await fetch(path, {
      ...options, headers: { ...options.headers, ...(usedToken && path !== '/api/invite' && path !== '/api/pair' ? { Authorization: `Bearer ${usedToken}` } : {}) },
      signal: controller.signal, cache: 'no-store'
    });
    if (response.status === 401) {
      if (usedToken === token) logout();
      throw new Error(usedToken.startsWith('tg.') ? 'Доступ завершён. Открой новую ссылку из Telegram.'
        : 'Подключение сброшено. Введи новый код со страницы Mac.');
    }
    if (!response.ok) {
      const error = await response.json();
      throw new Error(error.error || `Ошибка ${response.status}`);
    }
    const data = response.headers.get('Content-Type')?.startsWith('image/') ? await response.blob() : await response.json();
    if (usedToken !== token) throw new Error('Подключение изменилось.');
    connection(true);
    return data;
  } catch (error) {
    if (error instanceof TypeError || error.name === 'AbortError') {
      connection(false);
      throw new Error('Mac не ответил. Проверь Wi-Fi и сервер. После команды сна разбуди Mac вручную. Перед повтором действия проверь его результат.');
    }
    throw error;
  } finally { clearTimeout(timeout); }
}
function renderHistory() {
  $('history').replaceChildren();
  if (!history.length) {
    const li = document.createElement('li'); li.className = 'empty';
    li.textContent = 'Здесь появятся твои действия.'; $('history').append(li);
  }
  for (const entry of history) {
    const li = document.createElement('li'); const time = document.createElement('time');
    time.dateTime = entry.time.toISOString();
    time.textContent = entry.time.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' });
    li.append(time, document.createTextNode(entry.text)); $('history').append(li);
  }
}
function record(text) { history.unshift({ text, time: new Date() }); history.splice(5); renderHistory(); }
function setBusy(value) {
  actionBusy = value;
  updateButtons();
}
function updateDisconnect() { $('disconnect').disabled = actionBusy || uploadBusy || clipboardBusy || awakeBusy; }
function renderKeepAwake(value) {
  keepAwake = Boolean(value);
  $('awake-toggle').setAttribute('aria-checked', String(keepAwake));
  $('awake-toggle').classList.toggle('active', keepAwake);
  $('awake-state').textContent = keepAwake ? 'Автоматический сон отключён.' : 'Сон по обычным настройкам Mac.';
}
function renderBattery(battery) {
  $('computer-battery').textContent = battery?.available ? battery.percent + '%' : '—';
  $('battery').hidden = !battery?.available;
  if (battery?.available) {
    $('charge').textContent = $('computer-battery').textContent;
    $('level').value = battery.percent;
    $('battery').setAttribute('aria-label', 'Заряд Mac ' + battery.percent + '%. Открыть состояние');
  }
  if (!battery?.available) { $('computer-power').textContent = battery?.message || 'Нет данных'; return; }
  const states = { charging: 'Заряжается', discharging: 'Разряжается', charged: 'Заряжен', 'not-charging': 'Не заряжается' };
  const source = battery.pluggedIn === true ? 'От сети' : battery.pluggedIn === false ? 'От батареи' : 'Источник неизвестен';
  $('computer-power').textContent = source + (states[battery.state] ? ' · ' + states[battery.state] : '');
}
const tabs = ['home', 'share', 'mac', 'more'];
const modes = ['file', 'clipboard', 'screenshot'];
const soundKeys = ['volume-down', 'volume-mute', 'volume-up'];
const pinKey = 'mac-remote-pins';
const localActions = [...modes, 'live'];
const labels = {
  workspace: 'Приложения', project: 'Проект', lock: 'Блокировка', 'display-off': 'Погасить экран',
  sleep: 'Усыпить Mac', uploads: 'Загрузки', file: 'Отправить файл', clipboard: 'Буфер обмена', screenshot: 'Скриншот', live: 'Прямой эфир'
};
let available = new Map();
let pins = [];
let draft = [];
let editing = false;

function switchTab(tab) {
  if (tab !== 'share') stopLive();
  for (const id of tabs) {
    $(id).hidden = id !== tab;
    if (id === tab) $('tab-' + id).setAttribute('aria-current', 'page');
    else $('tab-' + id).removeAttribute('aria-current');
  }
  window.scrollTo(0, 0);
}
function exchangeMode(mode) {
  if (mode !== 'screenshot') stopLive();
  for (const id of modes) {
    $(id + '-panel').hidden = id !== mode;
    $('mode-' + id).setAttribute('aria-pressed', String(id === mode));
  }
}
function icon(name) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  const use = document.createElementNS(svg.namespaceURI, 'use');
  use.setAttribute('href', '#i-' + name);
  svg.setAttribute('aria-hidden', 'true');
  svg.append(use);
  return svg;
}
function defaultPins() {
  const order = ['workspace', available.get('project')?.enabled ? 'project' : 'sleep',
    'lock', 'display-off', 'screenshot', 'file'];
  return order.filter(id => localActions.includes(id) || available.has(id));
}
function readPins() {
  try {
    const saved = JSON.parse(localStorage.getItem(pinKey));
    if (Array.isArray(saved)) {
      const valid = [...new Set(saved)].filter(id => typeof id === 'string' && Object.hasOwn(labels, id)
        && (localActions.includes(id) || available.has(id)));
      if (valid.length) return valid.slice(0, 6);
    }
  } catch { /* The default layout also works in private browsing. */ }
  return defaultPins();
}
function renderPins() {
  $('actions').replaceChildren();
  for (const id of pins) {
    const button = document.createElement('button');
    button.className = 'tile';
    button.dataset.id = id;
    button.append(icon(id), document.createTextNode(labels[id]));
    button.addEventListener('click', () => activate(id));
    $('actions').append(button);
  }
  updateButtons();
}
function openProject() {
  $('project-dialog').showModal();
}
function activate(id) {
  if (!loggedIn) return;
  if (id === 'project') return openProject();
  if (localActions.includes(id)) {
    switchTab('share');
    exchangeMode(id === 'live' ? 'screenshot' : id);
    if (id === 'live') return startLive();
    if (id === 'screenshot') return capture();
    return;
  }
  return requestAction(available.get(id));
}
function renderChoices() {
  $('choices').replaceChildren();
  $('editor-hint').textContent = 'Выбрано ' + draft.length + ' из 6. Нажми, чтобы убрать или добавить в конец.';
  $('save').disabled = !draft.length;
  for (const id of Object.keys(labels)) {
    if (!localActions.includes(id) && !available.has(id)) continue;
    const button = document.createElement('button');
    button.append(icon(id), document.createTextNode(labels[id]));
    button.dataset.id = id;
    if (editing) {
      const index = draft.indexOf(id);
      const order = document.createElement('strong');
      order.textContent = index < 0 ? '+' : String(index + 1);
      button.append(order);
      button.setAttribute('aria-pressed', String(index >= 0));
      button.disabled = index < 0 && draft.length >= 6;
      button.addEventListener('click', () => {
        if (index >= 0) draft.splice(index, 1);
        else if (draft.length < 6) draft.push(id);
        const y = $('catalog').scrollTop;
        renderChoices();
        $('catalog').scrollTop = y;
      });
    } else {
      button.addEventListener('click', () => {
        $('catalog').close();
        return activate(id);
      });
    }
    $('choices').append(button);
  }
  updateButtons();
}
function openCatalog(edit) {
  editing = edit;
  draft = pins.slice();
  $('catalog-title').textContent = edit ? 'Быстрые действия' : 'Все действия';
  $('editor-hint').hidden = $('editor-controls').hidden = !edit;
  renderChoices();
  $('catalog').showModal();
  $('catalog').scrollTop = 0;
}
function renderActions(actions) {
  available = new Map(actions.map(action => [action.id, action]));
  $('sound').hidden = !soundKeys.every(key => available.get(key)?.enabled);
  $('project-actions').replaceChildren();
  for (const [id, glyph] of [['project','play'], ['project-stop','stop'], ['project-restart','refresh']]) {
    const action = available.get(id);
    if (!action) continue;
    const button = document.createElement('button');
    button.dataset.id = id;
    button.append(icon(glyph), document.createTextNode(action.title));
    button.addEventListener('click', () => {
      $('project-dialog').close();
      return requestAction(action);
    });
    $('project-actions').append(button);
  }
  pins = readPins();
  renderPins();
}
function updateButtons() {
  const busy = actionBusy || awakeBusy;
  for (const group of ['actions','choices','project-actions']) {
    if (group === 'choices' && editing) continue;
    for (const button of $(group).querySelectorAll('button')) {
      const id = button.dataset.id;
      if (id === 'project' && group !== 'project-actions') continue;
      button.disabled = localActions.includes(id) ? (id === 'screenshot' || id === 'live') && busy : busy || !available.get(id)?.enabled;
    }
  }
  for (const id of soundKeys) $(id).disabled = busy || !available.get(id)?.enabled;
  $('show-uploads').disabled = busy || !available.get('uploads')?.enabled;
  $('screenshot-button').disabled = busy || !!liveView;
  $('live-toggle').disabled = busy && !liveView;
  $('awake-toggle').disabled = busy;
  updateDisconnect();
}
const confirmations = {
  sleep: 'Связь с пультом может пропасть. Разбудить Mac нужно будет вручную.',
  lock: 'Для возвращения к работе понадобится пароль или Touch ID.',
  'project-stop': 'Запустится команда остановки проекта.',
  'project-restart': 'Сначала выполнится команда остановки, затем команда запуска.'
};
function requestAction(action) {
  if (!loggedIn || actionBusy || awakeBusy || !action?.enabled) return;
  if (!confirmations[action.id]) return runAction(action);
  pendingAction = action;
  $('confirm-title').textContent = action.title + '?';
  $('confirm-description').textContent = confirmations[action.id];
  $('confirm-dialog').showModal();
}
for (const tab of tabs) $('tab-' + tab).addEventListener('click', () => switchTab(tab));
for (const mode of modes) $('mode-' + mode).addEventListener('click', () => exchangeMode(mode));
for (const id of soundKeys) $(id).addEventListener('click', () => activate(id));
$('show-uploads').addEventListener('click', () => activate('uploads'));
$('battery').addEventListener('click', () => switchTab('mac'));
$('open-project').addEventListener('click', openProject);
$('close-project').addEventListener('click', () => $('project-dialog').close());
$('all').addEventListener('click', () => openCatalog(false));
$('customize').addEventListener('click', () => openCatalog(true));
$('close-catalog').addEventListener('click', () => $('catalog').close());
$('reset').addEventListener('click', () => { draft = defaultPins(); renderChoices(); });
$('save').addEventListener('click', () => {
  if (!draft.length) return;
  pins = draft.slice();
  renderPins();
  $('catalog').close();
  try { localStorage.setItem(pinKey, JSON.stringify(pins)); message('Пульт настроен'); }
  catch { message('Раскладка изменена только до перезагрузки страницы.', true); }
});
$('message').addEventListener('click', () => { $('message').hidden = true; });
$('refresh').addEventListener('click', () => poll(true));
$('retry').addEventListener('click', login);
async function runAction(action) {
  if (actionBusy || awakeBusy || !loggedIn || !available.get(action.id)?.enabled) return;
  setBusy(true); message('Выполняется: ' + action.title + '…');
  if (action.id === 'sleep') awakeRevision++;
  try {
    const result = await api('/api/actions/' + action.id, { method: 'POST' });
    if (typeof result.keepAwake === 'boolean') renderKeepAwake(result.keepAwake);
    message(action.id === 'sleep' ? 'Команда сна выполнена. Для продолжения разбуди Mac вручную.' : action.title + ': выполнено');
    record(action.title + ' — выполнено');
    if (action.id.startsWith('project')) await poll();
  } catch (error) { message(error.message, true); record(action.title + ' — нет подтверждения'); }
  finally { setBusy(false); }
}
function gib(bytes) { return Number.isFinite(bytes) ? (bytes / 1024 ** 3).toFixed(1) + ' ГБ' : '—'; }
function renderProject(project) {
  const labels = { running: 'Отвечает', unavailable: 'Не отвечает', disabled: 'Не настроен', unchecked: 'Не проверяется' };
  $('project-status').textContent = labels[project?.state] || 'Не проверяется';
  $('project-status').classList.toggle('online', project?.state === 'running');
  $('project-mini').textContent = $('project-status').textContent;
  let info = project?.message || '';
  if (!available.get('project')?.enabled) info = 'На Mac открой Mac Remote → Настройки → Проект и укажи команду запуска.';
  else if (!available.get('project-stop')?.enabled) info += ' Для остановки и перезапуска укажи команду остановки в настройках Mac Remote.';
  $('project-message').textContent = info;
}
function renderAlerts(alerts = []) {
  $('alert-summary').textContent = 'Предупреждения · ' + alerts.length;
  $('alerts-list').replaceChildren();
  $('alerts-panel').hidden = alerts.length === 0;
  for (const alert of alerts) {
    const item = document.createElement('li'); item.textContent = alert.message; $('alerts-list').append(item);
  }
}
function renderComputer(info) {
  if (!info) return;
  $('updated').textContent = 'Обновлено в ' + new Date().toLocaleTimeString('ru-RU');
  $('computer-system').textContent = info.system;
  $('computer-cpu').textContent = info.cpuPercent == null ? '—' : info.cpuPercent + '%';
  $('computer-memory').textContent = gib(info.memoryUsedBytes) + ' / ' + gib(info.memoryTotalBytes);
  $('computer-disk').textContent = gib(info.diskFreeBytes);
  const minutes = Math.floor(info.serverUptimeSeconds / 60);
  $('computer-uptime').textContent = minutes < 60 ? minutes + ' мин' : Math.floor(minutes / 60) + ' ч ' + minutes % 60 + ' мин';
}
async function loadControls(status) {
  const actions = await api('/api/actions');
  instanceId = status.instanceId;
  maxBytes = status.maxUploadBytes;
  actionTimeoutMs = status.actionTimeoutMs;
  $('upload-limit').textContent = `До ${Math.floor(maxBytes / 1024 / 1024)} МБ. Папка сохранения задана на Mac.`;
  renderActions(actions);
  updateFile();
}
async function login() {
  $('retry').disabled = $('connect').disabled = true;
  try {
    const status = await api('/api/status');
    await loadControls(status);
    loggedIn = true; remember(token);
    $('retry').hidden = true;
    switchTab('home'); exchangeMode('file');
    $('code').value = ''; $('login').hidden = true; $('dashboard').hidden = false; $('message').hidden = true;
    renderComputer(status.computer); renderBattery(status.battery);
    renderKeepAwake(status.keepAwake); updateClipboard();
    renderProject(status.project); renderAlerts(status.alerts);
  } catch (error) { $('retry').hidden = !token; message(error.message, true); }
  finally { $('retry').disabled = $('connect').disabled = false; }
}
async function connect(code, invite = false) {
  $('retry').disabled = $('connect').disabled = true;
  try {
    const result = await api(invite ? '/api/invite' : '/api/pair', { method: 'POST', headers: { 'Content-Type': 'text/plain' }, body: code });
    token = result.token; remember(token); await login();
  } catch (error) { message(error.message, true); }
  finally { $('retry').disabled = $('connect').disabled = false; }
}
function updateFile() {
  const file = $('file').files[0];
  $('file-label').textContent = file ? file.name : 'Выбрать файл';
  $('upload-button').disabled = uploadBusy || !file || file.size > maxBytes;
  if (file && file.size > maxBytes) message(`Файл больше ${Math.floor(maxBytes / 1024 / 1024)} МБ. Выбери другой.`, true);
}
function updateClipboard() {
  const text = $('clipboard-text').value;
  const bytes = new TextEncoder().encode(text).length;
  $('text-size').textContent = bytes > 65536 ? 'Больше 64 КБ' : Math.ceil(bytes / 1024) + ' / 64 КБ';
  $('text-size').classList.toggle('error', bytes > 65536);
  $('clipboard-text').disabled = clipboardBusy;
  $('clipboard-send').disabled = clipboardBusy || !text || bytes > 65536;
  $('clipboard-get').disabled = clipboardBusy;
  $('clipboard-copy').disabled = clipboardBusy || !text;
  $('clipboard-clear').disabled = clipboardBusy || !text;
}
async function exchangeClipboard(send) {
  if (clipboardBusy || !loggedIn) return;
  const text = $('clipboard-text').value;
  if (send && new TextEncoder().encode(text).length > 65536) { message('Текст превышает 64 КБ', true); return; }
  const requestedToken = token;
  clipboardBusy = true; updateClipboard(); updateDisconnect();
  try {
    const result = await api('/api/clipboard', send
      ? { method: 'POST', headers: { 'Content-Type': 'text/plain; charset=utf-8' }, body: text }
      : { method: 'GET' });
    if (!loggedIn || token !== requestedToken) return;
    if (!send) $('clipboard-text').value = result.text;
    message(send ? 'Текст в буфере Mac' : result.text ? 'Текст получен с Mac' : 'В буфере Mac нет текста');
    record(send ? 'Текст отправлен в буфер Mac' : 'Текст получен с Mac');
  } catch (error) { message(error.message, true); }
  finally { clipboardBusy = false; updateClipboard(); updateDisconnect(); }
}
function updateQr() {
  const address = $('mac-address').value;
  $('mac-address').disabled = !address;
  if (!address) { $('pairing-qr').hidden = true; $('phone-address').textContent = ''; return; }
  $('pairing-qr').hidden = false;
  $('pairing-qr').src = '/api/pairing/qr?address=' + encodeURIComponent(address);
  $('phone-address').textContent = 'http://' + address;
}
async function refreshPairing(renew = false) {
  const data = await api(renew ? '/api/pairing/new' : '/api/pairing', renew ? { method: 'POST' } : {});
  $('shell').classList.add('paired');
  $('pairing-panel').hidden = false;
  $('pairing-code').textContent = data.code.slice(0, 3) + ' ' + data.code.slice(3);
  $('pairing-expires').textContent = 'До ' + new Date(data.expiresAt).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' });
  if (data.code !== pairingCode || !data.addresses.includes(qrAddress)) {
    const previous = $('mac-address').value;
    $('mac-address').replaceChildren();
    for (const address of data.addresses) {
      const option = document.createElement('option'); option.value = address; option.textContent = address;
      $('mac-address').append(option);
    }
    if (data.addresses.includes(previous)) $('mac-address').value = previous;
    qrAddress = $('mac-address').value; pairingCode = data.code; updateQr();
  }
  $('pairing-network-hint').hidden = data.addresses.length > 0;
  return data;
}
$('login-form').addEventListener('submit', event => { event.preventDefault(); connect($('code').value.trim()); });
$('disconnect').addEventListener('click', logout);
$('awake-toggle').addEventListener('click', async () => {
  if (actionBusy || awakeBusy || !loggedIn) return;
  awakeRevision++;
  awakeBusy = true; updateButtons();
  try {
    const result = await api('/api/awake', { method: 'POST', headers: { 'Content-Type': 'text/plain' }, body: keepAwake ? 'off' : 'on' });
    renderKeepAwake(result.keepAwake);
    message(keepAwake ? 'Режим «Не засыпать» включён' : 'Режим «Не засыпать» выключен');
    record(keepAwake ? 'Запрет автоматического сна включён' : 'Запрет автоматического сна выключен');
  } catch (error) { message(error.message, true); }
  finally { awakeBusy = false; updateButtons(); }
});
$('clipboard-text').addEventListener('input', updateClipboard);
$('clipboard-get').addEventListener('click', () => exchangeClipboard(false));
$('clipboard-send').addEventListener('click', () => exchangeClipboard(true));
$('clipboard-clear').addEventListener('click', () => { $('clipboard-text').value = ''; updateClipboard(); });
$('clipboard-copy').addEventListener('click', async () => {
  const text = $('clipboard-text').value;
  if (!text) return;
  try {
    if (globalThis.navigator?.clipboard?.writeText) {
      await navigator.clipboard.writeText(text); message('Текст скопирован'); return;
    }
  } catch { /* Local HTTP may not permit the Clipboard API. Select text instead. */ }
  $('clipboard-text').focus(); $('clipboard-text').select();
  message('Текст выделен. Выбери «Скопировать» в меню телефона.');
});
$('file').addEventListener('change', updateFile);
$('cancel-action').addEventListener('click', () => { pendingAction = null; $('confirm-dialog').close(); });
$('confirm-dialog').addEventListener('cancel', () => { pendingAction = null; });
$('confirm-action').addEventListener('click', async () => {
  $('confirm-dialog').close();
  const action = pendingAction; pendingAction = null;
  if (action) await runAction(action);
});
$('mac-address').addEventListener('change', () => { qrAddress = $('mac-address').value; updateQr(); });
$('renew-code').addEventListener('click', async () => {
  $('renew-code').disabled = true;
  try { await refreshPairing(true); } catch (error) { message(error.message, true); }
  finally { $('renew-code').disabled = false; }
});
function expandLive(expanded) {
  $('live-box').classList.toggle('expanded', expanded);
  $('live-expand').setAttribute('aria-pressed', String(expanded));
  $('live-expand').textContent = expanded ? 'Свернуть' : 'Развернуть';
}
function releaseLive(view) {
  fetch('/api/live/stop', { method: 'POST', keepalive: true,
    headers: { Authorization: 'Bearer ' + view.token, 'X-Live-Id': view.id }
  }).catch(() => {}); // The Mac also stops capture when requests cease.
}
function stopLive(reason = 'Эфир завершён.') {
  const view = liveView;
  if (!view) return;
  liveView = null;
  view.controller.abort();
  if (view.id) releaseLive(view);
  expandLive(false);
  $('live-image').width = 0;
  $('live-image').hidden = $('live-expand').hidden = $('live-badge').hidden = true;
  $('live-quality').hidden = $('screenshot-button').hidden = false;
  $('live-toggle').classList.remove('running');
  $('live-toggle').textContent = 'Начать эфир';
  $('live-status').textContent = reason;
  updateButtons();
}
async function nextFrame(view) {
  const timer = setTimeout(() => view.controller.abort(), 5000);
  try {
    const response = await fetch('/api/live/frame', {
      method: 'POST', cache: 'no-store', signal: view.controller.signal,
      headers: { Authorization: 'Bearer ' + view.token, 'X-Live-Id': view.id, 'X-Live-After': String(view.after) }
    });
    if (liveView !== view || response.status === 204) return;
    if (response.status === 401) {
      logout();
      message('Доступ завершён. Подключись к Mac заново.', true);
      return;
    }
    if (!response.ok) throw new Error((await response.json()).error || 'Эфир прерван.');
    view.after = Number(response.headers.get('X-Live-Sequence'));
    const image = await createImageBitmap(await response.blob());
    try {
      if (liveView !== view) return;
      const canvas = $('live-image');
      if (canvas.hidden || canvas.width !== image.width || canvas.height !== image.height) {
        canvas.width = image.width;
        canvas.height = image.height;
        canvas.hidden = $('live-expand').hidden = $('live-badge').hidden = false;
        $('live-status').textContent = 'Основной экран · ' + image.width + ' × ' + image.height;
      }
      canvas.getContext('2d', { alpha: false }).drawImage(image, 0, 0);
    } finally { image.close(); }
  } finally { clearTimeout(timer); }
}
async function startLive() {
  if (!loggedIn || liveView || document.hidden || actionBusy || awakeBusy) return;
  const view = { token, controller: new AbortController(), after: 0 };
  liveView = view;
  clearScreenshot();
  $('live-quality').hidden = $('screenshot-button').hidden = true;
  $('live-toggle').classList.add('running');
  $('live-toggle').textContent = 'Остановить';
  $('live-status').textContent = token.startsWith('tg.') ? 'Подтверди показ на Mac…' : 'Подключаемся… Проверь разрешение на Mac.';
  try {
    const result = await api('/api/live/start', { method: 'POST', body: $('live-quality').value });
    view.id = result.id;
    if (liveView !== view) return releaseLive(view);
    while (liveView === view) await nextFrame(view);
  } catch (error) {
    if (liveView === view) stopLive(error.name === 'AbortError' || error instanceof TypeError
      ? 'Потеряна связь. Проверь Wi-Fi и начни эфир снова.' : error.message);
  }
}
$('live-toggle').addEventListener('click', () => liveView ? stopLive() : startLive());
$('live-expand').addEventListener('click', () => expandLive($('live-expand').getAttribute('aria-pressed') !== 'true'));
window.addEventListener?.('pagehide', () => stopLive());
document.addEventListener('visibilitychange', () => { if (document.hidden) stopLive(); });
$('screenshot-button').addEventListener('click', capture);
async function capture() {
  if (liveView || !loggedIn || actionBusy || awakeBusy) return;
  setBusy(true); message('Делаем скриншот…');
  try {
    const image = await api('/api/screenshot', { method: 'POST' });
    clearScreenshot(); screenshotUrl = URL.createObjectURL(image);
    $('screenshot-image').src = screenshotUrl; $('screenshot-download').href = screenshotUrl;
    $('screenshot-preview').hidden = false; message('Скриншот готов'); record('Скриншот — получен');
  } catch (error) { message(error.message, true); }
  finally { setBusy(false); }
}
$('clear-screenshot').addEventListener('click', clearScreenshot);
$('upload-form').addEventListener('submit', async event => {
  event.preventDefault(); const file = $('file').files[0];
  if (!file || uploadBusy || file.size > maxBytes) return;
  uploadBusy = true; updateFile(); updateDisconnect(); message('Передаём файл на Mac…');
  try {
    const result = await api('/api/upload', { method: 'POST', headers: { 'Content-Type': 'application/octet-stream', 'X-File-Name': encodeURIComponent(file.name) }, body: file });
    message('Сохранено: ' + result.filename); record('Передан файл: ' + file.name); $('file').value = '';
  } catch (error) { message(error.message, true); }
  finally { uploadBusy = false; updateFile(); updateDisconnect(); }
});
async function poll(manual = false) {
  if (document.hidden || polling) return;
  polling = true;
  $('refresh').disabled = true;
  try {
    if (loggedIn) {
      const observedAwakeRevision = awakeRevision;
      const status = await api('/api/status');
      if (instanceId !== status.instanceId) {
        pendingAction = null;
        if ($('confirm-dialog').open) $('confirm-dialog').close();
        await loadControls(status);
      }
      renderComputer(status.computer); renderBattery(status.battery);
      renderProject(status.project); renderAlerts(status.alerts);
      if (!awakeBusy && observedAwakeRevision === awakeRevision) renderKeepAwake(status.keepAwake);
    }
    if (onMac) await refreshPairing();
  } catch (error) {
    if (manual === true) message(error.message, true);
  } finally { polling = false; $('refresh').disabled = false; }
}
async function start() {
  // The fragment is read locally and removed before any network request.
  const fragment = new URLSearchParams(location.hash.slice(1));
  const code = fragment.get('code');
  const invite = fragment.get('invite');
  if (location.hash) window.history.replaceState(null, '', location.pathname);
  if (onMac) {
    $('disconnect').hidden = true;
    try { token = (await refreshPairing()).token; await login(); }
    catch (error) { message(error.message, true); }
  } else {
    if (invite) {
      if (!/^[A-Za-z0-9_-]{43}$/.test(invite)) return message('Некорректная ссылка Telegram.', true);
      await connect(invite, true);
      if (!loggedIn && token && token.startsWith('tg.')) await login();
      return;
    }
    if (token) await login();
    if (!loggedIn && code && /^\d{6}$/.test(code)) await connect(code);
  }
}
setInterval(poll, 15000);
document.addEventListener('visibilitychange', poll);
start();
