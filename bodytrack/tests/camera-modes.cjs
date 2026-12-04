// Switches Camera mode while live and checks that results keep coming
// (the direct frame stream is closed and reopened around the camera change).
// usage: node camera-modes.cjs <scene.mjpeg> <url>
const { chromium } = require('playwright');
const [video, url] = process.argv.slice(2);
(async () => {
  const browser = await chromium.launch({
    args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', `--use-file-for-fake-video-capture=${video}`,
      '--autoplay-policy=no-user-gesture-required', '--enable-unsafe-swiftshader'],
  });
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
  const errors = [];
  page.on('console', (m) => m.type() === 'error' && !/XNNPACK/.test(m.text()) && errors.push(m.text()));
  page.on('pageerror', (e) => errors.push(e.message));
  await page.goto(`${url}?debug=1`);
  await page.click('#camera-button');
  await page.waitForFunction(() => /FPS/.test(document.getElementById('fps')?.textContent ?? ''), null, { timeout: 120000 });
  const state = () => page.evaluate(() => {
    const track = document.getElementById('camera-video').srcObject?.getVideoTracks()[0];
    const st = track?.getSettings() ?? {};
    return {
      fps: document.getElementById('fps').textContent, camera: document.getElementById('camera-fps').textContent,
      engine: document.getElementById('engine').textContent, wantFps: window.bodytrackCamera?.fps,
      settings: `${st.width}x${st.height}@${st.frameRate}`, drawn: (window.bodytrackPeople ?? []).length,
    };
  });
  const out = { start: await state() };
  for (const m of ['fast', 'low', 'auto']) {
    await page.selectOption('#camera-mode', m);
    await page.waitForTimeout(5000);
    out[m] = await state();
  }
  await browser.close();
  console.log(JSON.stringify({ ...out, errors }, null, 1));
})();
