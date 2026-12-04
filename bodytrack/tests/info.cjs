// The information features live, against a fake camera: reads the light,
// speed and people-seen stats and the person panel, taps the rightmost person
// (the panel should follow them), turns trails on and takes a screenshot.
// Prints how many people were drawn on average.
// usage: node info.cjs <scene.mjpeg> <url> [people] [seconds] [shot.png]
const { chromium } = require('playwright');
const [video, url, people = '6', secondsArg = '10', shot] = process.argv.slice(2);

(async () => {
  const browser = await chromium.launch({
    args: [
      '--use-fake-device-for-media-stream',
      '--use-fake-ui-for-media-stream',
      `--use-file-for-fake-video-capture=${video}`,
      '--autoplay-policy=no-user-gesture-required',
      '--enable-unsafe-swiftshader',
      '--enable-unsafe-webgpu',
    ],
  });
  const page = await browser.newPage({ viewport: { width: 1280, height: 1100 }, deviceScaleFactor: 1 });
  const errors = [];
  page.on('console', (m) => {
    if (m.type() === 'error' && !/\[W:onnxruntime/.test(m.text())) errors.push(m.text());
    if (m.type() === 'warning') console.error('warn:', m.text());
  });
  page.on('pageerror', (e) => errors.push(e.message));
  await page.goto(`${url}${url.includes('?') ? '&' : '?'}debug=1`);
  await page.selectOption('#people', people);
  await page.check('#trails');
  await page.click('#camera-button');
  await page.waitForFunction(() => /FPS/.test(document.getElementById('fps')?.textContent ?? ''), null, { timeout: 180000 });
  await page.waitForTimeout(3000);
  const drawn = [];
  const until = Date.now() + Number(secondsArg) * 1000;
  while (Date.now() < until) {
    drawn.push(await page.evaluate(() => (window.bodytrackPeople ?? []).length));
    await page.waitForTimeout(100);
  }
  // Tap the person drawn furthest right.
  const target = await page.evaluate(() => {
    const people = window.bodytrackPeople ?? [];
    if (!people.length) return null;
    const p = people.reduce((a, b) => (b.x > a.x ? b : a));
    const vf = document.getElementById('viewfinder').getBoundingClientRect();
    const v = document.getElementById('camera-video');
    const k = Math.min(vf.width / v.videoWidth, vf.height / v.videoHeight);
    const left = (vf.width - v.videoWidth * k) / 2, top = (vf.height - v.videoHeight * k) / 2;
    return { label: p.label, id: p.id, x: vf.left + left + p.x * v.videoWidth * k, y: vf.top + top + p.y * v.videoHeight * k };
  });
  if (target) await page.mouse.click(target.x, target.y);
  const followedId = await page.evaluate(() => window.bodytrackFollowed);
  await page.waitForTimeout(700);
  const read = () =>
    page.evaluate(() => {
      const t = (id) => document.getElementById(id)?.textContent.trim();
      return {
        fps: t('fps'), model: t('infer'), latency: t('latency'), camera: t('camera-fps'), engine: t('engine'),
        resolution: t('resolution'), light: t('light'), topSpeed: t('top-speed'), seen: t('people-seen'),
        person: t('person-name'),
        joints: Object.fromEntries([...document.querySelectorAll('#joints div')].map((d) => [d.querySelector('dt').textContent, d.querySelector('dd').textContent])),
        torchHidden: document.getElementById('torch-button').hidden,
      };
    });
  const info = await read();
  if (shot) await page.screenshot({ path: shot });
  await browser.close();
  const mean = drawn.reduce((s, v) => s + v, 0) / Math.max(1, drawn.length);
  console.log(JSON.stringify({ tapped: target?.label, tappedId: target?.id, followedId, drawnMean: Number(mean.toFixed(2)), drawnMax: Math.max(...drawn), ...info, errors }, null, 1));
})();
