// Bundles everything (engine, fonts, audio) into one offline HTML file.
import { build } from 'esbuild'; import { readFileSync as r, writeFileSync as w, existsSync } from 'fs';
const F = { dur: 44, out: 'last-bowl', caps: 'captions', title: 'The Last Bowl' };
const splice = { name: 'film', setup(b) { b.onLoad({ filter: /src\/main\.js$/ }, () => ({ contents: r('src/main.js', 'utf8').replace('/*SHOTS*/', () => r('src/shots-soup.js', 'utf8')), resolveDir: process.cwd() + '/src' })); } };
const js = (await build({ entryPoints: ['src/main.js'], bundle: true, minify: true, format: 'iife', write: false, loader: { '.json': 'json' }, plugins: [splice], define: { __DUR__: String(F.dur) }, alias: { 'film-captions': `./src/${F.caps}.json` } })).outputFiles[0].text.replaceAll('</script', '<\\/script');
const b = p => r(p).toString('base64'), f = (n, p, wt) => `@font-face{font-family:"${n}";font-weight:${wt};src:url(data:font/woff2;base64,${b('node_modules/@fontsource/' + p)})}`;
const mp3 = 'build/audio.mp3', au = existsSync(mp3) ? `data:audio/mpeg;base64,${b(mp3)}` : '';
w(F.out + '.html', `<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${F.title}</title><style>${f('Bowlby One', 'bowlby-one/files/bowlby-one-latin-400-normal.woff2', 400)}${f('Baloo 2', 'baloo-2/files/baloo-2-latin-800-normal.woff2', 800)}
html,body{margin:0;height:100%;background:#150d28;overflow:hidden}#s{position:absolute;inset:0;margin:auto;aspect-ratio:9/16;max-width:100%;max-height:100%;height:100%}canvas{position:absolute;inset:0;width:100%;height:100%}#hint{position:absolute;bottom:8%;width:100%;text-align:center;font:800 24px "Baloo 2";color:#fff;text-shadow:0 2px 8px #000}</style></head><body><div id="s"><canvas id="gl"></canvas><canvas id="ov"></canvas><div id="hint">tap to play</div></div><audio id="au" src="${au}"></audio><script>${js}</script></body></html>`);
console.log(F.out + '.html written');
