'use strict';

const byId = id => document.getElementById(id);
const board = byId('board');
const ctx = board.getContext('2d');
const accent = '#ff791f';
const estimate = window.pointsPerMillimetre || 460 / (3 * 25.4);
const storageKey = 'obra.ruler.' + Math.min(screen.width, screen.height) + '.' + estimate.toFixed(3);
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
let mode = 'single';
let area = false;
let reversed = false;
let landscape, span, band;
let markers = [];
let locked = false;
let width, height, rect, drag;
const clamp = (v, min, max) => Math.max(min, Math.min(v, max));

function line(x1, y1, x2, y2, colour, weight = 1) {
  ctx.strokeStyle = colour;
  ctx.lineWidth = weight;
  ctx.beginPath();
  ctx.moveTo(x1, y1);
  ctx.lineTo(x2, y2);
  ctx.stroke();
}

// The long axis runs from top to bottom in portrait and left to right in landscape.
// Positions stay in points when the zero end, orientation or units change.
function ticks(limit, render) {
  const imperial = unit === 'in';
  const interval = imperial ? scale * 25.4 / 16 : scale;
  const major = imperial ? 16 : 10;
  for (let i = 0; i * interval <= limit; i++) {
    const whole = i % major === 0;
    const half = i % (major / 2) === 0;
    const size = whole ? 1 : half ? .68 : imperial && i % 4 === 0 ? .47 : .29;
    const label = whole ? String(imperial ? i / 16 : unit === 'cm' ? i / 10 : i) : '';
    render(i * interval, size, label);
  }
}

function fraction(inches) {
  const count = Math.round(inches * 16);
  const whole = Math.floor(count / 16);
  let n = count % 16, d = 16;
  if (!n) return '≈ ' + whole + ' in';
  while (n % 2 === 0) { n /= 2; d /= 2; }
  return '≈ ' + (whole ? whole + ' ' : '') + n + '/' + d + ' in';
}

function drawLength() {
  const pair = mode === 'double';
  const zero = reversed ? span : 0;
  const a = pair ? markers[0] : zero, b = markers[1];
  const lo = Math.min(a, b), hi = Math.max(a, b);
  const distance = (hi - lo) / (scale * mmPerUnit[unit]);
  byId('primary').textContent = distance.toFixed(unit === 'mm' ? 1 : 2) + ' ' + unit;
  byId('secondary').textContent = unit === 'in' ? fraction(distance) :
    (pair ? 'Between markers' : 'From ' + (landscape ? (reversed ? 'right' : 'left') : (reversed ? 'bottom' : 'top')) + ' edge');

  const point = (pos, depth) => landscape ? [pos, depth] : [depth, pos];
  const strip = (start, extent, colour) => {
    ctx.fillStyle = colour;
    ctx.fillRect(...point(start, 0), ...point(extent, band));
  };
  strip(0, span, '#201b16');
  strip(lo, hi - lo, '#593015');
  line(...point(0, band), ...point(span, band), '#ff791f', 2);
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.font = '600 ' + Math.round(band * .15) + 'px system-ui';
  ticks(span, (distance, size, label) => {
    const p = Math.abs(zero - distance);
    const active = p >= lo && p <= hi;
    const colour = active ? '#fff6eb' : '#bab3ab';
    line(...point(p, 0), ...point(p, band * .45 * size), colour, size === 1 ? 1.5 : 1);
    if (label) {
      ctx.fillStyle = colour;
      // Keep the end labels on the glass, without shifting the ticks.
      const margin = landscape ? ctx.measureText(label).width / 2 + 5 : band * .1;
      ctx.fillText(label, ...point(clamp(p, margin, span - margin), band * .62));
    }
  });

  for (const p of pair ? markers : [b]) {
    line(...point(p, 0), ...point(p, band * .48), accent, 2);
    ctx.fillStyle = accent;
    ctx.beginPath();
    ctx.moveTo(...point(p, band * .71));
    ctx.lineTo(...point(p - 10, band - 5));
    ctx.lineTo(...point(p + 10, band - 5));
    ctx.fill();
  }
}

function drawArea() {
  const grid = scale * (unit === 'in' ? 12.7 : 10);
  for (let y = 0; y <= height; y += grid) line(0, y, width, y, '#292724');
  for (let x = 0; x <= width; x += grid) line(x, 0, x, height, '#292724');
  ctx.fillStyle = '#efebe6';
  ctx.font = '600 12px system-ui';
  ctx.textBaseline = 'middle';
  ctx.textAlign = 'center';
  ticks(width, (x, size, label) => {
    line(x, 0, x, size * 22, '#cec9c3');
    if (label && x && width - x > 14) ctx.fillText(label, x, 32);
  });
  ctx.textAlign = 'left';
  ticks(height, (y, size, label) => {
    line(0, y, size * 22, y, '#cec9c3');
    if (label && y && height - y > 10) ctx.fillText(label, 26, y);
  });

  const { left, right, top, bottom } = rect;
  const pointsPerUnit = scale * mmPerUnit[unit];
  const digits = unit === 'mm' ? 1 : 2;
  const w = (right - left) / pointsPerUnit;
  const h = (bottom - top) / pointsPerUnit;
  byId('secondary').textContent = w.toFixed(digits) + ' × ' + h.toFixed(digits) + ' ' + unit;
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
        ctx.fillStyle = '#161412';
        ctx.fill();
        ctx.stroke();
      }
    }
  }
}

function draw() {
  if (!rect) return;
  ctx.clearRect(0, 0, width, height);
  if (area) drawArea();
  else drawLength();
}

function options(open) {
  byId('expand').setAttribute('aria-expanded', open);
  byId('options').hidden = area && !open;
}

function update() {
  byId('lock').textContent = locked ? 'Unlock' : 'Lock';
  byId('lock').setAttribute('aria-pressed', locked);
  byId('reset').disabled = byId('calibrate').disabled = byId('flip').disabled = locked;
  byId('calibrate').textContent = scale === estimate ? 'Calibrate' : 'Calibrated ✓';
  byId('hint').textContent = locked ? 'Measurement locked. Tap Unlock to adjust.'
    : area ? 'Drag the guides to fit. Slide the readout up or down.'
    : mode === 'double' ? 'Drag each marker to an end of the part.'
    : 'Align one end with zero. Drag the marker to the other end.';
  draw();
}

function reset() {
  drag = null;
  if (!rect || !area) markers = [span / 4, span / 2];
  if (!rect || area) rect = { left: width / 4, right: width * .75, top: height / 4, bottom: height * .75 };
  update();
}

function resize() {
  const bounds = board.getBoundingClientRect();
  if (!bounds.width || !bounds.height) return;
  const wide = bounds.width > bounds.height;
  if (rect && wide !== landscape) {
    // Transpose before clamping to preserve the measured area on rotation.
    rect = { left: rect.top, top: rect.left, right: rect.bottom, bottom: rect.right };
  }
  drag = null;
  width = bounds.width;
  height = bounds.height;
  landscape = wide;
  span = Math.max(width, height);
  band = Math.min(width, height) * .33;
  board.width = Math.round(width * devicePixelRatio);
  board.height = Math.round(height * devicePixelRatio);
  ctx.setTransform(board.width / width, 0, 0, board.height / height, 0, 0);
  if (dialog.open) preview();
  if (!rect) return reset();
  markers = markers.map(p => Math.min(p, span));
  rect.right = Math.min(rect.right, width);
  rect.bottom = Math.min(rect.bottom, height);
  rect.left = Math.min(rect.left, rect.right - 1);
  rect.top = Math.min(rect.top, rect.bottom - 1);
  draw();
}

function position(event) {
  const bounds = board.getBoundingClientRect();
  return { x: event.clientX - bounds.left, y: event.clientY - bounds.top };
}

// The last few points at the glass edge can be hard to touch directly.
function edge(p, limit) {
  return p < 3 ? 0 : p > limit - 3 ? limit : p;
}

function moveMarker(x, y) {
  markers[drag.index] = edge(landscape ? x : y, span);
}

board.onpointerdown = event => {
  if (locked || !rect || !event.isPrimary || drag) return;
  const { x, y } = position(event);
  board.setPointerCapture(event.pointerId);
  if (!area) {
    const p = landscape ? x : y;
    const first = mode === 'double' && Math.abs(p - markers[0]) < Math.abs(p - markers[1]);
    drag = { id: event.pointerId, index: first ? 0 : 1 };
    moveMarker(x, y);
    draw();
    return;
  }
  options(false);
  // Dashed extensions remain draggable when a part covers the corners.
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
    moveMarker(x, y);
  } else {
    const { start, side, end } = drag;
    const dx = x - drag.x, dy = y - drag.y;
    if (!side && !end) {
      const mx = clamp(dx, -start.left, width - start.right);
      const my = clamp(dy, -start.top, height - start.bottom);
      rect = { left: start.left + mx, right: start.right + mx, top: start.top + my, bottom: start.bottom + my };
    }
    if (side === 'left') rect.left = clamp(edge(start.left + dx, width), 0, start.right - 1);
    if (side === 'right') rect.right = clamp(edge(start.right + dx, width), start.left + 1, width);
    if (end === 'top') rect.top = clamp(edge(start.top + dy, height), 0, start.bottom - 1);
    if (end === 'bottom') rect.bottom = clamp(edge(start.bottom + dy, height), start.top + 1, height);
  }
  draw();
};
board.onpointerup = board.onpointercancel = board.onlostpointercapture = event => {
  if (drag && event.pointerId === drag.id) drag = null;
};

for (const id of ['single', 'double', 'area']) {
  byId(id).onclick = () => {
    if (id === mode) return;
    mode = id;
    area = mode === 'area';
    document.body.className = area ? 'area' : 'length';
    for (const choice of ['single', 'double', 'area']) byId(choice).setAttribute('aria-pressed', choice === mode);
    locked = false;
    drag = null;
    options(false);
    update();
  };
}
for (const button of byId('units').children) {
  button.onclick = () => {
    unit = button.textContent;
    for (const choice of byId('units').children) choice.setAttribute('aria-pressed', choice === button);
    draw();
  };
}
byId('reset').onclick = reset;
byId('flip').onclick = () => { reversed = !reversed; draw(); };
byId('lock').onclick = () => { drag = null; locked = !locked; update(); };
byId('expand').onclick = () => options(byId('options').hidden);
const closeRuler = window.webkit?.messageHandlers?.closeRuler;
if (closeRuler) {
  byId('close').hidden = false;
  byId('close').onclick = () => closeRuler.postMessage('close');
}

const values = byId('values'), panel = byId('panel'), rail = byId('rail');
let grip;
values.onpointerdown = event => {
  if (!area || !event.isPrimary) return;
  grip = event.clientY - panel.getBoundingClientRect().top;
  values.setPointerCapture(event.pointerId);
};
values.onpointermove = event => {
  if (!values.hasPointerCapture(event.pointerId)) return;
  const space = rail.clientHeight - panel.offsetHeight;
  if (space <= 0) return;
  const top = event.clientY - grip - rail.getBoundingClientRect().top;
  panel.style.setProperty('--position', clamp(top / space, 0, 1) * 100 + '%');
};

const dialog = byId('calibration');
function preview() {
  byId('guide').style[landscape ? 'height' : 'width'] = '';
  byId('guide').style[landscape ? 'width' : 'height'] = (+byId('reference').value * +slider.value) + 'px';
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
