'use strict';
const $ = id => document.getElementById(id);
let token = '';
try { token = sessionStorage.getItem('mac-remote-token') || ''; } catch { /* Private mode still works. */ }
let maxBytes = 25 * 1024 * 1024;
let actionTimeoutMs = 130000;
let actionBusy = false;
let uploadBusy = false;
let loggedIn = false;
let polling = false;
let generation = 0;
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
  try { if (value) sessionStorage.setItem('mac-remote-token', value); else sessionStorage.removeItem('mac-remote-token'); } catch { }
}
function logout() {
  generation++;
  token = ''; loggedIn = false; remember('');
  $('dashboard').hidden = true; $('login').hidden = false;
  $('status').textContent = 'Не подключён'; $('status').classList.remove('online');
  $('actions').replaceChildren(); $('token').value = ''; $('message').hidden = true;
  history.length = 0; renderHistory();
}
async function api(path, options = {}) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), options.body ? 180000 : path.startsWith('/api/actions/') ? actionTimeoutMs : 10000);
  try {
    const response = await fetch(path, { ...options, headers: { ...options.headers, Authorization: `Bearer ${token}` }, signal: controller.signal, cache: 'no-store' });
    const data = await response.json();
    if (response.status === 401) { logout(); throw new Error('Ключ не подошёл. Скопируй его из терминала на Mac.'); }
    if (!response.ok) throw new Error(data.error || `Ошибка ${response.status}`);
    connection(true);
    return data;
  } catch (error) {
    if (error instanceof TypeError || error.name === 'AbortError') {
      connection(false);
      throw new Error('Mac не ответил. Проверь Wi-Fi и сервер. Если запускал действие, проверь результат на Mac перед повтором.');
    }
    throw error;
  } finally { clearTimeout(timeout); }
}
function renderHistory() {
  $('history').replaceChildren();
  if (!history.length) { const li = document.createElement('li'); li.className = 'empty'; li.textContent = 'Здесь появятся твои действия.'; $('history').append(li); }
  for (const entry of history) {
    const li = document.createElement('li'); const time = document.createElement('time');
    time.dateTime = entry.time.toISOString(); time.textContent = entry.time.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' });
    li.append(time, document.createTextNode(entry.text)); $('history').append(li);
  }
}
function record(text) { history.unshift({ text, time: new Date() }); history.splice(5); renderHistory(); }
function setActionBusy(value) {
  actionBusy = value;
  for (const button of $('actions').querySelectorAll('button')) button.disabled = value || button.dataset.enabled !== 'true';
  $('disconnect').disabled = actionBusy || uploadBusy;
}
function renderActions(actions) {
  $('actions').replaceChildren();
  const icons = { workspace: '⌘', project: '↗', lock: '◈' };
  for (const action of actions) {
    const button = document.createElement('button'); button.type = 'button'; button.className = 'action';
    button.dataset.enabled = String(action.enabled); button.disabled = !action.enabled;
    const icon = document.createElement('span'); icon.className = 'action-icon'; icon.textContent = icons[action.id] || '↗'; icon.setAttribute('aria-hidden', 'true');
    const arrow = document.createElement('span'); arrow.className = 'action-arrow'; arrow.textContent = '↗'; arrow.setAttribute('aria-hidden', 'true');
    const copy = document.createElement('span');
    for (const [className, text] of [['action-title', action.title], ['action-description', action.description]]) {
      const span = document.createElement('span'); span.className = className; span.textContent = text; copy.append(span);
    }
    button.append(icon, arrow, copy);
    button.addEventListener('click', () => { if (action.id === 'lock') $('lock-dialog').showModal(); else runAction(action); });
    $('actions').append(button);
  }
}
async function runAction(action) {
  if (actionBusy) return;
  setActionBusy(true); message('Выполняется: ' + action.title + '…');
  try { await api('/api/actions/' + action.id, { method: 'POST' }); message(action.title + ': выполнено'); record(action.title + ' — выполнено'); }
  catch (error) { message(error.message, true); record(action.title + ' — ошибка'); }
  finally { setActionBusy(false); }
}
async function login() {
  const current = ++generation;
  $('connect').disabled = true;
  try {
    const status = await api('/api/status');
    const actions = await api('/api/actions');
    if (current !== generation) return;
    maxBytes = status.maxUploadBytes; actionTimeoutMs = status.actionTimeoutMs; loggedIn = true; remember(token);
    $('token').value = ''; $('login').hidden = true; $('dashboard').hidden = false; $('message').hidden = true;
    $('upload-limit').textContent = `До ${Math.floor(maxBytes / 1024 / 1024)} МБ. Папка сохранения задана на Mac.`;
    renderActions(actions); updateFile();
  } catch (error) { message(error.message, true); }
  finally { $('connect').disabled = false; }
}
function updateFile() {
  const file = $('file').files[0];
  $('file-label').textContent = file ? file.name : 'Выбрать файл';
  $('upload-button').disabled = uploadBusy || !file || file.size > maxBytes;
  if (file && file.size > maxBytes) message(`Файл больше ${Math.floor(maxBytes / 1024 / 1024)} МБ. Выбери другой.`, true);
}
$('login-form').addEventListener('submit', event => { event.preventDefault(); token = $('token').value.trim(); if (token) login(); });
$('disconnect').addEventListener('click', logout);
$('file').addEventListener('change', updateFile);
$('cancel-lock').addEventListener('click', () => $('lock-dialog').close());
$('confirm-lock').addEventListener('click', () => { $('lock-dialog').close(); runAction({ id: 'lock', title: 'Заблокировать Mac' }); });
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
  if (!loggedIn || document.hidden || polling) return;
  polling = true;
  try { await api('/api/status'); } catch { } finally { polling = false; }
}
setInterval(poll, 15000);
document.addEventListener('visibilitychange', poll);
if (token) login();
