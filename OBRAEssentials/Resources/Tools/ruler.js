'use strict';

const byId = id => document.getElementById(id);
const board = byId('board');
const ctx = board.getContext('2d');
const accent = '#ff781f';
const estimate = window.pointsPerMillimetre || 460 / (3 * 25.4);
const storageKey = 'obra.ruler.' + screen.width + '.' + estimate.toFixed(3);
const slider = byId('scale');
let scale = estimate;
try {
  const saved = Number(localStorage.getItem(storageKey));
  if (saved >= +slider.min && saved <= +slider.max) scale = saved;
} catch { /* Measurements still work without storage. */ }

// Store the overlay in viewport points. Switching units or calibrating must never
// move the lines away from the edges of a part already resting on the display.
const mmPerUnit = { mm: 1, cm: 10, in: 25.4 };
let unit = 'mm';
let area = false;
let locked = false;
let width, height, cursor, rect, drag;
const inset = 12;
const clamp = (v, min, max) => Math.max(min, Math.min(v, max));

function line(x1, y1, x2, y2, colour, weight = 1) {
  ctx.strokeStyle = colour;
  ctx.lineWidth = weight;
  ctx.beginPath();
  ctx.moveTo(x1, y1);
  ctx.lineTo(x2, y2);
  ctx.stroke();
}

function drawScale(horizontal, opposite = false) {
  const limit = horizontal ? width : height;
  const imperial = unit === 'in';
  const interval = imperial ? scale * 25.4 / 16 : scale;
  const major = imperial ? 16 : 10;
  ctx.fillStyle = '#e8e9ef';
  ctx.font = '600 12px system-ui';
  ctx.textBaseline = 'middle';
  ctx.textAlign = horizontal ? 'center' : opposite ? 'right' : 'left';
  for (let i = 0; i * interval <= limit; i++) {
    const p = i * interval;
    const whole = i % major === 0;
    const half = i % (major / 2) === 0;
    const tick = whole ? 21 : half ? 15 : imperial && i % 4 === 0 ? 11 : 7;
    const colour = whole ? '#f4f5f7' : '#a6a7af';
    if (horizontal) {
      line(p, -inset, p, tick - inset, colour);
    } else {
      const x = opposite ? width + inset : -inset;
      line(x, p, x + (opposite ? -tick : tick), p, colour);
    }
    if (!whole && !(imperial && half)) continue;
    if (horizontal && (i === 0 || width - p < 2)) continue;
    const label = String(imperial ? i / 16 : unit === 'cm' ? i / 10 : i);
    if (horizontal) ctx.fillText(label, p, 20);
    else ctx.fillText(label, opposite ? width - 15 : 15, p);
  }
}

function draw() {
  if (!rect) return;
  ctx.clearRect(-inset, -inset, width + 2 * inset, height + 2 * inset);
  const grid = scale * (unit === 'in' ? 12.7 : 10);
  for (let y = 0; y <= height; y += grid) line(0, y, width, y, '#2c2d34');
  if (area) {
    for (let x = 0; x <= width; x += grid) line(x, 0, x, height, '#2c2d34');
  }
  if (!area) line(40, 0, width - 40, 0, '#f5f5f7');
  drawScale(false);
  if (area) drawScale(true);
  else drawScale(false, true);

  const pointsPerUnit = scale * mmPerUnit[unit];
  const digits = unit === 'mm' ? 1 : 2;
  if (area) {
    const { left, right, top, bottom } = rect;
    const w = (right - left) / pointsPerUnit;
    const h = (bottom - top) / pointsPerUnit;
    byId('sides').textContent = w.toFixed(digits) + ' × ' + h.toFixed(digits) + ' ' + unit;
    byId('primary').textContent = (w * h).toFixed(unit === 'mm' ? 1 : unit === 'cm' ? 2 : 3) + ' ' + unit + '²';

    ctx.setLineDash([4, 4]);
    for (const x of [left, right]) line(x, 0, x, height, '#ff994eaa');
    for (const y of [top, bottom]) line(0, y, width, y, '#ff994eaa');
    ctx.setLineDash([]);
    ctx.fillStyle = '#ff781f20';
    ctx.fillRect(left, top, right - left, bottom - top);
    ctx.strokeStyle = accent;
    ctx.lineWidth = 1.5;
    ctx.strokeRect(left, top, right - left, bottom - top);
    if (!locked) {
      for (const x of [left, right]) {
        for (const y of [top, bottom]) {
          ctx.beginPath();
          ctx.arc(x, y, 6, 0, Math.PI * 2);
          ctx.fillStyle = '#18191e';
          ctx.fill();
          ctx.stroke();
        }
      }
    }
  } else {
    byId('primary').textContent = (cursor / pointsPerUnit).toFixed(digits) + ' ' + unit;
    line(-inset, cursor, width + inset, cursor, accent, 1.5);
    if (!locked) line(width / 2 - 16, cursor, width / 2 + 16, cursor, accent, 5);
  }
}

function update() {
  document.body.classList.toggle('length', !area);
  byId('length').setAttribute('aria-pressed', !area);
  byId('area').setAttribute('aria-pressed', area);
  byId('quantity').textContent = area ? 'AREA' : 'LENGTH';
  byId('lock').textContent = locked ? 'Unlock' : 'Lock';
  byId('lock').setAttribute('aria-pressed', locked);
  byId('reset').disabled = byId('calibrate').disabled = locked;
  byId('calibrate').textContent = scale === estimate ? 'Calibrate' : 'Calibrated ✓';
  byId('hint').textContent = locked ? 'Measurement locked. Tap Unlock to adjust.'
    : area ? 'Drag guides to fit the part. Drag inside to move.'
    : 'Align one end with 0. Drag the line to the other end.';
  draw();
}

function reset() {
  drag = null;
  if (!rect || !area) cursor = height / 2;
  if (!rect || area) rect = { left: width / 4, right: width * .75, top: height / 4, bottom: height * .75 };
  update();
}

function resize() {
  const bounds = board.getBoundingClientRect();
  if (bounds.width <= 2 * inset || bounds.height <= 2 * inset) return;
  width = bounds.width - 2 * inset;
  height = bounds.height - 2 * inset;
  board.width = Math.round(bounds.width * devicePixelRatio);
  board.height = Math.round(bounds.height * devicePixelRatio);
  ctx.setTransform(board.width / bounds.width, 0, 0, board.height / bounds.height, 0, 0);
  ctx.translate(inset, inset);
  if (!rect) return reset();
  cursor = Math.min(cursor, height);
  rect.right = Math.min(rect.right, width);
  rect.bottom = Math.min(rect.bottom, height);
  rect.left = Math.min(rect.left, rect.right - 1);
  rect.top = Math.min(rect.top, rect.bottom - 1);
  draw();
}

// The dashed extensions are draggable even when the object hides the corners.
function position(event) {
  const bounds = board.getBoundingClientRect();
  return { x: event.clientX - bounds.left - inset, y: event.clientY - bounds.top - inset };
}

board.onpointerdown = event => {
  if (locked || !rect || !event.isPrimary || drag) return;
  const { x, y } = position(event);
  board.setPointerCapture(event.pointerId);
  if (!area) {
    drag = { id: event.pointerId };
    cursor = clamp(y, 0, height);
    draw();
    return;
  }
  const { left, right, top, bottom } = rect;
  const side = Math.abs(x - left) < Math.abs(x - right) ? 'left' : 'right';
  const end = Math.abs(y - top) < Math.abs(y - bottom) ? 'top' : 'bottom';
  const nearX = Math.abs(x - rect[side]) <= 22;
  const nearY = Math.abs(y - rect[end]) <= 22;
  if (!nearX && !nearY && (x < left || x > right || y < top || y > bottom)) return;
  drag = { id: event.pointerId, x, y, start: { ...rect }, side: nearX && side, end: nearY && end };
};

board.onpointermove = event => {
  if (!drag || event.pointerId !== drag.id) return;
  const { x, y } = position(event);
  if (!area) {
    cursor = clamp(y, 0, height);
  } else {
    const { start, side, end } = drag;
    const dx = x - drag.x, dy = y - drag.y;
    if (!side && !end) {
      const mx = clamp(dx, -start.left, width - start.right);
      const my = clamp(dy, -start.top, height - start.bottom);
      rect = { left: start.left + mx, right: start.right + mx, top: start.top + my, bottom: start.bottom + my };
    }
    if (side === 'left') rect.left = clamp(start.left + dx, 0, start.right - 1);
    if (side === 'right') rect.right = clamp(start.right + dx, start.left + 1, width);
    if (end === 'top') rect.top = clamp(start.top + dy, 0, start.bottom - 1);
    if (end === 'bottom') rect.bottom = clamp(start.bottom + dy, start.top + 1, height);
  }
  draw();
};
board.onpointerup = board.onpointercancel = board.onlostpointercapture = event => {
  if (drag && event.pointerId === drag.id) drag = null;
};

byId('length').onclick = byId('area').onclick = event => {
  const next = event.currentTarget.id === 'area';
  if (next === area) return;
  area = next;
  locked = false;
  drag = null;
  update();
};
for (const button of byId('units').children) {
  button.onclick = () => {
    unit = button.textContent;
    for (const choice of byId('units').children) choice.setAttribute('aria-pressed', choice === button);
    draw();
  };
}
byId('reset').onclick = reset;
byId('lock').onclick = () => { drag = null; locked = !locked; update(); };

const dialog = byId('calibration');
function preview() {
  byId('guide').style.height = (+byId('reference').value * +slider.value) + 'px';
}
byId('calibrate').onclick = () => {
  slider.value = scale;
  preview();
  dialog.showModal();
  dialog.scrollTop = 0;
};
slider.oninput = byId('reference').onchange = preview;
byId('shorter').onclick = () => { slider.stepDown(10); preview(); };
byId('longer').onclick = () => { slider.stepUp(10); preview(); };
byId('defaultScale').onclick = () => { slider.value = estimate; preview(); };
byId('cancel').onclick = () => dialog.close();
byId('save').onclick = () => {
  scale = +slider.value === Number(estimate.toFixed(3)) ? estimate : +slider.value;
  try { localStorage.setItem(storageKey, String(scale)); } catch { /* current session only */ }
  dialog.close();
  update();
};

new ResizeObserver(resize).observe(board);
resize();
