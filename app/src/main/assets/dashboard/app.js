'use strict';

const byId = id => document.getElementById(id);
const defaults = {
  announcement: { label: 'WELCOME', title: 'Good to see you.', body: 'Add your announcement here.', theme: 'forest' },
  menu: { label: 'TODAY’S MENU', title: 'From the kitchen', body: 'House coffee | $3\nIced latte | $5\nBanana bread | $4', theme: 'paper' },
  event: { label: 'COMING UP', title: 'Community night', body: 'Friday at 6 PM\nMain hall', theme: 'plum' },
  directions: { label: 'FIND YOUR WAY', title: 'You’re in the right place.', body: 'Reception | →\nMeeting rooms | ↑\nParking | ←', theme: 'slate' },
  image: { label: '', title: '', body: '', theme: 'forest' },
  video: { label: '', title: '', body: '', theme: 'forest' }
};
const layoutNames = {
  announcement: 'Announcement', menu: 'Menu', event: 'Event', directions: 'Directions', image: 'Image', video: 'Video'
};
const icons = { announcement: 'Aa', menu: '☰', event: '✳', directions: '↗', image: '▧', video: '▷' };
const types = { jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', webp: 'image/webp', mp4: 'video/mp4' };

let token = '';
let playlist = { revision: 0, slides: [] };
let assets = [];
let selected = -1;
let page = 'playlist';
let dirty = false;
let busy = false;
let previewUrl = '';
let previewAsset = '';
let previewRequest = 0;

function message(text, success = false) {
  const element = byId('status');
  element.textContent = text;
  element.classList.toggle('ok', success);
  element.hidden = !text;
}

function endSession(text) {
  token = '';
  dirty = false;
  playlist = { revision: 0, slides: [] };
  assets = [];
  selected = -1;
  clearPreview();
  byId('dashboard').hidden = true;
  byId('pair-screen').hidden = false;
  byId('pair-status').textContent = text;
  byId('pair-code').focus();
}

async function request(path, options = {}) {
  const headers = new Headers(options.headers || {});
  if (token) headers.set('Authorization', 'Bearer ' + token);
  let response;
  try {
    response = await fetch(path, { ...options, headers, cache: 'no-store', credentials: 'omit' });
  } catch {
    throw new Error('The TV could not be reached. Check Wi-Fi and reopen editing on the TV if the session ended.');
  }
  if (response.status === 401 && token) {
    endSession('Editing ended. Open a new session on the TV to continue.');
  }
  if (!response.ok) {
    const error = await response.json().catch(() => ({}));
    throw new Error(error.error || 'The TV could not complete this request.');
  }
  return response;
}

async function getJson(path, options) {
  return (await request(path, options)).json();
}

function postJson(path, data) {
  return getJson(path, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data)
  });
}

async function exclusive(work) {
  if (busy) return;
  busy = true;
  byId('workspace')?.setAttribute('aria-busy', 'true');
  const controls = byId('dashboard').querySelectorAll('button, input, select, textarea');
  const enabled = Array.from(controls).filter(control => !control.disabled);
  for (const control of enabled) control.disabled = true;
  try {
    await work();
  } catch (error) {
    if (token) message(error.message);
  } finally {
    busy = false;
    for (const control of enabled) control.disabled = false;
    byId('workspace')?.removeAttribute('aria-busy');
    if (token) updateActions();
  }
}

async function loadContent() {
  const [published, library] = await Promise.all([getJson('/api/playlist'), getJson('/api/assets')]);
  playlist = published;
  assets = library;
  selected = playlist.slides.length ? Math.max(0, Math.min(selected, playlist.slides.length - 1)) : -1;
  dirty = false;
}

byId('pair-form').addEventListener('submit', async event => {
  event.preventDefault();
  const button = event.submitter || byId('pair-form').querySelector('button');
  const status = byId('pair-status');
  button.disabled = true;
  status.textContent = '';
  try {
    const paired = await postJson('/api/pair', { code: byId('pair-code').value });
    token = paired.token;
    byId('pair-code').value = '';
    await loadContent();
    byId('tv-address').textContent = location.host;
    byId('connected-url').textContent = location.origin;
    byId('pair-screen').hidden = true;
    byId('dashboard').hidden = false;
    switchPage('playlist');
    byId('add').focus();
  } catch (error) {
    status.textContent = error.message;
  } finally {
    button.disabled = false;
  }
});

function switchPage(destination) {
  page = destination;
  for (const button of document.querySelectorAll('.nav-btn')) {
    const active = button.dataset.page === page;
    button.classList.toggle('active', active);
    if (active) button.setAttribute('aria-current', 'page');
    else button.removeAttribute('aria-current');
  }
  for (const name of ['playlist', 'media', 'connection']) byId(name + '-page').hidden = name !== page;
  byId('breadcrumb').textContent = { playlist: 'Playlist', media: 'Media library', connection: 'Connection' }[page];
  message('');
  render();
}

for (const button of document.querySelectorAll('.nav-btn')) {
  button.addEventListener('click', () => switchPage(button.dataset.page));
}

function currentSlide() {
  return playlist.slides[selected];
}

function isMedia(slide) {
  return slide.layout === 'image' || slide.layout === 'video';
}

function slideName(slide) {
  if (!isMedia(slide)) return slide.title.trim() || 'Untitled slide';
  return assets.find(asset => asset.id === slide.asset)?.name || layoutNames[slide.layout] + ' slide';
}

function render() {
  const count = playlist.slides.length;
  byId('slide-count').textContent = count + (count === 1 ? ' slide' : ' slides');
  byId('empty-queue').hidden = count !== 0;
  renderQueue();
  renderEditor();
  renderPreview();
  renderLibrary();
  updateActions();
}

function updateActions() {
  byId('publish').disabled = busy || !dirty;
  byId('add').disabled = busy || playlist.slides.length >= 50;
  byId('move-up').disabled = busy || selected <= 0;
  byId('move-down').disabled = busy || selected < 0 || selected >= playlist.slides.length - 1;
  byId('publish-state').textContent = dirty ? 'Unpublished changes' : 'Matches TV';
  byId('publish-state').classList.toggle('dirty', dirty);
}

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function renderQueue() {
  const list = byId('slide-list');
  list.replaceChildren();
  playlist.slides.forEach((slide, index) => {
    const item = el('li');
    const button = el('button', 'slide-item');
    button.type = 'button';
    button.setAttribute('aria-pressed', String(index === selected));
    const icon = el('span', 'slide-icon ' + slide.theme, icons[slide.layout]);
    icon.setAttribute('aria-hidden', 'true');
    const name = el('span', 'slide-name');
    name.append(el('strong', '', slideName(slide)), el('small', '', layoutNames[slide.layout]));
    button.append(icon, name, el('span', 'slide-time', slide.seconds + 's'));
    button.addEventListener('click', () => {
      selected = index;
      render();
      byId('slide-list').children[index].firstChild.focus();
    });
    item.append(button);
    list.append(item);
  });
}

function renderEditor() {
  const slide = currentSlide();
  byId('editor').hidden = !slide;
  if (!slide) return;
  byId('edit-name').textContent = layoutNames[slide.layout] + ' · Slide ' + (selected + 1);
  byId('text-fields').hidden = isMedia(slide);
  byId('media-fields').hidden = !isMedia(slide);
  byId('duration-label').textContent = slide.layout === 'video' ? 'Maximum seconds (video plays muted)' : 'Duration in seconds';
  for (const field of ['label', 'title', 'body', 'theme', 'seconds', 'start', 'end']) byId(field).value = slide[field];
  byId('body-tip').textContent = ['menu', 'directions'].includes(slide.layout)
    ? 'One row per line. Separate columns with |. Up to 8 rows.'
    : 'Up to 8 lines. Keep text short for reading at a distance.';
  byId('schedule').checked = Boolean(slide.start || slide.end);
  byId('schedule-fields').hidden = !byId('schedule').checked;

  const picker = byId('asset');
  const video = slide.layout === 'video';
  picker.replaceChildren(new Option('Choose a media file', ''));
  for (const asset of assets.filter(item => item.id.endsWith('.mp4') === video)) {
    picker.add(new Option(asset.name, asset.id));
  }
  picker.value = slide.asset;
  byId('slide-upload').accept = video ? 'video/mp4' : 'image/jpeg,image/png,image/webp';
}

function clearPreview() {
  previewRequest++;
  previewAsset = '';
  if (previewUrl) URL.revokeObjectURL(previewUrl);
  previewUrl = '';
  const image = byId('preview-image');
  image.hidden = true;
  image.removeAttribute('src');
}

function renderPreview() {
  const slide = currentSlide();
  const image = byId('preview-image');
  const assetId = slide?.layout === 'image' ? slide.asset : '';
  if (previewAsset !== assetId) {
    clearPreview();
    previewAsset = assetId;
    if (assetId) {
      const version = previewRequest;
      request('/api/assets/' + assetId).then(response => response.blob()).then(blob => {
        if (version !== previewRequest) return;
        previewUrl = URL.createObjectURL(blob);
        image.src = previewUrl;
        image.hidden = false;
      }).catch(() => {});
    }
  }
  byId('preview').className = 'preview ' + (slide ? slide.theme + ' ' + slide.layout : 'forest event');
  byId('preview-label').textContent = slide?.label || '';
  byId('preview-heading').textContent = slide ? slideName(slide) : 'Select a slide';
  const body = byId('preview-body');
  body.replaceChildren();
  if (!slide) return;
  if (slide.layout === 'video') {
    body.textContent = 'Video plays muted on the TV.';
  } else if (['menu', 'directions'].includes(slide.layout)) {
    for (const line of slide.body.split('\n')) {
      const [left, ...right] = line.split('|');
      const row = el('div', 'preview-line');
      row.append(el('span', '', left.trim()));
      if (right.length) row.append(el('span', '', right.join('|').trim()));
      body.append(row);
    }
  } else {
    body.textContent = slide.body;
  }
}

for (const id of ['label', 'title', 'body', 'theme', 'seconds', 'start', 'end', 'asset']) {
  byId(id).addEventListener('input', event => {
    const slide = currentSlide();
    if (!slide) return;
    slide[id] = id === 'seconds' ? event.target.valueAsNumber : event.target.value;
    dirty = true;
    renderQueue();
    renderPreview();
    updateActions();
  });
}

byId('schedule').addEventListener('change', event => {
  const slide = currentSlide();
  if (!slide) return;
  slide.start = event.target.checked ? '09:00' : '';
  slide.end = event.target.checked ? '17:00' : '';
  dirty = true;
  renderEditor();
  updateActions();
});

byId('add').addEventListener('click', () => {
  const presets = byId('presets');
  presets.hidden = !presets.hidden;
  byId('add').setAttribute('aria-expanded', String(!presets.hidden));
  if (!presets.hidden) presets.querySelector('button').focus();
});

for (const button of document.querySelectorAll('[data-preset]')) {
  button.addEventListener('click', () => {
    if (playlist.slides.length >= 50) return;
    const layout = button.dataset.preset;
    playlist.slides.push({ ...defaults[layout], layout, asset: '', seconds: layout === 'video' ? 60 : 10, start: '', end: '' });
    selected = playlist.slides.length - 1;
    dirty = true;
    byId('presets').hidden = true;
    byId('add').setAttribute('aria-expanded', 'false');
    render();
    byId(isMedia(currentSlide()) ? 'asset' : 'title').focus();
  });
}

function moveSlide(delta) {
  const destination = selected + delta;
  if (destination < 0 || destination >= playlist.slides.length) return;
  const [slide] = playlist.slides.splice(selected, 1);
  playlist.slides.splice(destination, 0, slide);
  selected = destination;
  dirty = true;
  render();
}

byId('move-up').addEventListener('click', () => moveSlide(-1));
byId('move-down').addEventListener('click', () => moveSlide(1));
byId('remove-slide').addEventListener('click', () => {
  if (!currentSlide()) return;
  playlist.slides.splice(selected, 1);
  selected = Math.min(selected, playlist.slides.length - 1);
  dirty = true;
  render();
  (currentSlide() ? byId('remove-slide') : byId('add')).focus();
});

function validateSlides() {
  playlist.slides.forEach((slide, index) => {
    let problem = '';
    if (!Number.isInteger(slide.seconds) || slide.seconds < 3 || slide.seconds > 600) {
      problem = 'Set a duration of 3 to 600 seconds.';
    } else if (Boolean(slide.start) !== Boolean(slide.end) || (index === selected && byId('schedule').checked && !slide.start)) {
      problem = 'Fill in both daily schedule times.';
    } else if (isMedia(slide) && !slide.asset) {
      problem = 'Choose a media file.';
    } else if (!isMedia(slide) && !slide.title.trim()) {
      problem = 'Enter a title.';
    } else if (slide.body.split('\n').length > 8) {
      problem = 'Use up to 8 lines of details.';
    }
    if (problem) throw new Error('Slide ' + (index + 1) + '. ' + problem);
  });
}

byId('publish').addEventListener('click', () => exclusive(async () => {
  validateSlides();
  if (!playlist.slides.length && !confirm('Publish an empty playlist to the TV?')) return;
  playlist = await postJson('/api/playlist', playlist);
  dirty = false;
  render();
  message('Playlist published to the TV.', true);
}));

byId('reload').addEventListener('click', () => exclusive(async () => {
  if (dirty && !confirm('Discard unpublished changes and reload the TV playlist?')) return;
  await loadContent();
  render();
  message('TV playlist reloaded.', true);
}));

function renderLibrary() {
  const list = byId('asset-list');
  list.replaceChildren();
  byId('empty-media').hidden = assets.length > 0;
  for (const asset of assets) {
    const item = el('li');
    const info = el('div');
    const size = asset.bytes >= 1048576 ? (asset.bytes / 1048576).toFixed(1) + ' MiB' : Math.max(1, Math.round(asset.bytes / 1024)) + ' KiB';
    info.append(el('strong', '', asset.name), el('span', 'muted', size));
    const remove = el('button', 'button danger', 'Remove');
    remove.type = 'button';
    remove.setAttribute('aria-label', 'Remove ' + asset.name);
    remove.addEventListener('click', () => exclusive(async () => {
      if (playlist.slides.some(slide => slide.asset === asset.id)) {
        throw new Error('This media is used in the playlist. Remove it from the slide before deleting it.');
      }
      if (!confirm('Remove this file from the TV?')) return;
      await getJson('/api/assets/' + asset.id, { method: 'DELETE' });
      assets = assets.filter(item => item.id !== asset.id);
      render();
      message('Media removed.', true);
    }));
    item.append(info, remove);
    list.append(item);
  }
}

async function uploadFile(input, attach) {
  const file = input.files[0];
  input.value = '';
  if (!file) return;
  const type = types[file.name.split('.').pop().toLowerCase()];
  if (!type || file.size > 100 * 1024 * 1024) throw new Error('Choose a JPEG, PNG, WebP, or MP4 file no larger than 100 MiB.');
  const slide = currentSlide();
  if (attach && (slide.layout === 'video') !== (type === 'video/mp4')) throw new Error('Choose a file matching this slide type.');
  message('Uploading ' + file.name + '…', true);
  const uploaded = await getJson('/api/assets', {
    method: 'POST', headers: { 'Content-Type': type, 'X-File-Name': encodeURIComponent(Array.from(file.name).slice(0, 90).join('')) }, body: file
  });
  assets = await getJson('/api/assets');
  if (attach) {
    slide.asset = uploaded.id;
    dirty = true;
  }
  render();
  message(attach ? 'File attached. Publish to update the TV.' : 'Media uploaded to the TV.', true);
}

byId('slide-upload').addEventListener('change', event => exclusive(() => uploadFile(event.target, true)));
byId('library-upload').addEventListener('change', event => exclusive(() => uploadFile(event.target, false)));

byId('disconnect').addEventListener('click', () => exclusive(async () => {
  if (dirty && !confirm('End editing and discard unpublished changes?')) return;
  await getJson('/api/session', { method: 'DELETE' });
  endSession('Editing ended. Open a new session on the TV to pair again.');
}));

window.addEventListener('beforeunload', event => {
  if (!dirty) return;
  event.preventDefault();
  event.returnValue = true;
});
