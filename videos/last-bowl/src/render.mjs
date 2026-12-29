// node src/render.mjs            -> full render to last-bowl.mp4
// node src/render.mjs 1.2 5 30   -> stills at those seconds, into frames/
import { createRequire } from 'module'; import { mkdirSync, writeFileSync, existsSync, rmSync } from 'fs'; import { execFileSync } from 'child_process';
const { chromium } = createRequire(import.meta.url)('playwright');
const out = 'last-bowl', FPS = 24, N = 44 * FPS, WORKERS = +(process.env.WORKERS || 3), still = process.argv.slice(2).map(Number);
if (!still.length) rmSync('frames', { recursive: true, force: true }); mkdirSync('frames', { recursive: true });
const list = still.length ? still.map(t => [t, `s_${t}`]) : [...Array(N)].map((_, i) => [i / FPS, String(i).padStart(5, '0')]); let n = 0; const t0 = Date.now();
await Promise.all([...Array(Math.min(WORKERS, list.length))].map(async () => {
  const br = await chromium.launch({ args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] }), p = await br.newPage();
  p.on('pageerror', e => { console.error('PAGE', e.message); process.exitCode = 1; }); p.on('console', m => m.type() === 'error' && console.error(m.text()));
  await p.goto('file://' + process.cwd() + `/${out}.html?capture`); await p.waitForFunction('window.ready', null, { timeout: 120000 });
  for (let j; (j = list.shift());) { const d = await p.evaluate(t => window.shotAt(t), j[0]); writeFileSync(`frames/${j[1]}.jpg`, Buffer.from(d.split(',')[1], 'base64')); if (++n % 100 === 0) console.log(n, ((Date.now() - t0) / n | 0) + 'ms/frame'); }
  await br.close();
}));
console.log('frames', n, (Date.now() - t0) / 1000 + 's');
if (!still.length) execFileSync('ffmpeg', ['-v', 'error', '-y', '-framerate', FPS, '-i', 'frames/%05d.jpg', '-i', 'build/audio.wav', '-c:v', 'libx264', '-crf', '26', '-preset', 'slow', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-b:a', '160k', '-shortest', '-movflags', '+faststart', out + '.mp4'], { stdio: 'inherit' });
