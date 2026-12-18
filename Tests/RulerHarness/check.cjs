// With Playwright and Chromium installed, run node Tests/RulerHarness/check.cjs.
// Use the bundled files with no server or network. Inject a known screen scale
// just as the app does, so these checks don't depend on the test machine's DPI.
const assert = require('node:assert/strict');
const path = require('node:path');
const { chromium } = require('playwright');

async function check(browser, width, height, deviceScaleFactor) {
  const page = await browser.newPage({ viewport: { width, height }, deviceScaleFactor, isMobile: true, hasTouch: true });
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.route('http://localhost/ruler.*', route => route.fulfill({
    path: path.join(__dirname, '../../OBRAEssentials/Resources/Tools', path.basename(route.request().url()))
  }));
  await page.addInitScript(() => { window.pointsPerMillimetre = 6; });
  await page.goto('http://localhost/ruler.html');
  const read = () => page.textContent('#primary');
  const tap = text => page.getByRole('button', { name: text, exact: true }).tap();
  const drag = async (x, y, dx, dy) => {
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.move(x + dx, y + dy, { steps: 4 });
    await page.mouse.up();
  };

  const surface = await page.locator('canvas').boundingBox();
  const cx = surface.x + surface.width / 2, cy = surface.y + surface.height / 2;
  const top = surface.y + 12;
  await page.touchscreen.tap(cx, top + 120);
  assert.equal(await read(), '20.0 mm');
  await tap('cm');
  assert.equal(await read(), '2.00 cm');
  await tap('in');
  assert.equal(await read(), '0.79 in');
  await tap('Lock');
  await page.touchscreen.tap(cx, top + 60);
  assert.equal(await read(), '0.79 in');
  await tap('Unlock');
  await tap('mm');
  await drag(cx, top + 120, 0, -30);
  assert.equal(await read(), '15.0 mm');
  await tap('Area');

  // Fit a 20 by 10 mm part by its opposite corners.
  const dx = (surface.width - 24) / 4, dy = (surface.height - 24) / 4;
  await drag(cx - dx, cy - dy, dx - 60, dy - 30);
  await drag(cx + dx, cy + dy, 60 - dx, 30 - dy);
  assert.equal(await page.textContent('#sides'), '20.0 × 10.0 mm');
  assert.equal(await read(), '200.0 mm²');
  await tap('cm');
  assert.equal(await read(), '2.00 cm²');
  await tap('in');
  assert.equal(await read(), '0.310 in²');
  await tap('mm');
  await drag(cx, cy, 10, 20);
  assert.equal(await read(), '200.0 mm²');
  // Use a dashed extension outside the part to adjust just its width.
  await drag(cx + 70, cy - 60, 30, 0);
  assert.equal(await read(), '250.0 mm²');
  await tap('Lock');
  await drag(cx + 100, cy - 60, -30, 0);
  assert.equal(await read(), '250.0 mm²');
  await tap('Unlock');

  await tap('Calibrate');
  const card = await page.locator('#guide').boundingBox();
  assert.ok(Math.abs(card.height - 53.98 * 6) < 0.1);
  assert.ok(card.y + card.height < height);
  await page.selectOption('#reference', '50');
  assert.equal((await page.locator('#guide').boundingBox()).height, 300);
  await page.locator('#scale').fill('5');
  assert.equal((await page.locator('#guide').boundingBox()).height, 250);
  await tap('Cancel');
  assert.equal(await read(), '250.0 mm²');
  await tap('Calibrate');
  await page.locator('#scale').fill('5');
  await tap('Save');
  assert.equal(await read(), '360.0 mm²');
  await tap('Reset');
  assert.notEqual(await read(), '360.0 mm²');
  await tap('Length');
  assert.equal(await read(), '18.0 mm');
  assert.equal(await page.evaluate(() => document.body.scrollWidth), width);
  await page.reload();
  await page.touchscreen.tap(cx, top + 120);
  assert.equal(await read(), '24.0 mm');
  assert.deepEqual(errors, []);
  await page.close();
  console.log('Passed', width, height, deviceScaleFactor + 'x');
}

(async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
  try {
    await check(browser, 320, 464, 2);
    await check(browser, 390, 705, 3);
    await check(browser, 440, 820, 3);
  } finally {
    await browser.close();
  }
})();
