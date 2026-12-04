// The crowd engine in the real app: headless Chromium, fake camera playing a
// rendered scene (tools/scenes.py), People set to a crowd size. Reports how
// many people are drawn, how often results arrive, how smoothly the page
// draws, and takes a screenshot. Accuracy is measured by tools/crowd-sim.mjs
// against the scene's ground truth; this checks the app itself runs it.
// usage: node crowd-scene.cjs <scene.mjpeg> <url> [people] [seconds] [screenshot.png]
const { chromium } = require('playwright');

const [video, url, people = '100', secondsArg = '15', shot] = process.argv.slice(2);
const seconds = Number(secondsArg);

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
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 }, deviceScaleFactor: 1 });
  const errors = [];
  // ONNX Runtime logs its warnings ("[W:onnxruntime") as errors.
  page.on('console', (m) => m.type() === 'error' && !/\[W:onnxruntime/.test(m.text()) && errors.push(m.text()));
  page.on('pageerror', (e) => errors.push(e.message));
  await page.goto(`${url}${url.includes('?') ? '&' : '?'}debug=1`);
  await page.selectOption('#people', people);
  await page.click('#camera-button');
  await page.waitForFunction(() => /FPS/.test(document.getElementById('fps')?.textContent ?? ''), null, {
    timeout: 180000,
  });
  await page.waitForTimeout(4000); // past the first rounds of tiles
  const samples = await page.evaluate(
    (ms) =>
      new Promise((resolve) => {
        const out = { drawn: [], frames: [], longest: 0 };
        const start = performance.now();
        let last = start;
        const frame = (now) => {
          out.longest = Math.max(out.longest, now - last);
          out.frames.push(now - last);
          last = now;
          out.drawn.push((window.bodytrackPeople ?? []).length);
          if (now - start < ms) requestAnimationFrame(frame);
          else resolve(out);
        };
        requestAnimationFrame(frame);
      }),
    seconds * 1000,
  );
  const text = await page.evaluate(() => ({
    fps: document.getElementById('fps').textContent,
    modelTime: document.getElementById('infer').textContent,
    frameToPoints: document.getElementById('latency').textContent,
    engine: document.getElementById('engine').textContent,
  }));
  if (shot) {
    // At a moment with most of the people drawn.
    const most = Math.max(1, Math.round(0.7 * Math.max(...samples.drawn)));
    await page
      .waitForFunction((n) => (window.bodytrackPeople ?? []).length >= n, most, { timeout: 30000, polling: 50 })
      .catch(() => {});
    await page.screenshot({ path: shot });
  }
  await browser.close();

  const mean = (a) => a.reduce((s, v) => s + v, 0) / Math.max(1, a.length);
  const frames = samples.frames.slice(1);
  const result = {
    people: Number(people),
    results: text.fps,
    modelTime: text.modelTime,
    frameToPoints: text.frameToPoints,
    engine: text.engine,
    drawnMean: Number(mean(samples.drawn).toFixed(1)),
    drawnMax: Math.max(...samples.drawn),
    pageFps: Number((1000 / mean(frames)).toFixed(1)),
    longestFrameMs: Math.round(samples.longest),
    errors,
  };
  console.log(JSON.stringify(result, null, 1));
  process.exit(errors.length || result.drawnMean < 1 ? 1 : 0);
})();
