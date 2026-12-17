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
const cartItems = byId('cart-items');
const cartMore = byId('cart-more');
const cartAll = byId('cart-all');
const cartClear = byId('cart-clear');
const cartDownload = byId('cart-download');
const viewer = byId('viewer');
const visualViewport = window.visualViewport;
const large = byId('large-photo');
const previous = byId('previous');
const next = byId('next');
const selectCurrent = byId('select-current');
const selected = new Set();
const tiles = new Map();
const photoIndexes = new Map();
const PHOTO_BATCH_SIZE = 96;
const CART_BATCH_SIZE = 60;
const cartStorageKey = `photoshare.cart:${location.pathname}`;
const dateFormat = new Intl.DateTimeFormat('zh-CN', { year: 'numeric', month: 'long', day: 'numeric' });

let items = [];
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

const resetPhotoView = attachPhotoGestures(byId('stage'), large, byId('viewer-zoom'),
  offset => renderPhoto(current + offset));
const photoObserver = new IntersectionObserver(entries => {
  if (!album.hidden && entries.some(entry => entry.isIntersecting)) appendBatch();
}, { rootMargin: '0px 0px 640px 0px' });

function screen(visible) {
  for (const panel of [loading, unavailable, unlock, album]) panel.hidden = panel !== visible;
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
  } catch (error) {
    screen(unavailable);
  }
}

function applyAlbum(data, initial) {
  const visible = Math.max(PHOTO_BATCH_SIZE, rendered);
  const scroll = window.scrollY;
  revision = data.revision ?? '';
  items = data.photos;
  photoIndexes.clear();
  items.forEach((photo, index) => photoIndexes.set(photo.id, index));
  tiles.clear();
  photos.replaceChildren();
  lastGroup = null;
  lastDate = '';
  rendered = 0;
  byId('album-title').textContent = data.name;
  document.title = `${data.name} · 近享相册`;
  byId('album-count').textContent = `${items.length} 张照片`;
  byId('empty').hidden = items.length > 0;
  openCart.hidden = items.length === 0;
  if (initial) restoreCart();
  else pruneCart();
  updateCart();
  appendBatch(visible);
  if (!initial && scroll > 0) window.scrollTo(0, scroll);
}

async function refreshAlbum() {
  if (refreshing || album.hidden || document.hidden || viewer.open || cart.open) return;
  refreshing = true;
  try {
    const response = await fetch(`photos?rev=${encodeURIComponent(revision)}`);
    if (response.status !== 200) return;
    const data = await response.json();
    if (!viewer.open && !cart.open && !album.hidden) applyAlbum(data, false);
  } catch (error) {
    // A momentary loss of the local network leaves the existing gallery readable.
  } finally {
    refreshing = false;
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
  const limit = Math.min(rendered + batch, items.length);
  while (rendered < limit) {
    const index = rendered++;
    const item = items[index];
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
  photosEnd.hidden = rendered === items.length;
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
  preview.addEventListener('click', () => openViewer(index, preview));

  const toggle = document.createElement('button');
  toggle.type = 'button';
  toggle.className = 'tile-toggle';
  toggle.setAttribute('aria-label', `加入清单 ${item.name}`);
  toggle.addEventListener('click', () => togglePhoto(item.id));
  tile.append(preview, toggle);
  tiles.set(item.id, toggle);
  updateTile(item.id, toggle);
  return tile;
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
      for (const id of ids) if (photoIndexes.has(id)) selected.add(id);
    }
  } catch (error) {
    // The current page can still hold a list when storage is unavailable.
  }
}

function changeCart(change) {
  change();
  saveCart();
  updateCart();
  byId('cart-status').textContent = `下载清单中有 ${selected.size} 张照片`;
}

function pruneCart() {
  const count = selected.size;
  for (const id of selected) if (!photoIndexes.has(id)) selected.delete(id);
  if (selected.size !== count) saveCart();
}

function saveCart() {
  try {
    sessionStorage.setItem(cartStorageKey, JSON.stringify(Array.from(selected)));
  } catch (error) {
    // Storage may be disabled by the browser.
  }
}

function togglePhoto(id) {
  changeCart(() => {
    if (selected.has(id)) selected.delete(id);
    else selected.add(id);
  });
}

function updateTile(id, toggle) {
  const added = selected.has(id);
  toggle.setAttribute('aria-pressed', String(added));
  toggle.title = added ? '从下载清单移除' : '加入下载清单';
}

function updateCart() {
  const count = selected.size;
  const badge = byId('cart-badge');
  badge.textContent = count;
  badge.hidden = count === 0;
  byId('dock-count').textContent = `${count} 张`;
  dock.hidden = count === 0;
  document.body.classList.toggle('has-cart-items', count > 0);
  for (const [id, toggle] of tiles) updateTile(id, toggle);
  updateViewerAction();
  if (cart.open) renderCart();
}

function updateViewerAction() {
  if (current >= 0) {
    const added = selected.has(items[current].id);
    selectCurrent.classList.toggle('is-added', added);
    selectCurrent.textContent = added ? '移出清单' : '加入清单';
  }
}

function renderCart() {
  const count = selected.size;
  byId('cart-count').textContent = `${count} 张照片`;
  byId('cart-empty').hidden = count > 0;
  cartAll.disabled = count === items.length;
  cartClear.disabled = count === 0;
  cartDownload.disabled = count === 0;
  cartMore.hidden = count <= cartLimit;

  const rows = document.createDocumentFragment();
  for (const id of selected) {
    if (rows.childElementCount >= cartLimit) break;
    const index = photoIndexes.get(id);
    rows.append(cartRow(items[index], index));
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
  name.textContent = photo.name;
  preview.append(thumbnail(photo), name);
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

function showCart(button) {
  cartOpener = button;
  cartLimit = CART_BATCH_SIZE;
  byId('cart-notice').hidden = true;
  renderCart();
  cart.showModal();
  byId('cart-body').scrollTop = 0;
}

function openViewer(index, tile) {
  opener = tile;
  renderPhoto(index);
  viewer.showModal();
  fitViewerToViewport();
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

function renderPhoto(index) {
  if (index < 0 || index >= items.length) return;
  current = index;
  const photo = items[index];
  byId('photo-position').textContent = `${index + 1} / ${items.length}`;
  byId('photo-name').textContent = photo.name;
  const original = byId('original');
  original.href = `original/${photo.id}`;
  original.download = photo.name;
  resetPhotoView();
  large.alt = photo.name;
  large.src = `preview/${photo.id}`;
  byId('photo-error').hidden = true;
  previous.disabled = index === 0;
  next.disabled = index === items.length - 1;
  updateViewerAction();
}

large.addEventListener('error', () => {
  resetPhotoView();
  byId('photo-error').hidden = false;
});

viewer.addEventListener('close', () => {
  current = -1;
  resetPhotoView();
  large.removeAttribute('src');
  if (opener && opener.isConnected) opener.focus({ preventScroll: true });
  else if (cart.open) closeCart.focus({ preventScroll: true });
  opener = null;
});

viewer.addEventListener('keydown', event => {
  if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
    event.preventDefault();
    renderPhoto(current + (event.key === 'ArrowLeft' ? -1 : 1));
  }
});

selectCurrent.addEventListener('click', () => togglePhoto(items[current].id));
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
  (selected.size === 0 ? openCart : cartOpener).focus({ preventScroll: true });
  cartOpener = null;
});
cartAll.addEventListener('click', () => {
  changeCart(() => {
    for (const photo of items) selected.add(photo.id);
  });
  cartDownload.focus({ preventScroll: true });
});
cartClear.addEventListener('click', () => {
  changeCart(() => selected.clear());
  cartAll.focus({ preventScroll: true });
});
cartMore.addEventListener('click', () => {
  const first = cartLimit;
  cartLimit += CART_BATCH_SIZE;
  renderCart();
  cartItems.children[first].querySelector('button').focus();
});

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

function downloadCart() {
  if (selected.size === 0) return;
  const form = byId('download-form');
  const ids = Array.from(selected).join(',');
  const needsAll = ids.length + selected.size * 2 > 250000;
  const all = needsAll && selected.size === items.length;
  if (needsAll && !all) {
    announce('选择的照片较多，请分批打包下载。');
    return;
  }
  form.elements.namedItem('all').value = all ? '1' : '0';
  form.elements.namedItem('photoIds').value = all ? '' : ids;
  form.elements.namedItem('revision').value = revision;
  form.submit();
  announce('正在打包，请查看浏览器的下载列表。');
}

cartDownload.addEventListener('click', downloadCart);
byId('dock-download').addEventListener('click', downloadCart);

byId('zip-download').addEventListener('load', event => {
  try {
    const content = event.target.contentDocument;
    if (!content || content.URL === 'about:blank') return;
    const message = content.body.textContent.trim();
    if (message) announce(message);
  } catch (error) {
    announce('下载连接中断，请重试。');
  }
});

byId('retry').addEventListener('click', loadAlbum);
loadAlbum();
setInterval(refreshAlbum, 4000);
