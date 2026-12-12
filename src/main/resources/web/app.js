'use strict';
const $ = id => document.getElementById(id);
const onMac = ['127.0.0.1', 'localhost'].includes(location.hostname);
let token = '';
try { token = localStorage.getItem('mac-remote-token') || sessionStorage.getItem('mac-remote-token') || ''; } catch { }
let maxBytes = 25 * 1024 * 1024;
let actionTimeoutMs = 130000;
let loggedIn = false;
let actionBusy = false;
let uploadBusy = false;
let polling = false;
let screenshotUrl = '';
let pendingAction = null;
let pairingCode = '';
let qrAddress = '';
const history = [];

function message(text, error = false) {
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
  token = ''; loggedIn = false; remember(''); clearScreenshot();
  $('dashboard').hidden = true; $('login').hidden = false;
  $('status').textContent = 'Не подключён'; $('status').classList.remove('online');
  $('actions').replaceChildren(); $('code').value = ''; $('message').hidden = true;
  $('file').value = ''; history.length = 0; renderHistory();
}
async function api(path, options = {}) {
  const controller = new AbortController();
  const action = path.startsWith('/api/actions/') || path === '/api/screenshot';
  const timeout = setTimeout(() => controller.abort(), action ? actionTimeoutMs : path === '/api/upload' ? 180000 : 10000);
  const usedToken = token;
  try {
    const response = await fetch(path, {
      ...options, headers: { ...options.headers, ...(usedToken ? { Authorization: `Bearer ${usedToken}` } : {}) },
      signal: controller.signal, cache: 'no-store'
    });
    if (response.status === 401) {
      if (usedToken === token) logout();
      throw new Error('Подключение сброшено. Введи новый код со страницы Mac.');
    }
    if (!response.ok) {
      const error = await response.json();
      throw new Error(error.error || `Ошибка ${response.status}`);
    }
    connection(true);
    return response.headers.get('Content-Type')?.startsWith('image/') ? await response.blob() : await response.json();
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
  for (const button of $('actions').querySelectorAll('button')) button.disabled = value || button.dataset.enabled !== 'true';
  $('screenshot-button').disabled = value;
  $('disconnect').disabled = value || uploadBusy;
}
function renderActions(actions) {
  $('actions').replaceChildren();
  const icons = { workspace: '⌘', project: '↗', lock: '◈', sleep: '◒', 'display-off': '▱', uploads: '↓' };
  for (const action of actions) {
    const button = document.createElement('button'); button.type = 'button'; button.className = 'action';
    button.dataset.enabled = String(action.enabled); button.disabled = !action.enabled;
    const icon = document.createElement('span'); icon.className = 'action-icon';
    icon.textContent = icons[action.id] || '↗'; icon.setAttribute('aria-hidden', 'true');
    const copy = document.createElement('span');
    for (const [className, text] of [['action-title', action.title], ['action-description', action.description]]) {
      const span = document.createElement('span'); span.className = className; span.textContent = text; copy.append(span);
    }
    button.append(icon, copy);
    button.addEventListener('click', () => {
      if (actionBusy) return;
      if (action.id === 'sleep' || action.id === 'lock') {
        pendingAction = action;
        $('confirm-title').textContent = action.title + '?';
        $('confirm-description').textContent = action.id === 'sleep'
          ? 'Связь с пультом может пропасть. Разбудить Mac нужно будет вручную.'
          : 'Для возвращения к работе понадобится пароль или Touch ID.';
        $('confirm-dialog').showModal();
      } else runAction(action);
    });
    $('actions').append(button);
  }
}
async function runAction(action) {
  if (actionBusy || !loggedIn) return;
  setBusy(true); message('Выполняется: ' + action.title + '…');
  try {
    await api('/api/actions/' + action.id, { method: 'POST' });
    message(action.id === 'sleep' ? 'Команда сна выполнена. Для продолжения разбуди Mac вручную.' : action.title + ': выполнено');
    record(action.title + ' — выполнено');
  } catch (error) { message(error.message, true); record(action.title + ' — нет подтверждения'); }
  finally { setBusy(false); }
}
function gib(bytes) { return Number.isFinite(bytes) ? (bytes / 1024 ** 3).toFixed(1) + ' ГБ' : '—'; }
function renderComputer(info) {
  if (!info) return;
  $('computer-system').textContent = info.system;
  $('computer-cpu').textContent = info.cpuPercent == null ? '—' : info.cpuPercent + '%';
  $('computer-memory').textContent = gib(info.memoryUsedBytes) + ' / ' + gib(info.memoryTotalBytes);
  $('computer-disk').textContent = gib(info.diskFreeBytes);
  const minutes = Math.floor(info.serverUptimeSeconds / 60);
  $('computer-uptime').textContent = minutes < 60 ? minutes + ' мин' : Math.floor(minutes / 60) + ' ч ' + minutes % 60 + ' мин';
}
async function login() {
  $('connect').disabled = true;
  try {
    const status = await api('/api/status');
    const actions = await api('/api/actions');
    maxBytes = status.maxUploadBytes; actionTimeoutMs = status.actionTimeoutMs;
    loggedIn = true; remember(token);
    $('code').value = ''; $('login').hidden = true; $('dashboard').hidden = false; $('message').hidden = true;
    $('upload-limit').textContent = `До ${Math.floor(maxBytes / 1024 / 1024)} МБ. Папка сохранения задана на Mac.`;
    renderActions(actions); renderComputer(status.computer); updateFile();
  } catch (error) { message(error.message, true); }
  finally { $('connect').disabled = false; }
}
async function connect(code) {
  $('connect').disabled = true;
  try {
    const result = await api('/api/pair', { method: 'POST', headers: { 'Content-Type': 'text/plain' }, body: code });
    token = result.token; remember(token); await login();
  } catch (error) { message(error.message, true); }
  finally { $('connect').disabled = false; }
}
function updateFile() {
  const file = $('file').files[0];
  $('file-label').textContent = file ? file.name : 'Выбрать файл';
  $('upload-button').disabled = uploadBusy || !file || file.size > maxBytes;
  if (file && file.size > maxBytes) message(`Файл больше ${Math.floor(maxBytes / 1024 / 1024)} МБ. Выбери другой.`, true);
}
function updateQr() {
  const address = $('mac-address').value;
  if (!address) { $('pairing-qr').hidden = true; return; }
  $('pairing-qr').hidden = false;
  $('pairing-qr').src = '/api/pairing/qr?address=' + encodeURIComponent(address);
  $('phone-address').textContent = 'http://' + address;
}
async function refreshPairing(renew = false) {
  const data = await api(renew ? '/api/pairing/new' : '/api/pairing', renew ? { method: 'POST' } : {});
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
$('file').addEventListener('change', updateFile);
$('cancel-action').addEventListener('click', () => $('confirm-dialog').close());
$('confirm-action').addEventListener('click', async () => {
  $('confirm-dialog').close();
  if (pendingAction) await runAction(pendingAction);
});
$('mac-address').addEventListener('change', () => { qrAddress = $('mac-address').value; updateQr(); });
$('renew-code').addEventListener('click', async () => {
  $('renew-code').disabled = true;
  try { await refreshPairing(true); } catch (error) { message(error.message, true); }
  finally { $('renew-code').disabled = false; }
});
$('screenshot-button').addEventListener('click', async () => {
  if (actionBusy) return;
  setBusy(true); message('Делаем скриншот…');
  try {
    const image = await api('/api/screenshot', { method: 'POST' });
    clearScreenshot(); screenshotUrl = URL.createObjectURL(image);
    $('screenshot-image').src = screenshotUrl; $('screenshot-download').href = screenshotUrl;
    $('screenshot-preview').hidden = false; message('Скриншот готов'); record('Скриншот — получен');
  } catch (error) { message(error.message, true); }
  finally { setBusy(false); }
});
$('clear-screenshot').addEventListener('click', clearScreenshot);
$('upload-form').addEventListener('submit', async event => {
  event.preventDefault(); const file = $('file').files[0];
  if (!file || uploadBusy || file.size > maxBytes) return;
  uploadBusy = true; updateFile(); $('disconnect').disabled = true; message('Передаём файл на Mac…');
  try {
    const result = await api('/api/upload', { method: 'POST', headers: { 'Content-Type': 'application/octet-stream', 'X-File-Name': encodeURIComponent(file.name) }, body: file });
    message('Сохранено: ' + result.filename); record('Передан файл: ' + file.name); $('file').value = '';
  } catch (error) { message(error.message, true); }
  finally { uploadBusy = false; updateFile(); $('disconnect').disabled = actionBusy; }
});
async function poll() {
  if (document.hidden || polling) return;
  polling = true;
  try {
    if (loggedIn) renderComputer((await api('/api/status')).computer);
    if (onMac) await refreshPairing();
  } catch { } finally { polling = false; }
}
async function start() {
  // The fragment is read locally and removed before any network request.
  const code = new URLSearchParams(location.hash.slice(1)).get('code');
  if (location.hash) window.history.replaceState(null, '', location.pathname);
  if (onMac) {
    try { token = (await refreshPairing()).token; await login(); }
    catch (error) { message(error.message, true); }
  } else {
    if (token) await login();
    if (!loggedIn && code && /^\d{6}$/.test(code)) await connect(code);
  }
}
setInterval(poll, 15000);
document.addEventListener('visibilitychange', poll);
start();
