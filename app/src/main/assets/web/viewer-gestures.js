const TAP_MOVE = 9;
const TAP_TIME = 330;
const DOUBLE_TAP_DISTANCE = 26;
const SWIPE_DISTANCE = 48;
const FIT = { scale: 1, x: 0, y: 0 };

export function attachPhotoGestures(stage, image, zoomButton, turnPage, tapPhoto) {
  const pointers = new Map();
  let ready = false;
  let fitted = null;
  let view = FIT;
  let drag = null;
  let pinch = null;
  let lastTap = null;

  function clearTap() {
    if (lastTap) clearTimeout(lastTap.timer);
    lastTap = null;
  }

  function reset() {
    ready = false;
    fitted = null;
    image.hidden = true;
    cancelGestures();
    paint(FIT);
  }

  function cancelGestures() {
    for (const id of pointers.keys()) {
      if (stage.hasPointerCapture(id)) stage.releasePointerCapture(id);
    }
    pointers.clear();
    drag = null;
    pinch = null;
    clearTap();
  }

  function measure() {
    if (!ready || !stage.clientWidth || !stage.clientHeight) return;
    const ratio = Math.min(1, stage.clientWidth / image.naturalWidth, stage.clientHeight / image.naturalHeight);
    fitted = { ratio, width: image.naturalWidth * ratio, height: image.naturalHeight * ratio };
    image.style.width = `${fitted.width}px`;
    image.style.height = `${fitted.height}px`;
    cancelGestures();
    paint(FIT);
  }

  function paint({ scale, x, y }) {
    const limitX = fitted ? Math.max(0, (fitted.width * scale - stage.clientWidth) / 2) : 0;
    const limitY = fitted ? Math.max(0, (fitted.height * scale - stage.clientHeight) / 2) : 0;
    view = { scale, x: clamp(x, -limitX, limitX), y: clamp(y, -limitY, limitY) };
    image.style.transform = `translate(-50%, -50%) translate3d(${view.x}px, ${view.y}px, 0) scale(${scale})`;
    const zoomed = scale > 1;
    stage.classList.toggle('is-zoomed', zoomed);
    zoomButton.disabled = !fitted || (!zoomed && fitted.ratio === 1);
    zoomButton.textContent = zoomed ? '适应屏幕' : '100%';
    zoomButton.title = zoomed ? '让整张照片适应屏幕' : '以 100% 显示预览图';
  }

  function point(event) {
    const box = stage.getBoundingClientRect();
    return { x: event.clientX - (box.left + box.width / 2), y: event.clientY - (box.top + box.height / 2) };
  }

  function zoomAt(requested, from, to, origin) {
    if (!fitted) return;
    const scale = clamp(requested, 1, Math.max(4, 1 / fitted.ratio));
    const change = scale / origin.scale;
    paint({ scale, x: to.x - (from.x - origin.x) * change, y: to.y - (from.y - origin.y) * change });
  }

  function toggleZoom(anchor) {
    if (!fitted) return;
    if (view.scale > 1) paint(FIT);
    else zoomAt(1 / fitted.ratio, anchor, anchor, view);
  }

  function startDrag(at, onImage, afterPinch = false) {
    drag = { start: at, origin: view, onImage, afterPinch, moved: false, startedAt: performance.now() };
  }

  function pinchPoints() {
    const [a, b] = pointers.values();
    return { center: { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 }, distance: Math.max(1, distance(a, b)) };
  }

  stage.addEventListener('pointerdown', event => {
    if (event.button !== 0 || pointers.size >= 2) return;
    const at = point(event);
    stage.setPointerCapture(event.pointerId);
    pointers.set(event.pointerId, at);
    if (pointers.size === 1) {
      startDrag(at, event.target === image);
    } else {
      pinch = { ...pinchPoints(), origin: view };
      clearTap();
      drag = null;
    }
  });

  stage.addEventListener('pointermove', event => {
    if (!pointers.has(event.pointerId)) return;
    const at = point(event);
    pointers.set(event.pointerId, at);
    if (pinch) {
      const next = pinchPoints();
      zoomAt(pinch.origin.scale * next.distance / pinch.distance, pinch.center, next.center, pinch.origin);
      return;
    }
    if (!drag.moved && distance(at, drag.start) <= TAP_MOVE) return;
    drag.moved = true;
    clearTap();
    if (drag.origin.scale > 1) {
      paint({ scale: drag.origin.scale, x: drag.origin.x + at.x - drag.start.x, y: drag.origin.y + at.y - drag.start.y });
    }
  });

  function finishPointer(event, completed) {
    if (!pointers.delete(event.pointerId)) return;
    if (pinch) {
      pinch = null;
      startDrag(pointers.values().next().value, false, true);
      return;
    }
    const ended = drag;
    drag = null;
    if (!completed || ended.afterPinch) {
      clearTap();
      return;
    }
    const at = point(event);
    const dx = at.x - ended.start.x;
    const dy = at.y - ended.start.y;
    if (event.pointerType === 'touch' && ended.origin.scale === 1
        && Math.abs(dx) >= SWIPE_DISTANCE && Math.abs(dx) > Math.abs(dy) * 1.5) {
      clearTap();
      turnPage(dx < 0 ? 1 : -1);
      return;
    }
    const now = performance.now();
    if (ended.moved || distance(at, ended.start) > TAP_MOVE || now - ended.startedAt > TAP_TIME) {
      clearTap();
    } else if (ended.onImage && lastTap?.onImage && now - lastTap.at <= TAP_TIME
        && distance(at, lastTap.point) <= DOUBLE_TAP_DISTANCE) {
      clearTap();
      toggleZoom(at);
    } else {
      if (lastTap) {
        clearTap();
        tapPhoto();
      }
      lastTap = { at: now, point: at, onImage: ended.onImage, timer: setTimeout(() => {
        lastTap = null;
        tapPhoto();
      }, TAP_TIME) };
    }
  }

  stage.addEventListener('pointerup', event => finishPointer(event, true));
  stage.addEventListener('pointercancel', event => finishPointer(event, false));
  stage.addEventListener('lostpointercapture', event => finishPointer(event, false));
  image.addEventListener('load', () => {
    ready = true;
    image.hidden = false;
    measure();
  });
  zoomButton.addEventListener('click', () => toggleZoom({ x: 0, y: 0 }));
  new ResizeObserver(measure).observe(stage);
  return reset;
}

function distance(a, b) {
  return Math.hypot(a.x - b.x, a.y - b.y);
}

function clamp(value, min, max) {
  return Math.max(min, Math.min(max, value));
}
