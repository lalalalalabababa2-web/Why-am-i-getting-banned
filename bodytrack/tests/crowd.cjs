// Multi-person check against the crowd video (make-crowd-video.sh): three
// people, two of them crossing every 2 s with one hidden behind the other.
// Reads who is drawn where (?debug=1) every 40 ms for `seconds` and checks:
//  - the standing person on the right keeps one label the whole time;
//  - the two walkers swap sides at every meeting, so the label on the left
//    must change between one stretch apart and the next; if it doesn't, the
//    tracker gave the walkers each other's labels;
//  - no more labels than people appear.
// usage: node crowd.cjs <video> <url> [people] [seconds] [screenshot.png]
const { chromium } = require('playwright');

const [video, url, peopleArg = '3', secondsArg = '20', shot] = process.argv.slice(2);
const seconds = Number(secondsArg);
const MEET = (300 + 183) / 1280; // walkers' mid-hip x when they pass (make-crowd-video.sh)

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
  page.on('console', (m) => m.type() === 'error' && !/XNNPACK/.test(m.text()) && errors.push(m.text()));
  page.on('pageerror', (e) => errors.push(e.message));
  await page.goto(`${url}${url.includes('?') ? '&' : '?'}debug=1`);
  await page.selectOption('#people', peopleArg);
  await page.click('#camera-button');
  await page.waitForFunction(() => /FPS/.test(document.getElementById('fps')?.textContent ?? ''), null, {
    timeout: 90000,
  });
  await page.waitForTimeout(2000);
  const samples = await page.evaluate(
    (ms) =>
      new Promise((resolve) => {
        const out = [];
        const start = performance.now();
        const timer = setInterval(() => {
          out.push({ t: performance.now() - start, people: window.bodytrackPeople ?? [], found: window.bodytrackFound ?? [] });
          if (performance.now() - start > ms) {
            clearInterval(timer);
            resolve(out);
          }
        }, 40);
      }),
    seconds * 1000,
  );
  const fps = await page.evaluate(() => document.getElementById('fps').textContent);
  const engine = await page.evaluate(() => document.getElementById('engine').textContent);
  if (shot) await page.screenshot({ path: shot });
  if (process.env.RECORD) {
    require('fs').writeFileSync(process.env.RECORD, JSON.stringify(await page.evaluate(() => window.bodytrackLog)));
  }
  await browser.close();

  const counts = {};
  const foundCounts = {};
  for (const { found } of samples) foundCounts[found.length] = (foundCounts[found.length] ?? 0) + 1;
  if (process.env.DUMP) for (const s of samples) console.log(Math.round(s.t), JSON.stringify(s.found.map((f) => f.x.toFixed(2))), JSON.stringify(s.people.map((p) => p.label + '@' + p.x.toFixed(2))));
  const labels = new Set();
  const standing = new Map();
  const stretches = []; // label on the left for each stretch the walkers are apart
  let apart = false;
  for (const { people } of samples) {
    counts[people.length] = (counts[people.length] ?? 0) + 1;
    for (const p of people) labels.add(p.label);
    const right = people.filter((p) => p.x > 0.7);
    for (const p of right) standing.set(p.label, (standing.get(p.label) ?? 0) + 1);
    const walkers = people.filter((p) => p.x <= 0.7).sort((a, b) => a.x - b.x);
    // The walkers are mirror images about x = MEET, so either being there
    // means they are passing each other.
    if (walkers.some((w) => Math.abs(w.x - MEET) < 0.05)) {
      apart = false;
    } else if (walkers.length === 2 && walkers[1].x - walkers[0].x > 0.15) {
      if (!apart) stretches.push(walkers[0].label);
      apart = true;
    }
  }
  let swaps = 0;
  for (let i = 1; i < stretches.length; i++) if (stretches[i] === stretches[i - 1]) swaps++;
  const standingLabels = [...standing.entries()].filter(([, n]) => n > 2);
  const result = {
    people: Number(peopleArg),
    trackingFps: fps,
    engine,
    samples: samples.length,
    shownCounts: counts,
    foundCounts,
    labelsSeen: [...labels].sort(),
    standingLabels: standingLabels.map(([l, n]) => `P${l}×${n}`),
    crossings: Math.max(0, stretches.length - 1),
    walkerIdSwaps: swaps,
    errors: errors.slice(0, 5),
  };
  console.log(JSON.stringify(result));
  const ok = swaps === 0 && standingLabels.length === 1 && labels.size <= Number(peopleArg) && !errors.length;
  process.exit(ok ? 0 : 1);
})().catch((e) => {
  console.log(JSON.stringify({ failed: String(e) }));
  process.exit(1);
});
