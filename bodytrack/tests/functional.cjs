// Functional checks for the built web app against a fake camera.
// usage: node functional.cjs <base url> <fake camera video> [screenshot dir]
const { chromium, devices } = require('playwright');
const [base, video, shotDir] = process.argv.slice(2);

const results = [];
const check = (name, ok, detail = '') => results.push(`${ok ? 'PASS' : 'FAIL'} ${name}${detail ? ` — ${detail}` : ''}`);
const text = (page, id) => page.textContent(`#${id}`);

async function waitLive(page) {
  await page.waitForFunction(() => /FPS/.test(document.getElementById('fps').textContent), null, { timeout: 90000 });
}

(async () => {
  const browser = await chromium.launch({
    args: [
      '--use-fake-device-for-media-stream',
      '--use-fake-ui-for-media-stream',
      `--use-file-for-fake-video-capture=${video}`,
    ],
  });
  const errors = [];
  const watch = (page) => {
    page.on('pageerror', (e) => errors.push(e.message));
    page.on('console', (m) => {
      if (m.type() === 'error' && !/XNNPACK/.test(m.text())) errors.push(m.text());
    });
  };

  // Desktop
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
  watch(page);
  await page.goto(base);
  await page.waitForTimeout(500);
  check('demo shows 55 points', (await text(page, 'landmarks')) === '55 / 55', await text(page, 'landmarks'));
  await page.click('label:has(#extra-points)');
  check('extra points off → 33', (await text(page, 'landmarks')) === '33 / 33', await text(page, 'landmarks'));
  await page.click('label:has(#extra-points)');

  await page.click('#camera-button');
  await waitLive(page);
  await page.waitForTimeout(1500);
  check('live, direct path', /DIRECT/.test(await text(page, 'engine')), await text(page, 'engine'));
  check('live tracking finds body', /^5\d \/ 55$/.test(await text(page, 'landmarks')), await text(page, 'landmarks'));

  await page.selectOption('#model', 'lite');
  await page.waitForFunction(() => /LITE/.test(document.getElementById('engine').textContent), null, { timeout: 60000 });
  await page.waitForTimeout(2500);
  check('switch to lite while live', /LITE/.test(await text(page, 'engine')) && /^5\d \/ 55$/.test(await text(page, 'landmarks')),
    `${await text(page, 'engine')} ${await text(page, 'landmarks')} ${await text(page, 'fps')}`);
  check('feed label back to live', (await text(page, 'feed-label')) === 'Live camera', await text(page, 'feed-label'));

  for (const level of ['off', 'strong', 'light']) {
    await page.selectOption('#smoothing', level);
    await page.waitForTimeout(800);
    check(`smoothing ${level}`, /^5\d \/ 55$/.test(await text(page, 'landmarks')), await text(page, 'landmarks'));
  }
  await page.click('label:has(#mirror)');
  await page.waitForTimeout(400);
  if (shotDir) await page.screenshot({ path: `${shotDir}/live-mirrored.png` });
  await page.click('label:has(#mirror)');

  await page.click('#fullscreen-button');
  await page.waitForTimeout(800);
  if (shotDir) await page.screenshot({ path: `${shotDir}/fullscreen.png` });
  await page.keyboard.press('Escape');
  await page.waitForTimeout(400);

  await page.evaluate(() => window.dispatchEvent(new Event('handtrack:background')));
  await page.waitForTimeout(300);
  check('background event stops camera', (await text(page, 'feed-label')) === 'Demo mode', await text(page, 'feed-label'));

  await page.reload();
  await page.waitForTimeout(500);
  check('settings persist (model)', (await page.inputValue('#model')) === 'lite', await page.inputValue('#model'));
  await page.selectOption('#model', 'full');

  // Fallback path
  await page.goto(`${base}?pipeline=video`);
  await page.click('#camera-button');
  await waitLive(page);
  await page.waitForTimeout(2000);
  check('fallback video path tracks', /VIDEO/.test(await text(page, 'engine')) && /^5\d \/ 55$/.test(await text(page, 'landmarks')),
    `${await text(page, 'engine')} ${await text(page, 'landmarks')} ${await text(page, 'fps')}`);
  await page.click('#camera-button');
  await page.waitForTimeout(300);
  check('stop camera → demo', (await text(page, 'feed-label')) === 'Demo mode');

  // Phone-sized
  const phone = await browser.newPage({ ...devices['Pixel 7'] });
  watch(phone);
  await phone.goto(base);
  await phone.click('#camera-button');
  await waitLive(phone);
  await phone.waitForTimeout(2000);
  check('phone viewport tracks', /^5\d \/ 55$/.test(await text(phone, 'landmarks')), await text(phone, 'landmarks'));
  if (shotDir) await phone.screenshot({ path: `${shotDir}/phone.png`, fullPage: true });

  check('no page errors', errors.length === 0, errors.slice(0, 3).join(' | '));
  console.log(results.join('\n'));
  await browser.close();
})().catch((e) => {
  console.log(results.join('\n'));
  console.log('CRASH', e);
  process.exit(1);
});
