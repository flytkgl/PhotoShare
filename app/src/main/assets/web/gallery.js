'use strict';

import { attachPhotoGestures } from './viewer-gestures.js';

const byId = id => document.getElementById(id);
const loading = byId('loading');
const unavailable = byId('unavailable');
const unlock = byId('unlock-panel');
const album = byId('album');
const photos = byId('photos');
const photosEnd = byId('photos-end');
const cart = byId('cart');
const openCart = byId('open-cart');
const closeCart = byId('close-cart');
const dock = byId('cart-dock');
const dockDownload = byId('dock-download');
const cartItems = byId('cart-items');
const cartMore = byId('cart-more');
const cartAll = byId('cart-all');
const cartClear = byId('cart-clear');
const cartDownload = byId('cart-download');
const viewer = byId('viewer');
const stage = byId('stage');
const viewerTop = byId('viewer-top');
const viewerFooter = byId('viewer-footer');
const visualViewport = window.visualViewport;
const large = byId('large-photo');
const previous = byId('previous');
const next = byId('next');
const selectCurrent = byId('select-current');
const selected = new Set();
const tiles = new Map();
const photoIndexes = new Map();
const ratingFilter = byId('rating-filter');
const formatFilter = byId('format-filter');
const versions = byId('versions');
const viewerStars = byId('viewer-stars');
const ratingError = byId('viewer-rating-error');
const ratingWrites = new Set();
const swapVersion = byId('swap-version');
const masters = new Map();
const results = new Map();
const withdrawn = new Map();
const addRated = byId('add-rated');
const PHOTO_BATCH_SIZE = 96;
const CART_BATCH_SIZE = 60;
const cartStorageKey = `photoshare.cart:${location.pathname}`;
const dateFormat = new Intl.DateTimeFormat('zh-CN', { year: 'numeric', month: 'long', day: 'numeric' });

let items = [];
let captures = [];
let filteredItems = [];
let viewerItems = [];
let photoRatings = {};
let ratingRevision = '';
let ratingMedia = '';
let ratingRead = 0;
let version = 'all';
let displayed = null;
let rendered = 0;
let lastGroup = null;
let lastDate = '';
let cartLimit = CART_BATCH_SIZE;
let cartOpener = null;
let current = -1;
let opener = null;
let toastTimer;
let revision = '';
let refreshing = false;
let archive = null;

const resetPhotoView = attachPhotoGestures(stage, large, byId('viewer-zoom'),
  offset => renderPhoto(current + offset), () => showViewerControls(viewerTop.hidden));
const photoObserver = new IntersectionObserver(entries => {
  if (!album.hidden && entries.some(entry => entry.isIntersecting)) appendBatch();
}, { rootMargin: '0px 0px 640px 0px' });

function screen(visible) {
  for (const panel of [loading, unavailable, unlock, album]) panel.hidden = panel !== visible;
  document.body.classList.toggle('has-gallery', visible === album);
}

async function loadAlbum() {
  screen(loading);
  try {
    const response = await fetch('photos');
    if (response.status === 401) {
      screen(unlock);
      return;
    }
    if (!response.ok) throw new Error('Album unavailable');
    applyAlbum(await response.json(), true);
    screen(album);
    refreshRatings();
  } catch (error) {
    screen(unavailable);
  }
}

function applyAlbum(data, initial) {
  const scroll = window.scrollY;
  revision = data.revision ?? '';
  for (const photo of items) {
    if (photo.editedFrom != null && selected.has(photo.id)) withdrawn.set(photo.id, photo.name);
  }
  items = data.photos;
  indexAlbum();
  const counts = { all: captures.length, paired: results.size, plain: captures.length - results.size, finished: results.size };
  for (const button of versions.children) {
    button.querySelector('span').textContent = counts[button.dataset.version];
  }
  if (viewer.open && current >= 0) {
    const baseId = viewerItems[current].id;
    viewerItems = viewerItems.filter(photo => photoIndexes.has(photo.id))
      .map(photo => photo.raw ? masters.get(photo.id) : items[photoIndexes.get(photo.id)]);
    current = viewerItems.findIndex(photo => photo.id === baseId);
    if (current < 0 || !photoIndexes.has(displayed.id)) {
      viewer.close();
      announce('该版本已撤回或更新。');
    } else {
      if (displayed.raw && !photoIndexes.has(displayed.raw.id)) renderPhoto(current, masters.get(displayed.id));
      updateSwap();
      previous.disabled = current === 0;
      next.disabled = current === viewerItems.length - 1;
      byId('photo-position').textContent = `${current + 1} / ${viewerItems.length}`;
    }
  }
  byId('album-title').textContent = data.name;
  document.title = `${data.name} · 近享相册`;
  byId('rating-tools').hidden = items.length === 0;
  if (initial) restoreCart();
  pruneCart();
  openCart.hidden = items.length === 0 && !withdrawn.size;
  renderGallery(Math.max(PHOTO_BATCH_SIZE, rendered));
  if (!initial && scroll > 0) window.scrollTo(0, scroll);
}

// RAW+JPG pairing: a RAW linked to a JPG is folded into the JPG master as `.raw`,
// and finished renders are indexed by the id of the original they were edited from.
function indexAlbum() {
  photoIndexes.clear();
  items.forEach((photo, index) => photoIndexes.set(photo.id, index));
  masters.clear();
  results.clear();
  for (const photo of items) {
    if (photo.editedFrom != null) {
      results.set(photo.editedFrom, photo);
      continue;
    }
    const partner = items[photoIndexes.get(photo.partner)];
    if (photo.format === 'RAW' && partner) continue;
    masters.set(photo.id, partner ? { ...photo, raw: partner } : photo);
  }
  captures = [...masters.values()];
}

function masterId(photo) {
  return photo.editedFrom ?? (photo.format === 'RAW' && photo.partner != null ? photo.partner : photo.id);
}

function setVersion(value) {
  version = value;
  for (const button of versions.children) button.setAttribute('aria-pressed', button.dataset.version === version);
  formatFilter.hidden = version === 'finished';
  if (formatFilter.hidden) formatFilter.value = 'all';
}

function starsFor(photo) {
  return photoRatings[masterId(photo)] ?? 0;
}

function hasFilter() {
  return version !== 'all' || ratingFilter.value !== '-1' || formatFilter.value !== 'all';
}

function matchingPhotos() {
  const stars = Number(ratingFilter.value);
  const format = version === 'finished' ? 'all' : formatFilter.value;
  const source = version === 'finished' ? [...results.values()] : format === 'all' ? captures
    : items.filter(photo => photo.editedFrom == null && photo.format === format);
  return source.filter(photo => (version !== 'paired' || results.has(masterId(photo)))
    && (version !== 'plain' || !results.has(masterId(photo)))
    && (stars < 0 || starsFor(photo) === stars));
}

function renderGallery(limit) {
  ratingFilter.classList.toggle('active', ratingFilter.value !== '-1');
  formatFilter.classList.toggle('active', formatFilter.value !== 'all');
  filteredItems = matchingPhotos();
  tiles.clear();
  photos.replaceChildren();
  lastGroup = null;
  lastDate = '';
  rendered = 0;
  const total = version === 'finished' ? results.size : captures.length;
  byId('album-count').textContent = hasFilter() ? `筛选出 ${filteredItems.length} 张` : `共 ${total} 张照片`;
  const empty = byId('empty');
  empty.hidden = filteredItems.length > 0;
  empty.textContent = version === 'finished' && !results.size ? '摄影师还没有发布成片。'
    : hasFilter() ? '没有符合筛选条件的照片。' : '这个文件夹里没有照片。';
  updateCart();
  appendBatch(limit);
}

async function refresh() {
  if (album.hidden || document.hidden) return;
  if (!refreshing) {
    refreshing = true;
    try {
      const response = await fetch(`photos?rev=${encodeURIComponent(revision)}`);
      if (response.status === 200) {
        const data = await response.json();
        if (!album.hidden) applyAlbum(data, false);
      }
    } catch (error) {
      // A momentary loss of the local network leaves the existing gallery readable.
    } finally {
      refreshing = false;
    }
  }
  await refreshRatings();
}

async function refreshRatings() {
  if (album.hidden || document.hidden) return;
  const request = ++ratingRead;
  try {
    const response = await fetch(`ratings?rev=${ratingRevision}&media=${ratingMedia}`);
    if (response.status !== 200) return;
    const result = await response.json();
    if (request !== ratingRead) return;
    ratingRevision = result.revision;
    ratingMedia = result.media;
    photoRatings = result.ratings;
    updateRatingViews();
  } catch (error) {
    // Keep the displayed ratings during a short interruption.
  }
}

function updateRatingViews() {
  updateViewerStars();
  const matches = matchingPhotos();
  if (matches.length !== filteredItems.length || matches.some((photo, index) => photo !== filteredItems[index])) {
    renderGallery(Math.max(PHOTO_BATCH_SIZE, rendered));
  } else {
    for (const [id, tile] of tiles) updateRatingBadge(items[photoIndexes.get(id)], tile.rating);
    if (cart.open) {
      for (const row of cartItems.children) {
        showCartRating(row.querySelector('.cart-rating'), items[photoIndexes.get(Number(row.dataset.photo))]);
      }
    }
  }
}

byId('unlock-form').addEventListener('submit', async event => {
  event.preventDefault();
  const password = byId('password');
  const feedback = byId('unlock-error');
  const submit = byId('unlock-submit');
  feedback.hidden = true;
  submit.disabled = true;
  try {
    const response = await fetch('unlock', {
      method: 'POST', body: new URLSearchParams({ password: password.value })
    });
    if (!response.ok) {
      feedback.textContent = await response.text();
      feedback.hidden = false;
      if (response.status === 401) password.select();
      return;
    }
    password.value = '';
    await loadAlbum();
    if (!album.hidden) (openCart.hidden ? byId('album-title') : openCart).focus();
  } catch (error) {
    feedback.textContent = '连接中断，请确认分享仍在开启。';
    feedback.hidden = false;
  } finally {
    submit.disabled = false;
  }
});

function appendBatch(batch = PHOTO_BATCH_SIZE) {
  photoObserver.unobserve(photosEnd);
  const limit = Math.min(rendered + batch, filteredItems.length);
  while (rendered < limit) {
    const index = rendered++;
    const item = filteredItems[index];
    const date = item.date > 0 ? dateFormat.format(item.date) : '日期未知';
    if (date !== lastDate) {
      const section = document.createElement('section');
      section.className = 'photo-group';
      const heading = document.createElement('h2');
      heading.textContent = date;
      lastGroup = document.createElement('div');
      lastGroup.className = 'grid';
      section.append(heading, lastGroup);
      photos.append(section);
      lastDate = date;
    }
    lastGroup.append(tileFor(item, index));
  }
  photosEnd.hidden = rendered === filteredItems.length;
  if (!photosEnd.hidden) photoObserver.observe(photosEnd);
}

function tileFor(item, index) {
  const tile = document.createElement('div');
  tile.className = 'tile';
  const preview = document.createElement('button');
  preview.type = 'button';
  preview.className = 'tile-preview';
  preview.setAttribute('aria-label', `预览 ${item.name}`);
  preview.title = item.name;
  preview.append(thumbnail(item));
  if (item.raw || item.format === 'RAW' || item.partner != null) {
    const format = document.createElement('span');
    format.className = 'format-badge';
    format.textContent = item.raw ? 'RAW+JPG' : item.format;
    preview.append(format);
  }
  if (item.editedFrom != null || results.has(masterId(item))) {
    const status = document.createElement('span');
    status.className = 'edit-badge';
    status.textContent = item.editedFrom != null ? '成片' : '已修';
    preview.append(status);
  }
  preview.addEventListener('click', () => openViewer(index, preview, filteredItems));

  const toggle = document.createElement('button');
  toggle.type = 'button';
  toggle.className = 'tile-toggle';
  toggle.addEventListener('click', () => togglePhoto(item));
  const rating = document.createElement('span');
  rating.className = 'tile-rating';
  rating.append(document.createElement('span'));
  tile.append(preview, toggle, rating);
  tiles.set(item.id, { item, toggle, rating });
  updateTile(item, toggle);
  updateRatingBadge(item, rating);
  return tile;
}

function updateRatingBadge(photo, button) {
  const stars = starsFor(photo);
  button.hidden = stars === 0;
  button.firstElementChild.textContent = `★ ${stars}`;
}

function thumbnail(item) {
  const thumb = document.createElement('span');
  thumb.className = 'thumbnail';
  const placeholder = document.createElement('span');
  placeholder.className = 'album-icon';
  placeholder.setAttribute('aria-hidden', 'true');
  placeholder.append(document.createElement('i'));
  const image = document.createElement('img');
  image.alt = '';
  image.loading = 'lazy';
  image.decoding = 'async';
  image.addEventListener('error', () => { image.hidden = true; });
  image.src = `thumb/${item.id}`;
  thumb.append(placeholder, image);
  return thumb;
}

function restoreCart() {
  selected.clear();
  try {
    const ids = JSON.parse(sessionStorage.getItem(cartStorageKey) || '[]');
    if (Array.isArray(ids)) {
      for (const id of ids) selected.add(id);
      for (const [id, name] of JSON.parse(sessionStorage.getItem(cartStorageKey + '.finished') || '[]')) {
        if (selected.has(id) && !photoIndexes.has(id)) withdrawn.set(id, name);
      }
    }
  } catch (error) {
    // The current page can still hold a list when storage is unavailable.
  }
}

function changeCart(change) {
  change();
  saveCart();
  updateCart();
  byId('cart-status').textContent = `下载清单中有 ${selected.size} 个文件`;
}

function pruneCart() {
  for (const id of selected) if (!photoIndexes.has(id)) selected.delete(id);
  for (const id of withdrawn.keys()) if (photoIndexes.has(id)) withdrawn.delete(id);
  saveCart();
}

function saveCart() {
  try {
    sessionStorage.setItem(cartStorageKey, JSON.stringify([...selected, ...withdrawn.keys()]));
    const saved = [...withdrawn];
    for (const id of selected) {
      const photo = items[photoIndexes.get(id)];
      if (photo.editedFrom != null) saved.push([id, photo.name]);
    }
    sessionStorage.setItem(cartStorageKey + '.finished', JSON.stringify(saved));
  } catch (error) {
    // Storage may be disabled by the browser.
  }
}

function fullySelected(photo) {
  return selected.has(photo.id) && (!photo.raw || selected.has(photo.raw.id));
}

function addPhoto(photo) {
  selected.add(photo.id);
  if (photo.raw) selected.add(photo.raw.id);
}

function togglePhoto(photo) {
  changeCart(() => {
    if (fullySelected(photo)) {
      selected.delete(photo.id);
      if (photo.raw) selected.delete(photo.raw.id);
    } else addPhoto(photo);
  });
}

function updateTile(photo, toggle) {
  const added = fullySelected(photo);
  const partial = photo.raw && !added && (selected.has(photo.id) || selected.has(photo.raw.id));
  toggle.setAttribute('aria-pressed', partial ? 'mixed' : String(added));
  if (partial) toggle.title = '补齐 RAW 和 JPG';
  else if (added) toggle.title = '从下载清单移除';
  else toggle.title = photo.raw ? '将 RAW 和 JPG 一起加入清单' : '加入下载清单';
  toggle.setAttribute('aria-label', `${toggle.title} ${photo.name}`);
}

function updateCart() {
  const count = selected.size;
  const badge = byId('cart-badge');
  openCart.hidden = !items.length && !withdrawn.size;
  badge.textContent = withdrawn.size ? `${count} · 已撤回 ${withdrawn.size}` : count;
  badge.hidden = count === 0 && !withdrawn.size;
  byId('dock-count').textContent = `${count} 个文件`;
  renderDownload();
  for (const tile of tiles.values()) updateTile(tile.item, tile.toggle);
  addRated.hidden = !hasFilter() || filteredItems.length === 0;
  addRated.disabled = filteredItems.every(fullySelected);
  updateViewerAction();
  if (cart.open) renderCart();
}

function updateViewerAction() {
  if (current >= 0 && displayed) {
    const photo = displayed;
    const added = fullySelected(photo);
    selectCurrent.classList.toggle('is-added', added);
    selectCurrent.textContent = photo.raw ? (added ? '移出两份' : '加入两份') : (added ? '移出清单' : '加入清单');
  }
}

function renderCart() {
  const count = selected.size;
  byId('cart-count').textContent = `${count} 个文件` + (withdrawn.size ? ` · ${withdrawn.size} 份成片已撤回，打包时跳过` : '');
  byId('cart-empty').hidden = count > 0 || withdrawn.size > 0;
  cartAll.textContent = hasFilter() ? '加入筛选结果' : '加入全部原片';
  cartAll.disabled = filteredItems.every(fullySelected);
  cartClear.disabled = count === 0 && !withdrawn.size;
  cartMore.hidden = count <= cartLimit;

  const rows = document.createDocumentFragment();
  for (const id of selected) {
    if (rows.childElementCount >= cartLimit) break;
    const index = photoIndexes.get(id);
    rows.append(cartRow(items[index], index));
  }
  for (const [id, filename] of withdrawn) {
    const row = document.createElement('li');
    const label = document.createElement('span');
    label.className = 'cart-filename';
    label.textContent = '成片 · ' + filename + '（已撤回）';
    const remove = document.createElement('button');
    remove.className = 'button plain cart-remove';
    remove.textContent = '移除';
    remove.addEventListener('click', () => changeCart(() => withdrawn.delete(id)));
    row.append(label, remove);
    rows.append(row);
  }
  cartItems.replaceChildren(rows);
}

function cartRow(photo, index) {
  const row = document.createElement('li');
  row.dataset.photo = photo.id;
  const preview = document.createElement('button');
  preview.type = 'button';
  preview.className = 'cart-photo';
  preview.setAttribute('aria-label', `预览 ${photo.name}`);
  const name = document.createElement('span');
  name.className = 'cart-filename';
  name.textContent = (photo.editedFrom != null ? '成片 · ' : '原片 · ') + photo.name;
  const rating = document.createElement('span');
  rating.className = 'cart-rating';
  showCartRating(rating, photo);
  preview.append(thumbnail(photo), name, rating);
  preview.addEventListener('click', () => openViewer(index, preview));

  const remove = document.createElement('button');
  remove.type = 'button';
  remove.className = 'button plain cart-remove';
  remove.textContent = '移除';
  remove.setAttribute('aria-label', `移除 ${photo.name}`);
  remove.addEventListener('click', () => {
    const nearby = row.nextElementSibling || row.previousElementSibling;
    changeCart(() => selected.delete(photo.id));
    const remaining = nearby && cartItems.querySelector(`[data-photo="${nearby.dataset.photo}"] .cart-remove`);
    (remaining || closeCart).focus({ preventScroll: true });
  });
  row.append(preview, remove);
  return row;
}

function showCartRating(label, photo) {
  if (!photo) return;
  const stars = starsFor(photo);
  label.hidden = stars === 0;
  label.textContent = stars ? `★ ${stars}` : '';
}

function showCart(button) {
  cartOpener = button;
  cartLimit = CART_BATCH_SIZE;
  byId('cart-notice').hidden = true;
  renderCart();
  cart.showModal();
  renderDownload();
  byId('cart-body').scrollTop = 0;
}

function openViewer(index, tile, scope = items) {
  opener = tile;
  viewerItems = scope;
  showViewerControls(true);
  renderPhoto(index);
  viewer.showModal();
  fitViewerToViewport();
}

function showViewerControls(visible) {
  viewerTop.hidden = viewerFooter.hidden = !visible;
  stage.setAttribute('aria-label', visible ? '隐藏预览控件' : '显示预览控件');
  if (!visible) stage.focus({ preventScroll: true });
}

function fitViewerToViewport() {
  if (!viewer.open || !visualViewport) return;
  const { offsetLeft, offsetTop, width, height } = visualViewport;
  if (width <= 0 || height <= 0) return;
  viewer.style.setProperty('--viewer-left', `${offsetLeft}px`);
  viewer.style.setProperty('--viewer-top', `${offsetTop}px`);
  viewer.style.setProperty('--viewer-width', `${width}px`);
  viewer.style.setProperty('--viewer-height', `${height}px`);
}

function counterpart() {
  if (displayed.editedFrom == null) return results.get(masterId(displayed));
  const base = viewerItems[current];
  return base?.format === 'RAW' && base.partner === displayed.editedFrom ? base : masters.get(displayed.editedFrom);
}

function updateSwap() {
  swapVersion.hidden = !counterpart();
  swapVersion.textContent = displayed.editedFrom != null ? '查看原片' : '查看成片';
}

swapVersion.addEventListener('click', () => {
  const other = counterpart();
  if (other) renderPhoto(current, other);
});

function renderPhoto(index, alternate) {
  if (index < 0 || index >= viewerItems.length) return;
  current = index;
  const photo = alternate ?? viewerItems[index];
  displayed = photo;
  updateSwap();
  ratingError.hidden = true;
  updateViewerStars();
  byId('photo-position').textContent = `${index + 1} / ${viewerItems.length}`;
  const rawPreview = photo.format === 'RAW' && photo.partner != null;
  const filename = (photo.editedFrom != null ? '成片 · ' : photo.raw ? '原片 RAW+JPG · ' : '原片 · ') + photo.name;
  byId('photo-name').textContent = rawPreview ? `${filename} · JPG 预览` : filename;
  const original = byId('original');
  original.href = `original/${photo.id}`;
  original.download = photo.editedFrom != null ? '成片_' + photo.name : photo.name;
  original.textContent = photo.editedFrom != null ? '下载成片' : photo.raw ? '下载 JPG' : photo.format === 'RAW' ? '下载 RAW' : '下载原片';
  const raw = byId('raw-original');
  raw.hidden = !photo.raw;
  if (photo.raw) {
    raw.href = `original/${photo.raw.id}`;
    raw.download = photo.raw.name;
  }
  resetPhotoView();
  large.alt = photo.name;
  large.src = `preview/${photo.id}`;
  byId('photo-error').hidden = true;
  previous.disabled = index === 0;
  next.disabled = index === viewerItems.length - 1;
  updateViewerAction();
}

function updateViewerStars() {
  if (!displayed) return;
  const score = starsFor(displayed);
  const pending = ratingWrites.has(masterId(displayed));
  for (const button of viewerStars.children) {
    const value = Number(button.dataset.stars);
    const filled = value > 0 && value <= score;
    if (value) button.textContent = filled ? '★' : '☆';
    button.classList.toggle('filled', filled);
    button.setAttribute('aria-pressed', String(value === score));
    button.disabled = pending || (value === 0 && score === 0);
  }
}

async function ratePhoto(photo, stars) {
  const id = masterId(photo);
  if (ratingWrites.has(id)) return;
  ratingWrites.add(id);
  ratingError.hidden = true;
  updateViewerStars();
  try {
    const response = await fetch(`rating/${photo.id}`, {
      method: 'POST', body: new URLSearchParams({ stars, date: photo.date, size: photo.size })
    });
    if (!response.ok) {
      if (displayed && masterId(displayed) === id) {
        ratingError.textContent = await response.text();
        ratingError.hidden = false;
      }
      return;
    }
    ratingRead++;
    ratingRevision = '';
    if (stars === 0) delete photoRatings[id];
    else photoRatings[id] = stars;
    updateRatingViews();
    byId('viewer-rating-status').textContent = stars ? `${photo.name} 已评为 ${stars} 星` : `${photo.name} 已清除星级`;
    refreshRatings();
  } catch (error) {
    if (displayed && masterId(displayed) === id) {
      ratingError.textContent = '暂时无法保存星级，请重试。';
      ratingError.hidden = false;
    }
  } finally {
    ratingWrites.delete(id);
    updateViewerStars();
  }
}

for (const button of viewerStars.children) {
  button.addEventListener('click', () => ratePhoto(displayed, Number(button.dataset.stars)));
}

large.addEventListener('error', () => {
  resetPhotoView();
  byId('photo-error').hidden = false;
});

viewer.addEventListener('close', () => {
  current = -1;
  viewerItems = [];
  displayed = null;
  resetPhotoView();
  large.removeAttribute('src');
  if (opener && opener.isConnected) opener.focus({ preventScroll: true });
  else if (cart.open) closeCart.focus({ preventScroll: true });
  else ratingFilter.focus({ preventScroll: true });
  opener = null;
});

viewer.addEventListener('keydown', event => {
  if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
    event.preventDefault();
    renderPhoto(current + (event.key === 'ArrowLeft' ? -1 : 1));
  }
});

stage.addEventListener('click', event => {
  // Keyboard and assistive technology activate the stage without a pointer sequence.
  if (event.detail === 0) showViewerControls(viewerTop.hidden);
});
stage.addEventListener('keydown', event => {
  if (event.key !== 'Enter' && event.key !== ' ') return;
  event.preventDefault();
  if (!event.repeat) stage.click();
});

selectCurrent.addEventListener('click', () => togglePhoto(displayed));
byId('close-viewer').addEventListener('click', () => viewer.close());
visualViewport?.addEventListener('resize', fitViewerToViewport);
visualViewport?.addEventListener('scroll', fitViewerToViewport);
window.addEventListener('resize', fitViewerToViewport);
previous.addEventListener('click', () => renderPhoto(current - 1));
next.addEventListener('click', () => renderPhoto(current + 1));
openCart.addEventListener('click', () => showCart(openCart));
byId('dock-cart').addEventListener('click', event => showCart(event.currentTarget));
closeCart.addEventListener('click', () => cart.close());
cart.addEventListener('close', () => {
  renderDownload();
  (selected.size === 0 ? openCart : cartOpener).focus({ preventScroll: true });
  cartOpener = null;
});
cartAll.addEventListener('click', () => {
  changeCart(() => filteredItems.forEach(addPhoto));
  cartDownload.focus({ preventScroll: true });
});
cartClear.addEventListener('click', () => {
  changeCart(() => { selected.clear(); withdrawn.clear(); });
  cartAll.focus({ preventScroll: true });
});
cartMore.addEventListener('click', () => {
  const first = cartLimit;
  cartLimit += CART_BATCH_SIZE;
  renderCart();
  cartItems.children[first].querySelector('button').focus();
});
ratingFilter.addEventListener('change', () => renderGallery(PHOTO_BATCH_SIZE));
formatFilter.addEventListener('change', () => renderGallery(PHOTO_BATCH_SIZE));
addRated.addEventListener('click', () => {
  changeCart(() => filteredItems.forEach(addPhoto));
  announce(`已将筛选出的 ${filteredItems.length} 张照片加入清单。`);
});
for (const button of versions.children) {
  button.addEventListener('click', () => {
    setVersion(button.dataset.version);
    renderGallery(PHOTO_BATCH_SIZE);
  });
}

function announce(message) {
  const toast = byId('toast');
  const notice = byId('cart-notice');
  const feedback = cart.open ? notice : toast;
  clearTimeout(toastTimer);
  toast.hidden = true;
  notice.hidden = true;
  feedback.textContent = message;
  feedback.hidden = false;
  toastTimer = setTimeout(() => { feedback.hidden = true; }, 5500);
}

function setText(element, value) {
  if (element.textContent !== value) element.textContent = value;
}

function renderDownload() {
  const hasItems = selected.size > 0;
  const active = archive?.active === true;
  dock.hidden = !hasItems && !archive;
  byId('dock-actions').hidden = !hasItems;
  document.body.classList.toggle('has-cart-items', hasItems);
  document.body.classList.toggle('has-download-feedback', !!archive && !cart.open);
  for (const button of [cartDownload, dockDownload]) {
    button.disabled = !hasItems || active;
    setText(button, active ? '正在打包下载…' : '打包下载');
  }

  const display = byId('download-feedback');
  display.hidden = !archive;
  if (!archive) return;
  const slot = byId(cart.open ? 'cart-download-status' : 'dock-download-status');
  if (display.parentElement !== slot) slot.append(display);
  setText(byId('download-title'), archive.title);
  setText(byId('download-detail'), archive.detail);
  const progress = byId('download-progress');
  progress.hidden = !active;
  if (archive.packed == null) progress.removeAttribute('value');
  else {
    progress.max = archive.total;
    progress.value = archive.packed;
  }
  byId('dismiss-download').hidden = active;
}

function finishDownload(title, detail) {
  if (!archive?.active) return;
  Object.assign(archive, { active: false, title, detail });
  renderDownload();
}

function formatArchiveBytes(bytes) {
  if (bytes >= 1e9) return `${(bytes / 1e9).toFixed(1)} GB`;
  if (bytes >= 1e6) return `${(bytes / 1e6).toFixed(1)} MB`;
  return `${Math.ceil(bytes / 1e3)} KB`;
}

async function pollDownload(current) {
  if (archive !== current || !current.active) return;
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 4000);
  try {
    const response = await fetch(`download-status/${current.id}`, { signal: controller.signal });
    if (response.status === 401) {
      if (archive === current) finishDownload('下载进度已暂停', '相册访问已失效，请重新打开相册。');
    } else if (response.ok) {
      const result = await response.json();
      if (archive !== current || !current.active) return;
      current.lastSeen = Date.now();
      if (result.state === 'sent') {
        finishDownload(`已发送 ${result.total} 个文件`, '请到浏览器的下载列表查看 ZIP。');
      } else if (result.state === 'failed') {
        finishDownload('ZIP 下载中断', '请确认 Wi-Fi 和分享仍在运行，再重试下载。');
      } else {
        const data = result.bytes > 0 ? ` · 已处理 ${formatArchiveBytes(result.bytes)}` : '';
        Object.assign(current, {
          title: result.packed === result.total ? '正在结束 ZIP 传输…' : '正在打包并下载…',
          detail: `已打包 ${result.packed} / ${result.total} 个文件${data}`,
          packed: result.packed,
          total: result.total
        });
        renderDownload();
      }
    }
  } catch (error) {
    // A brief connection interruption can recover on the next poll.
  } finally {
    clearTimeout(timeout);
  }
  if (archive !== current || !current.active) return;
  if (Date.now() - current.lastSeen > 15000) {
    finishDownload('暂时无法获取下载进度', '请先查看浏览器的下载列表，再决定是否重试。');
  } else {
    setTimeout(() => pollDownload(current), 1000);
  }
}

function downloadCart() {
  if (selected.size === 0 || archive?.active) return;
  const all = selected.size === items.length;
  const ids = all ? '' : Array.from(selected).join(',');
  if (!all && ids.length + selected.size * 2 > 250000) {
    announce('选择的照片较多，请分批打包下载。');
    return;
  }
  const id = Array.from(crypto.getRandomValues(new Uint8Array(16)),
    byte => byte.toString(16).padStart(2, '0')).join('');
  const current = archive = {
    id, total: selected.size, active: true, lastSeen: Date.now(), packed: null,
    title: '正在准备 ZIP…',
    detail: `共 ${selected.size} 个文件，大相册可能需要一些时间。`
  };
  renderDownload();
  const form = byId('download-form');
  form.elements.namedItem('all').value = all ? '1' : '0';
  form.elements.namedItem('photoIds').value = ids;
  form.elements.namedItem('revision').value = revision;
  form.elements.namedItem('requestId').value = id;
  form.submit();
  setTimeout(() => pollDownload(current), 350);
}

cartDownload.addEventListener('click', downloadCart);
dockDownload.addEventListener('click', downloadCart);
byId('dismiss-download').addEventListener('click', () => {
  archive = null;
  renderDownload();
  (cart.open ? (selected.size ? cartDownload : closeCart) : (selected.size ? dockDownload : openCart))
    .focus({ preventScroll: true });
});

byId('zip-download').addEventListener('load', event => {
  if (!archive?.active || archive.packed != null) return;
  try {
    const content = event.target.contentDocument;
    if (!content || content.URL === 'about:blank') return;
    const message = content.body.textContent.trim();
    if (message) finishDownload('无法开始下载', message);
  } catch (error) {
    finishDownload('下载连接中断', '请确认 Wi-Fi 和分享仍在运行，再重试下载。');
  }
});

byId('retry').addEventListener('click', loadAlbum);
loadAlbum();
setInterval(refresh, 4000);
