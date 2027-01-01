'use strict';

const $ = id => document.getElementById(id);
const APPROVAL_POLL_MS = 4000;
const TEXT_PREVIEW_BYTES = 512 * 1024;

let me = null;
let place = null;              // where we are: { mode: 'shared' | 'device', key, canUpload }
let items = [];
let selecting = false;
let selected = new Set();
let approvalTimer = 0;
let loadCount = 0;
let grid = localStorage.getItem('view') === 'grid';

// --- Small helpers ---------------------------------------------------------------------------

function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [name, value] of Object.entries(props)) {
    if (name.startsWith('aria')) node.setAttribute('aria-' + name.slice(4).toLowerCase(), value);
    else if (name in node && name !== 'role') node[name] = value;
    else node.setAttribute(name, value);
  }
  node.append(...children);
  return node;
}

function icon(name, className = 'icon') {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('class', className);
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
  use.setAttribute('href', '#i-' + name);
  svg.append(use);
  return svg;
}

function formatBytes(bytes) {
  if (!(bytes > 0)) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  const i = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
  return Number((bytes / 1024 ** i).toFixed(1)) + ' ' + units[i];
}

const plural = (n, noun) => `${n} ${noun}${n === 1 ? '' : 's'}`;

function toast(text, bad = false) {
  const node = el('div', { className: bad ? 'toast bad' : 'toast', textContent: text });
  $('toasts').replaceChildren(node);
  setTimeout(() => node.remove(), bad ? 8000 : 4000);
}

const KINDS = [
  ['image', /^image\//, /\.(png|jpe?g|gif|webp|svg|bmp)$/i],
  ['video', /^video\//, /\.(mp4|webm|mkv|mov|avi)$/i],
  ['audio', /^audio\//, /\.(mp3|wav|ogg|m4a|aac|flac)$/i],
  ['pdf', /pdf/, /\.pdf$/i],
  ['zip', /zip|compressed|x-tar|x-7z/, /\.(zip|tar|gz|rar|7z)$/i],
  ['text', /^text\/|json|javascript/, /\.(txt|md|log|json|js|html|css|java|py|c|cpp|xml|sh|csv)$/i],
];
const kindOf = f => (KINDS.find(([, mime, name]) => mime.test(f.mime || '') || name.test(f.name)) || ['file'])[0];
const ICONS = { image: 'image', video: 'video', audio: 'audio', zip: 'zip', text: 'text', pdf: 'text', file: 'file' };

// Shared items are addressed by id, device storage by path.
const isDevice = f => f.path !== undefined;
const keyOf = f => (isDevice(f) ? f.path : f.id);
const viewUrl = f => (isDevice(f) ? '/api/admin/fs/view?path=' : '/api/view/') + encodeURIComponent(keyOf(f));
const downloadUrl = f => (isDevice(f) ? '/api/admin/fs/download?path=' : '/api/download/') + encodeURIComponent(keyOf(f));
const canEditHere = () => me.isAdmin && (place.mode === 'device' || place.key !== 'root');

class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function api(path, body) {
  let response;
  try {
    response = await fetch(path, body === undefined ? {} : {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
  } catch {
    throw new ApiError(0, 'Can’t reach the phone. Check that you’re on the same network and sharing is still on.');
  }
  if (response.status === 401) {
    location.href = '/login';
    return new Promise(() => {}); // the page is going away
  }
  if (!response.ok) {
    const text = await response.text();
    let message = text;
    try { message = JSON.parse(text).message || text; } catch { /* plain text */ }
    throw new ApiError(response.status, message);
  }
  return response;
}

/** Asks for confirmation, or for a name when `value` is given. Resolves to the name, true, or null when cancelled. */
function ask({ title, text = '', value, ok, danger = false }) {
  const dialog = $('dialog');
  const wantsName = value !== undefined;
  $('dialogTitle').textContent = title;
  $('dialogText').textContent = text;
  $('dialogText').hidden = !text;
  $('dialogField').hidden = !wantsName;
  $('dialogInput').required = wantsName;
  $('dialogInput').value = value || '';
  $('dialogOk').textContent = ok;
  $('dialogOk').className = danger ? 'btn danger' : 'btn primary';
  dialog.showModal();
  if (wantsName) {
    const dot = value.lastIndexOf('.');
    $('dialogInput').focus();
    $('dialogInput').setSelectionRange(0, dot > 0 ? dot : value.length);
  } else {
    $('dialogCancel').focus();
  }
  return new Promise(resolve => {
    dialog.querySelector('form').onsubmit = event => {
      if (event.submitter.value !== 'ok') resolve(null);
      else resolve(wantsName ? $('dialogInput').value.trim() || null : true);
    };
    // Escape. A late event from an earlier dialog must not answer this one.
    dialog.onclose = () => { if (!dialog.open) resolve(null); };
  });
}
// Enter in the name field would otherwise press the first button, which is Cancel.
$('dialogInput').addEventListener('keydown', event => {
  if (event.key !== 'Enter') return;
  event.preventDefault();
  $('dialogOk').click();
});

// --- States ----------------------------------------------------------------------------------

function showState({ iconName, title, text, action, onAction, waiting = false }) {
  const state = $('state');
  state.className = waiting ? 'state waiting' : 'state';
  state.replaceChildren(icon(iconName), el('h2', { textContent: title }), el('p', { className: 'muted', textContent: text }));
  if (action) state.append(el('button', { className: 'btn', textContent: action, onclick: onAction }));
  state.hidden = false;
  $('items').hidden = true;
}

function showLoading() {
  $('state').hidden = true;
  $('items').hidden = false;
  $('items').className = 'items';
  $('items').setAttribute('aria-busy', 'true');
  $('items').replaceChildren(...Array.from({ length: 4 }, () => el('li', { className: 'item skeleton', ariaHidden: 'true' })));
}

/** Shown until the owner approves. Checks regularly so files appear without a reload. */
function showWaiting() {
  $('toolbar').hidden = true;
  $('search').parentElement.hidden = true;
  $('selection').hidden = true;
  if (me.requestStatus === 'PENDING') {
    showState({ iconName: 'wait', waiting: true, title: 'Waiting for approval', text: 'The phone’s owner has been asked to let you in. Files appear here as soon as they approve.' });
  } else {
    const declined = me.requestStatus === 'DENIED';
    showState({
      iconName: 'wait',
      waiting: true,
      title: declined ? 'You don’t have access' : 'Ask for access',
      text: declined ? 'The owner declined your request or removed your access. You can ask again.' : 'The phone’s owner needs to approve you before you can open files.',
      action: declined ? 'Ask again' : 'Ask for access',
      onAction: async () => {
        try {
          await api('/api/request-access', {});
          await refreshMe();
          showWaiting();
        } catch (error) {
          toast(error.message, true);
        }
      },
    });
  }
  clearTimeout(approvalTimer);
  approvalTimer = setTimeout(checkApproval, APPROVAL_POLL_MS);
}

async function checkApproval() {
  const before = me.requestStatus;
  try { await refreshMe(); } catch { /* keep waiting; the phone may be back shortly */ }
  if (me.isApproved) route();
  else if (me.requestStatus !== before) showWaiting(); // redrawing only on change keeps focus on the button
  else approvalTimer = setTimeout(checkApproval, APPROVAL_POLL_MS);
}

async function refreshMe() {
  me = await (await api('/api/me')).json();
  $('userName').textContent = me.username;
  $('adminTag').hidden = !me.isAdmin;
  $('places').hidden = !me.isAdmin;
}

// --- Browsing --------------------------------------------------------------------------------

async function load(mode, key) {
  const load = ++loadCount;
  place = { mode, key, canUpload: false };
  setSelecting(false);
  $('search').value = '';
  $('toolbar').hidden = false;
  $('search').parentElement.hidden = false;
  $('placeShared').toggleAttribute('aria-current', mode === 'shared');
  $('placeDevice').toggleAttribute('aria-current', mode === 'device');
  updateActions();
  showLoading();
  try {
    const query = mode === 'device' ? '/api/admin/fs/list?path=' + encodeURIComponent(key) : '/api/files' + (key === 'root' ? '' : '?folder=' + encodeURIComponent(key));
    const data = await (await api(query)).json();
    if (load !== loadCount) return; // a newer navigation won
    const byName = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });
    items = data.files.sort((a, b) => b.isFolder - a.isFolder || byName.compare(a.name, b.name));
    place.canUpload = mode === 'device' || Boolean(data.currentFolder.canUpload);
    renderCrumbs(data.breadcrumbs);
    updateActions();
    render();
  } catch (error) {
    if (load !== loadCount) return;
    items = [];
    if (error.status === 403) {
      await refreshMe().catch(() => {});
      if (!me.isApproved) return showWaiting();
    }
    renderCrumbs([mode === 'device' ? { path: '', name: 'Device storage' } : { id: 'root', name: 'Shared files' }]);
    showState({ iconName: 'folder', title: 'Can’t open this folder', text: error.message, action: 'Try again', onAction: reload });
  }
}

const reload = () => load(place.mode, place.key);

function folderHash(folder) {
  return isDevice(folder) ? '#/device/' + encodeURIComponent(folder.path) : '#/folders/' + encodeURIComponent(folder.id);
}

function renderCrumbs(crumbs) {
  $('crumbs').replaceChildren(...crumbs.map((crumb, i) => el('li', {}, i === crumbs.length - 1
    ? el('h1', { textContent: crumb.name })
    : el('a', { href: folderHash(crumb), textContent: crumb.name }))));
}

function updateActions() {
  $('upload').hidden = !place.canUpload;
  $('newFolder').hidden = !canEditHere();
  const toggle = $('viewToggle');
  toggle.replaceChildren(icon(grid ? 'list' : 'grid'));
  toggle.title = grid ? 'Show as list' : 'Show as grid';
  toggle.setAttribute('aria-label', toggle.title);
}

function visibleItems() {
  const term = $('search').value.trim().toLowerCase();
  return term ? items.filter(item => item.name.toLowerCase().includes(term)) : items;
}

function render() {
  const shown = visibleItems();
  $('items').removeAttribute('aria-busy');
  if (!shown.length) {
    if (items.length) showState({ iconName: 'search', title: 'No matches', text: 'Nothing in this folder has that in its name.' });
    else if (place.mode === 'shared' && place.key === 'root') showState({ iconName: 'folder', title: 'Nothing shared with you yet', text: 'When the owner shares a file or folder with you, it appears here.', action: 'Refresh', onAction: reload });
    else showState({ iconName: 'folder', title: 'This folder is empty', text: place.canUpload ? 'Upload files or drop them here.' : 'There’s nothing in here yet.' });
    return;
  }
  $('state').hidden = true;
  $('items').hidden = false;
  $('items').className = grid ? 'items grid' : 'items';
  $('items').replaceChildren(...shown.map(renderItem));
}

function renderItem(item) {
  const kind = item.isFolder ? 'folder' : kindOf(item);
  const key = keyOf(item);
  const visual = el('div', { className: 'item-visual ' + kind });
  if (kind === 'image') {
    const separator = isDevice(item) ? '&' : '?';
    const thumb = el('img', { alt: '', loading: 'lazy', src: viewUrl(item) + separator + 'thumb=1' });
    thumb.addEventListener('error', () => thumb.replaceWith(icon('image')));
    visual.append(thumb);
  } else {
    visual.append(icon(item.isFolder ? 'folder' : ICONS[kind]));
  }

  const name = item.isFolder && !selecting
    ? el('a', { className: 'item-name', href: folderHash(item), title: item.name, textContent: item.name })
    : el('button', { className: 'item-name', type: 'button', title: item.name, textContent: item.name, onclick: () => (selecting ? toggleSelected(key) : openPreview(item)) });
  const date = item.updatedAt ? new Date(item.updatedAt).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' }) : '';
  const meta = [item.isFolder ? 'Folder' : formatBytes(item.size), date].filter(Boolean).join(' · ');

  const row = el('li', { className: selected.has(key) ? 'item selected' : 'item' });
  if (selecting) row.append(el('input', { type: 'checkbox', checked: selected.has(key), ariaLabel: 'Select ' + item.name, onchange: () => toggleSelected(key) }));
  row.append(visual, el('div', { className: 'item-text' }, name, el('div', { className: 'item-meta', textContent: meta })));
  if (selecting) return row;

  const actions = el('div', { className: 'item-actions' });
  const action = (iconName, label, run, className = '') => actions.append(
    el('button', { className: 'icon-btn ' + className, type: 'button', title: label, ariaLabel: `${label} ${item.name}`, onclick: run }, icon(iconName)));
  if (canEditHere()) {
    action('edit', 'Rename', () => rename(item), 'admin-action');
    action('delete', 'Delete', () => remove([item]), 'admin-action danger');
  }
  if (item.canDownload) action('download', 'Download', () => (item.isFolder ? downloadZip([item]) : download(item)));
  if (actions.childElementCount) row.append(actions);
  return row;
}

// --- Selection -------------------------------------------------------------------------------

function setSelecting(on) {
  selecting = on;
  selected = new Set();
  $('select').textContent = on ? 'Done' : 'Select';
  $('select').setAttribute('aria-pressed', String(on));
  $('selection').hidden = !on;
  if (on) updateSelection();
}

function updateSelection() {
  $('selectionCount').textContent = selected.size ? `${selected.size} selected` : 'Choose items';
  $('downloadSelected').disabled = !selected.size;
  $('deleteSelected').disabled = !selected.size;
  $('deleteSelected').hidden = !canEditHere();
  $('renameSelected').disabled = selected.size !== 1;
  $('renameSelected').hidden = !canEditHere();
}

function toggleSelected(key) {
  if (!selected.delete(key)) selected.add(key);
  updateSelection();
  // Updated in place so keyboard focus stays on the row.
  [...$('items').children].forEach((row, i) => {
    const on = selected.has(keyOf(visibleItems()[i]));
    row.classList.toggle('selected', on);
    row.querySelector('input').checked = on;
  });
}

const selectedItems = () => items.filter(item => selected.has(keyOf(item)));

// --- Downloads -------------------------------------------------------------------------------

function download(item) {
  // The browser's own download manager handles progress, pausing and resuming.
  el('a', { href: downloadUrl(item), download: item.name }).click();
}

async function downloadZip(list) {
  if (list.length === 1 && !list[0].isFolder) return download(list[0]);
  const button = $('downloadSelected');
  button.disabled = true;
  toast('Preparing your ZIP…');
  try {
    const device = place.mode === 'device';
    const response = await api(device ? '/api/admin/fs/download-zip' : '/api/download-zip', { [device ? 'paths' : 'ids']: list.map(keyOf) });
    const url = URL.createObjectURL(await response.blob());
    el('a', { href: url, download: list.length === 1 ? list[0].name + '.zip' : 'WiShare-files.zip' }).click();
    setTimeout(() => URL.revokeObjectURL(url), 60000);
    toast('ZIP ready');
  } catch (error) {
    toast(error instanceof ApiError ? error.message : 'The download was interrupted. Try again.', true);
  } finally {
    button.disabled = false;
  }
}

// --- Changing files --------------------------------------------------------------------------

async function change(run, done) {
  try {
    await run();
    toast(done);
  } catch (error) {
    toast(error.message, true);
  }
  reload();
}

async function createFolder() {
  const name = await ask({ title: 'New folder', value: '', ok: 'Create' });
  if (!name) return;
  change(() => (place.mode === 'device'
    ? api('/api/admin/fs/mkdir', { path: place.key, name })
    : api(`/api/folders/${encodeURIComponent(place.key)}/mkdir`, { name })), `Created ${name}`);
}

async function rename(item) {
  const name = await ask({ title: 'Rename', value: item.name, ok: 'Rename' });
  if (!name || name === item.name) return;
  change(() => (isDevice(item)
    ? api('/api/admin/fs/rename', { path: item.path, name })
    : api(`/api/files/${encodeURIComponent(item.id)}/rename`, { name })), `Renamed to ${name}`);
}

async function remove(list) {
  const what = list.length === 1 ? `“${list[0].name}”` : plural(list.length, 'item');
  if (!await ask({ title: `Delete ${what}?`, text: 'This deletes from the phone itself and can’t be undone.', ok: 'Delete', danger: true })) return;
  change(async () => {
    if (place.mode === 'device') return api('/api/admin/fs/delete', { paths: list.map(keyOf) });
    for (const item of list) await api(`/api/files/${encodeURIComponent(item.id)}/delete`, {});
  }, `Deleted ${what}`);
}

function uploadOne(file, target) {
  const name = encodeURIComponent(file.name);
  const url = target.mode === 'device'
    ? `/api/admin/fs/upload?path=${encodeURIComponent(target.key)}&filename=${name}`
    : `/api/upload/${encodeURIComponent(target.key)}?filename=${name}`;
  return new Promise((resolve, reject) => {
    const request = new XMLHttpRequest(); // fetch cannot report upload progress
    request.open('POST', url);
    request.upload.onprogress = event => { if (event.lengthComputable) $('uploadProgress').value = event.loaded / event.total * 100; };
    request.onload = () => {
      if (request.status === 401) location.href = '/login';
      else if (request.status === 200) resolve();
      else reject(new Error(request.responseText));
    };
    request.onerror = () => reject(new Error('The connection was lost.'));
    request.send(file);
  });
}

async function upload(fileList) {
  const files = [...fileList];
  if (!files.length || !place.canUpload || !$('uploadPanel').hidden) return;
  const target = place;
  const failures = [];
  $('uploadPanel').hidden = false;
  for (const [i, file] of files.entries()) {
    $('uploadName').textContent = file.name;
    $('uploadCount').textContent = `Uploading ${i + 1} of ${files.length}`;
    $('uploadProgress').value = 0;
    try { await uploadOne(file, target); } catch (error) { failures.push(`${file.name}: ${error.message}`); }
  }
  $('uploadPanel').hidden = true;
  if (failures.length) toast(`${failures.length} of ${files.length} not uploaded. ${failures[0]}`, true);
  else toast(`Uploaded ${plural(files.length, 'file')}`);
  if (place === target) reload();
}

// --- Preview ---------------------------------------------------------------------------------

function openPreview(item) {
  if (isDevice(item)) showPreview(item);
  else location.hash = `#/file/${encodeURIComponent(item.id)}/view`;
}

function previewMessage(iconName, text, ...extra) {
  $('previewBody').replaceChildren(icon(iconName, 'icon big'), el('p', { role: 'status', textContent: text }), ...extra);
}

function showPreview(item) {
  const body = $('previewBody');
  const url = viewUrl(item);
  $('previewName').textContent = item.name;
  $('previewSize').textContent = formatBytes(item.size);
  $('previewDownload').hidden = item.canDownload === false;
  $('previewDownload').href = downloadUrl(item);
  $('previewDownload').download = item.name;

  const files = visibleItems().filter(f => !f.isFolder);
  const index = files.findIndex(f => keyOf(f) === keyOf(item));
  for (const [id, neighbour] of [['previewPrev', files[index - 1]], ['previewNext', index < 0 ? undefined : files[index + 1]]]) {
    $(id).disabled = !neighbour;
    $(id).hidden = files.length < 2 || index < 0;
    $(id).onclick = () => openPreview(neighbour);
  }

  const spinner = el('div', { className: 'spinner', role: 'status', ariaLabel: 'Loading preview' });
  const failed = kind => previewMessage(kind, 'This preview couldn’t be loaded. The file may be damaged, or no longer shared with you.');
  switch (kindOf(item)) {
    case 'image': {
      const image = el('img', { alt: item.name, hidden: true });
      image.addEventListener('load', () => { spinner.remove(); image.hidden = false; });
      image.addEventListener('error', () => failed('image'));
      body.replaceChildren(spinner, image);
      image.src = url;
      break;
    }
    case 'video':
      showVideo(item, url);
      break;
    case 'audio': {
      const audio = el('audio', { controls: true, src: url, ariaLabel: item.name });
      audio.addEventListener('error', () => failed('audio'));
      body.replaceChildren(icon('audio', 'icon big'), audio);
      break;
    }
    case 'pdf':
      body.replaceChildren(el('iframe', { src: url, title: item.name }), el('a', { className: 'btn', href: url, target: '_blank', rel: 'noopener', textContent: 'Open in new tab' }));
      break;
    case 'text':
      body.replaceChildren(spinner);
      showText(item, url, failed);
      break;
    default:
      previewMessage('file', 'There’s no preview for this type of file.');
  }
  if (!$('preview').open) $('preview').showModal();
}

async function showText(item, url, failed) {
  try {
    const response = await fetch(url, { headers: { Range: `bytes=0-${TEXT_PREVIEW_BYTES - 1}` } });
    if (!response.ok) throw new Error();
    const pre = el('pre', { tabIndex: 0, textContent: await response.text() });
    if ($('previewName').textContent !== item.name) return;
    $('previewBody').replaceChildren(pre);
    if (item.size > TEXT_PREVIEW_BYTES) $('previewBody').append(el('p', { textContent: 'Showing the beginning. Download the file to see all of it.' }));
  } catch {
    failed('text');
  }
}

function showVideo(item, url) {
  const video = el('video', { controls: true, autoplay: true, playsInline: true, src: url, ariaLabel: item.name });
  const extra = el('div', { className: 'preview-extra' });
  if (!isDevice(item)) {
    // External players have no session cookie, so they get a short-lived link instead.
    const link = async () => location.origin + (await (await api('/api/stream-token/' + encodeURIComponent(item.id), {})).json()).url;
    const run = action => async () => {
      try { await action(await link()); } catch (error) { toast(error.message, true); }
    };
    extra.append(
      el('button', { className: 'btn', type: 'button', textContent: 'Open in VLC', onclick: run(address => { location.href = 'vlc://' + address; }) }),
      el('button', { className: 'btn', type: 'button', textContent: 'Copy stream link', onclick: run(copyStreamLink) }));
  }
  video.addEventListener('error', () => previewMessage('video', isDevice(item)
    ? 'This browser can’t play this video. Download it to watch in another player.'
    : 'This browser can’t play this video. Open it in VLC, or copy the stream link into another player. The link works for 5 minutes.', extra));
  $('previewBody').replaceChildren(video, extra);
}

function copyStreamLink(address) {
  // navigator.clipboard is unavailable on plain http, so select and copy by hand.
  const input = el('input', { className: 'input', value: address, readOnly: true, ariaLabel: 'Stream link' });
  $('previewBody').append(input);
  input.select();
  if (document.execCommand('copy')) {
    input.remove();
    toast('Stream link copied. It works for 5 minutes.');
  }
}

function closePreview() {
  $('previewBody').replaceChildren(); // also stops playback
  if ($('preview').open) $('preview').close();
}

function leavePreview() {
  closePreview();
  if (location.hash.startsWith('#/file/')) location.hash = place ? folderHash(place.mode === 'device' ? { path: place.key } : { id: place.key }) : '#/folders/root';
}
// Escape and Android's back gesture close the dialog natively. The event can arrive after another preview has opened.
$('preview').addEventListener('close', () => { if (!$('preview').open) leavePreview(); });
$('preview').addEventListener('keydown', event => {
  if (event.target.matches('video, audio, input, pre')) return;
  if (event.key === 'ArrowLeft') $('previewPrev').click();
  if (event.key === 'ArrowRight') $('previewNext').click();
});

// --- Routes: #/folders/{id}, #/device/{path}, #/file/{id}/view ---------------------------------

async function route() {
  if (!me.isApproved) return showWaiting();
  clearTimeout(approvalTimer);
  const hash = location.hash;
  const file = hash.match(/^#\/file\/([^/]+)\/view$/);
  if (file) {
    const id = decodeURIComponent(file[1]);
    if (!place) await load('shared', 'root');
    try {
      showPreview(items.find(item => item.id === id) || await (await api(`/api/files/${encodeURIComponent(id)}/meta`)).json());
    } catch (error) {
      toast(error.message, true);
      location.hash = '#/folders/root';
    }
    return;
  }
  closePreview();
  const device = hash.match(/^#\/device\/?(.*)$/);
  const folder = hash.match(/^#\/folders\/([^/]+)$/);
  const mode = device && me.isAdmin ? 'device' : 'shared';
  const key = mode === 'device' ? decodeURIComponent(device[1]) : folder ? decodeURIComponent(folder[1]) : 'root';
  // Closing a preview returns to the folder that is already on screen.
  if (place && place.mode === mode && place.key === key && !$('items').hidden) return;
  load(mode, key);
}

// --- Wiring ----------------------------------------------------------------------------------

window.addEventListener('hashchange', route);
$('skipLink').onclick = event => { event.preventDefault(); $('main').focus(); };
$('previewClose').onclick = leavePreview;
$('search').oninput = () => { if (place) render(); };
$('refresh').onclick = reload;
$('select').onclick = () => { setSelecting(!selecting); render(); };
$('selectAll').onclick = () => { selected = new Set(visibleItems().map(keyOf)); updateSelection(); render(); };
$('downloadSelected').onclick = () => downloadZip(selectedItems());
$('deleteSelected').onclick = () => remove(selectedItems());
$('renameSelected').onclick = () => rename(selectedItems()[0]);
$('newFolder').onclick = createFolder;
$('upload').onclick = () => $('fileInput').click();
$('fileInput').onchange = event => { upload(event.target.files); event.target.value = ''; };
$('viewToggle').onclick = () => {
  grid = !grid;
  localStorage.setItem('view', grid ? 'grid' : 'list');
  updateActions();
  render();
};
$('signOut').onclick = async () => {
  try { await api('/api/logout', {}); } catch { /* signing out locally is still right */ }
  location.href = '/login';
};
$('main').addEventListener('dragover', event => {
  if (!place?.canUpload || !event.dataTransfer.types.includes('Files')) return;
  event.preventDefault();
  $('main').classList.add('drop-target');
});
$('main').addEventListener('dragleave', event => { if (!$('main').contains(event.relatedTarget)) $('main').classList.remove('drop-target'); });
$('main').addEventListener('drop', event => {
  if (!place?.canUpload) return;
  event.preventDefault();
  $('main').classList.remove('drop-target');
  upload(event.dataTransfer.files);
});

refreshMe().then(route).catch(error => showState({ iconName: 'wait', title: 'Can’t connect', text: error.message, action: 'Try again', onAction: () => location.reload() }));
