// With Playwright and Chromium installed, run node Tests/RulerHarness/check.cjs.
// Inject a known physical scale and a stand-in for the native close button handler.
const assert = require('node:assert/strict');
const path = require('node:path');
const { chromium } = require('playwright');

async function check(browser, width, height, deviceScaleFactor) {
  const page = await browser.newPage({ viewport: { width, height }, deviceScaleFactor, isMobile: true, hasTouch: true });
  page.setDefaultTimeout(3000);
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.route('http://localhost/ruler.*', route => route.fulfill({
    path: path.join(__dirname, '../../OBRAEssentials/Resources/Tools', path.basename(route.request().url()))
  }));
  await page.addInitScript(() => {
    window.pointsPerMillimetre = 6;
    window.webkit = { messageHandlers: { closeRuler: { postMessage: () => window.didClose = true } } };
  });
  await page.goto('http://localhost/ruler.html');
  const read = () => page.textContent('#primary');
  const tap = async text => {
    const button = page.getByRole('button', { name: text, exact: true });
    if (!await button.isVisible()) await page.locator('#expand').tap();
    await button.tap();
  };
  const drag = async (x, y, dx, dy) => {
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.move(x + dx, y + dy, { steps: 4 });
    await page.mouse.up();
  };
  const box = id => page.locator('#' + id).boundingBox();
  const full = { x: 0, y: 0, width, height };
  assert.deepEqual(await box('board'), full);
  await page.touchscreen.tap(60, 120);
  assert.equal(await read(), '20.0 mm');
  await tap('cm');
  assert.equal(await read(), '2.00 cm');
  await tap('in');
  assert.equal(await read(), '0.79 in');
  assert.equal(await page.textContent('#secondary'), '≈ 13/16 in');
  await tap('Lock');
  await page.touchscreen.tap(60, 60);
  assert.equal(await read(), '0.79 in');
  await tap('Unlock');
  await tap('mm');
  await tap('Flip zero');
  assert.equal(await read(), ((height - 120) / 6).toFixed(1) + ' mm');
  await page.touchscreen.tap(60, 1);
  assert.equal(await read(), (height / 6).toFixed(1) + ' mm');
  await tap('Flip zero');
  await page.touchscreen.tap(60, height - 1);
  assert.equal(await read(), (height / 6).toFixed(1) + ' mm');

  await tap('Double');
  await drag(60, height / 4, 0, 120 - height / 4);
  await drag(60, height - 1, 0, 301 - height);
  assert.equal(await read(), '30.0 mm');
  await tap('Flip zero');
  assert.equal(await read(), '30.0 mm');
  await tap('Flip zero');
  await tap('Single');
  await drag(60, 120, 0, -30);
  assert.equal(await read(), '15.0 mm');
  await tap('Area');
  assert.deepEqual(await box('board'), full);

  // Fit a 20 by 10 mm part by its opposite corners.
  const cx = width / 2, cy = height / 2, dx = width / 4, dy = height / 4;
  await drag(cx - dx, cy - dy, dx - 60, dy - 30);
  await drag(cx + dx, cy + dy, 60 - dx, 30 - dy);
  assert.equal(await page.textContent('#secondary'), '20.0 × 10.0 mm');
  assert.equal(await read(), '200.0 mm²');
  await tap('cm');
  assert.equal(await read(), '2.00 cm²');
  await tap('in');
  assert.equal(await read(), '0.310 in²');
  await tap('mm');
  await tap('Measurement options');
  await drag(cx, cy, 10, 20);
  assert.equal(await read(), '200.0 mm²');
  await drag(cx + 70, cy - 60, 30, 0);
  assert.equal(await read(), '250.0 mm²');
  await tap('Lock');
  await tap('Measurement options');
  await drag(cx + 100, cy - 60, -30, 0);
  assert.equal(await read(), '250.0 mm²');

  // A locked readout can still be moved out of the way.
  const grip = await box('values');
  await drag(cx, grip.y + 10, 0, 64 - grip.y);
  assert.ok((await box('panel')).y < 70);
  assert.equal(await read(), '250.0 mm²');
  await tap('Unlock');
  await tap('Calibrate');
  const card = await box('guide');
  assert.ok(Math.abs(card.height - 53.98 * 6) < 0.1);
  assert.ok(card.y + card.height < height);
  await page.selectOption('#reference', '50');
  assert.equal((await box('guide')).height, 300);
  await page.locator('#scale').fill('5');
  assert.equal((await box('guide')).height, 250);
  await tap('Cancel');
  assert.equal(await read(), '250.0 mm²');
  await tap('Calibrate');
  await page.locator('#scale').fill('5');
  await tap('Save');
  assert.equal(await read(), '360.0 mm²');
  await tap('Reset');
  await tap('Measurement options');
  await drag(cx - dx, cy - dy, 1 - dx, 1 - dy);
  await drag(cx + dx, cy + dy, dx - 1, dy - 1);
  assert.equal(await read(), (width * height / 25).toFixed(1) + ' mm²');

  await page.setViewportSize({ width: height, height: width });
  await page.waitForFunction(() => board.width === innerWidth * devicePixelRatio);
  assert.deepEqual(await box('board'), { x: 0, y: 0, width: height, height: width });
  assert.equal(await read(), (width * height / 25).toFixed(1) + ' mm²');
  await tap('Single');
  assert.equal(await read(), '18.0 mm');
  await page.touchscreen.tap(height - 1, 60);
  assert.equal(await read(), (height / 5).toFixed(1) + ' mm');
  await tap('Calibrated ✓');
  assert.equal((await box('guide')).width, 250);
  assert.ok((await box('save')).x + (await box('save')).width <= height);
  await tap('Cancel');
  await page.reload();
  await page.touchscreen.tap(120, 60);
  assert.equal(await read(), '24.0 mm');
  await tap('Close ruler');
  assert.ok(await page.evaluate(() => window.didClose));
  assert.deepEqual(errors, []);
  await page.close();
  console.log('Passed portrait and landscape', width, height, deviceScaleFactor + 'x');
}

(async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
  try {
    await check(browser, 320, 568, 2);
    await check(browser, 390, 844, 3);
    await check(browser, 440, 956, 3);
  } finally {
    await browser.close();
  }
})();
