// what each place and car is made of, and how it gets onto the graphics chip
export const CARS = [{ f: 'hatch', n: 'Group B hatch' }, { f: 'sedan', n: "'88 sedan" }, { f: 'pickup', n: "'78 ute" }, { f: 'coupe', n: "'07 coupe" }];
const P = { fira: ['fira', 'twigs', 'bark', 1], firb: ['firb', 'twigs', 'bark', 1], firc: ['firc', 'twigs', 'bark', 1], sap: ['sap', 'twigs', 'bark', 1], isla: ['isla', 'lfisla', 'ibark', 1], jaca: ['jaca', 'lfisla', 'jbark', 1], sear: ['sear', 'sear', 'sear', 1], quiv1: ['quiv1', 'q1l', 'q1t', 1], quiv2: ['quiv2', 'q2', 'q2', 1],
  moss1: ['moss1', 'moss', 'moss', 0], moss4: ['moss4', 'moss', 'moss', 0], bould: ['bould', 'bould', 'bould', 0], rock2: ['rock2', 'rock2', 'rock2', 0], rock3: ['rock3', 'rock3', 'rock3', 0], rock4: ['rock4', 'rock4', 'rock4', 0] };
export const MAPS = [
  { n: 'Forest', wx: 3, g: ['tarred_gravel', 'rocky_trail', 'rocky_terrain_02', 'brown_mud_leaves_01', 'mossy_rock', 'brown_mud'], m: ['fira', 'firb', 'firc', 'sap', 'moss1', 'moss4'] },
  { n: 'Desert', wx: 0, g: ['rocky_trail', 'dry_ground_rocks', 'red_sand', 'dirt_aerial_03', 'cliff_side', 'red_laterite_soil_stones'], m: ['quiv1', 'quiv2', 'rock2', 'rock3', 'rock4'] },
  { n: 'Alpine', wx: 6, g: ['asphalt_snow', 'snow_02', 'snow_02', 'snow_field_aerial', 'rock_face_03', 'brown_mud'], m: ['fira', 'firb', 'sap', 'bould', 'rock4'] },
  { n: 'Autumn', wx: 1, g: ['gravel_ground_01', 'grass_path_2', 'leafy_grass', 'forest_leaves_02', 'mossy_rock', 'brown_mud'], m: ['isla', 'jaca', 'sear', 'moss1', 'moss4'] },
  { n: 'Crash park', wx: 0, g: ['asphalt_02', 'grass_path_2', 'forrest_ground_01', 'leafy_grass', 'mossy_rock', 'asphalt_04'], m: ['isla', 'firb', 'bould', 'moss4'] },
];
export const WX = ['Sun', 'Clouds', 'Drizzle', 'Rain', 'Storm', 'Fog', 'Snow', 'Dust'], TIMES = ['Morning', 'Midday', 'Golden hour', 'Night'];
const A = new URL('assets/', import.meta.url).href;
const get = async f => { const r = await fetch(A + f); if (!r.ok) throw new Error('Missing file ' + f); return r; };
const bin = async f => new Uint8Array(await (await get(f)).arrayBuffer());
const img = async f => createImageBitmap(await (await get(f)).blob(), { premultiplyAlpha: 'none', colorSpaceConversion: 'none' });
export async function loadCar(G, i, tick = () => {}) {
  const c = CARS[i].f; if (!G.has_car(i)) G.car_file(i, await bin(`car_${c}.bin`)); tick();
  const n = G.set_car(i); await Promise.all(Array.from({ length: n }, async (_, k) => { const b = await img(`car_${c}_${k}.webp`); G.tex(3, k, b); b.close(); tick(); })); G.mips(3);
}
export async function loadWorld(G, i, seed, tick = () => {}) {
  const m = MAPS[i], tx = [], id = n => { let k = tx.indexOf(n); if (k < 0) { k = tx.length; tx.push(n); } return k; }; const pl = m.m.map(n => { const [f, l, b, t] = P[n]; return { f, l: id(l), b: id(b), t }; });
  G.world(i, tx.length, seed); tick();
  const jobs = [...m.g.flatMap((n, k) => [[0, k, `g_${n}.webp`], [1, k, `g_${n}_n.webp`]]), ...tx.map((n, k) => [2, k, `t_${n}.webp`])];
  const meshes = await Promise.all(pl.map(p => bin(`m_${p.f}.bin`))); let c = 0; pl.forEach((p, k) => G.plant(meshes[k], p.l, p.b, p.t ? c++ : -1, p.t ? 1 : .9)); tick();
  await Promise.all(jobs.map(async ([s, k, f]) => { const b = await img(f); G.tex(s, k, b); b.close(); tick(); })); for (const s of [0, 1, 2]) G.mips(s); G.world_done(); tick();
}
