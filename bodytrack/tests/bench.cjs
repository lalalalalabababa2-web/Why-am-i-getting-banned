// Runs old and new builds against a fake camera and reads their on-page stats.
// usage: node bench.cjs <video file> <label> <url> [setup json] [seconds]
const { chromium } = require('playwright');

const [video, label, url, setupJson = '{}', secondsArg = '8'] = process.argv.slice(2);
const setup = JSON.parse(setupJson);
const seconds = Number(secondsArg);

(async () => {
  const browser = await chromium.launch({
    args: [
      '--use-fake-device-for-media-stream',
      '--use-fake-ui-for-media-stream',
      `--use-file-for-fake-video-capture=${video}`,
      '--autoplay-policy=no-user-gesture-required',
      '--enable-unsafe-swiftshader',
    ],
  });
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
  const errors = [];
  page.on('console', (m) => {
    if (m.type() === 'error' || m.type() === 'warning') errors.push(`${m.type()}: ${m.text()}`);
  });
  page.on('pageerror', (e) => errors.push(`pageerror: ${e.message}`));
  await page.goto(url);
  for (const [selector, value] of Object.entries(setup)) await page.selectOption(selector, value);
  await page.click('#camera-button');
  await page.waitForFunction(() => /FPS/.test(document.getElementById('fps')?.textContent ?? ''), null, {
    timeout: 90000,
  });
  await page.waitForTimeout(1500);
  const samples = [];
  for (let i = 0; i < seconds; i++) {
    await page.waitForTimeout(1000);
    samples.push(
      await page.evaluate(() => {
        const t = (id) => document.getElementById(id)?.textContent ?? '';
        return {
          fps: parseFloat(t('fps')),
          cam: parseFloat(t('camera-fps')),
          latency: parseFloat(t('latency')),
          infer: parseFloat(t('infer')),
          points: t('landmarks'),
          engine: t('engine'),
        };
      }),
    );
  }
  const avg = (k) => {
    const v = samples.map((s) => s[k]).filter(Number.isFinite);
    return v.length ? (v.reduce((a, b) => a + b, 0) / v.length).toFixed(1) : '-';
  };
  const last = samples[samples.length - 1];
  console.log(
    JSON.stringify({
      label,
      trackingFps: avg('fps'),
      cameraFps: avg('cam'),
      latencyMs: avg('latency'),
      inferMs: avg('infer'),
      points: last.points,
      engine: last.engine,
      errors: errors.slice(0, 5),
    }),
  );
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT });
  await browser.close();
})().catch((e) => {
  console.log(JSON.stringify({ label, failed: String(e) }));
  process.exit(1);
});
