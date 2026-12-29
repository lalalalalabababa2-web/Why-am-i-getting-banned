"""Original score + sound design, synthesised from scratch; mixes in build/voices. needs numpy scipy soundfile"""
import json, os, subprocess, numpy as np, soundfile as sf
from scipy.signal import butter, sosfilt, fftconvolve
SR, DUR = 44100, 44.0; N = int(SR * DUR); R = np.random.default_rng(4)
music, fx, vox = np.zeros(N), np.zeros(N), np.zeros(N)
T = lambda d: np.arange(int(d * SR)) / SR
hz = lambda m: 440 * 2 ** ((m - 69) / 12)
def filt(x, f, kind='low', o=2): return sosfilt(butter(o, np.array(f) / (SR / 2), kind, output='sos'), x)
def put(bus, t, x, g=1.):
    i = int(t * SR)
    if i < N: x = x[:N - i]; bus[i:i + len(x)] += x * g
def verb(d, bright=5000): t = T(d); x = filt(R.normal(size=len(t)) * np.exp(-t * 6 / d), bright); return x / np.sqrt((x ** 2).sum())
def saw(f, t, n=14): return sum(np.sin(2 * np.pi * f * k * t) / k for k in range(1, n) if f * k < 12000)
def strg(m, d):  # short string-section stab
    t = T(d + .12); x = sum(saw(hz(m) * c, t) for c in (.996, 1, 1.005)); return filt(x, 2600) * np.minimum(t / .012, 1) * np.exp(-t * 5.5 / (d + .1)) * .3
def brass(m, d):
    t = T(d + .1); f = hz(m); e = np.minimum(t / .04, 1) * np.minimum((d + .1 - t) / .1, 1); x = saw(f, t + .0006 * np.sin(33 * t), 18); return (filt(x, 700) * (1 - e * .6) + filt(x, 2800) * e * .6) * e * .5
def tuba(m, d): t = T(d); f = hz(m); return np.tanh(1.6 * (np.sin(2 * np.pi * f * t) + .5 * np.sin(4 * np.pi * f * t) + .25 * np.sin(6 * np.pi * f * t))) * np.minimum(t / .025, 1) * np.exp(-t * 2.2 / d) * .6
def pluck(m, d=1.):  # Karplus-Strong ukulele
    p = int(SR / hz(m)); b = filt(R.uniform(-1, 1, p), 6000); y = np.zeros(int(d * SR)); y[:p] = b
    for i in range(p, len(y), p): seg = y[i - p:i]; q = .497 * (seg + np.roll(seg, 1)); y[i:i + p] = q[:len(y[i:i + p])]
    return y / (abs(y).max() + 1e-9) * .6
def bell(m, d=.8): t = T(d); f = hz(m); return (np.sin(2 * np.pi * f * t) + .35 * np.sin(2 * np.pi * f * 4 * t) * np.exp(-t * 18)) * np.exp(-t * 6) * .4
def whistle(m, d): t = T(d); return np.sin(2 * np.pi * hz(m) * t + .25 * np.sin(2 * np.pi * 5.5 * t)) * np.minimum(t / .03, 1) * np.minimum((d - t) / .05, 1) * .25
def drum(f=70, d=.5): t = T(d); return np.sin(2 * np.pi * (f * t + 5 * (1 - np.exp(-t * 22)))) * np.exp(-t * 8) + filt(R.normal(size=len(t)), 900) * np.exp(-t * 45) * .8
def tick(d=.05): t = T(d); return filt(R.normal(size=len(t)), 6000, 'high') * np.exp(-t * 90) * .5
def clap(): t = T(.18); return filt(R.normal(size=len(t)), [900, 3500], 'band') * np.exp(-t * 28)

def tense(a, b, root=38, lift=0):  # D-minor ostinato, 144 bpm in sixteenths
    s = 60 / 144 / 4; pat = [0, 12, 0, 7, 8, 7, 0, 12, 0, 12, 3, 2, 0, -1, 0, 12]; prog = [0, 0, 8, 7]
    for i in range(int((b - a) / s)):
        t = a + i * s; r = root + prog[(i // 16) % 4] % 12 - (12 if prog[(i // 16) % 4] > 5 else 0) + lift
        put(music, t, strg(r + 12 + pat[i % 16], s), .8); put(fx, t, tick(), .14)
        if i % 4 == 0: put(music, t, drum(62), .55)
        if i % 8 == 4: put(music, t, clap(), .3)
        if i % 16 in (0, 6, 12): put(music, t, brass(r + 12, s * 1.6), .45); put(music, t, brass(r + 19, s * 1.6), .3)
def warm(a, b, melody=True):  # sunny C-major shuffle, 116 bpm
    q = 60 / 116; ch = [(48, 64, 67, 72), (45, 64, 69, 72), (41, 65, 69, 72), (43, 65, 67, 71)]; mel = [79, None, 76, 79, 81, 79, 76, None, 77, None, 81, 84, 83, 81, 79, None]
    for i in range(int((b - a) / (q / 2))):
        t = a + i * q / 2 + (.04 if i % 2 else 0); c = ch[(i // 8) % 4]
        if i % 4 == 0: put(music, t, tuba(c[0] - 12, q * .9), .55); put(music, t, drum(58, .3), .35)
        if i % 4 == 2: put(music, t, tuba(c[0] - 5, q * .7), .4)
        if i % 2 or i % 4 == 2: [put(music, t + j * .009, pluck(m, .5), .3) for j, m in enumerate(c[1:])]
        if i % 4 == 2: put(music, t, clap(), .22)
        if melody and mel[i % 16]: put(music, t, whistle(mel[i % 16], q * .5), .75); put(music, t, bell(mel[i % 16]), .3)

def hit(t, g=1.): [put(music, t, brass(m, .55), .55 * g) for m in (26, 38, 45, 50)]; put(music, t, drum(48, 1.), 1.1 * g)
def sweep(f0, f1, d):  # band-passed noise whose centre glides
    n = R.normal(size=int(d * SR)); out = np.zeros_like(n); K = 12; w = len(n) // K
    for i in range(K + 1):
        c = f0 * (f1 / f0) ** (i / K); env = np.clip(1 - abs(np.arange(len(n)) - i * w) / w, 0, 1); out += filt(n, [c * .7, c * 1.4], 'band') * env
    return out
def whoosh(t, d=.32, g=.6): put(fx, t - d * .6, sweep(400, 3500, d) * np.sin(np.pi * np.linspace(0, 1, int(d * SR))) ** 2, g)
def thunder(t, g=1.): x = T(2.2); n = R.normal(size=len(x)); put(fx, t, filt(n, 170) * np.exp(-x * 1.7) * (1 + .6 * np.sin(x * 23)) * 5 + filt(n, 2400) * np.exp(-x * 16) * .9, .5 * g)
def wind(a, b, g): x = T(b - a); put(fx, a, filt(R.normal(size=len(x)), [250, 700], 'band') * (.6 + .4 * np.sin(x * 2.1)) * np.minimum(x / .1, 1) * np.minimum((b - a - x) / .15, 1), g)
def bubble(a, b, g=.3):
    t = a
    while t < b: d = R.uniform(.04, .09); x = T(d); f = R.uniform(280, 620); put(fx, t, np.sin(2 * np.pi * (f * x + f * 5 * x * x)) * np.sin(np.pi * x / d), g * R.uniform(.4, 1)); t += R.uniform(.05, .2)
def steps(a, b, g=.25):
    t = a
    while t < b: put(fx, t, drum(R.uniform(90, 150), .09), g * R.uniform(.4, 1)); t += R.uniform(.015, .05)
def pop(t, f=500, g=.4): x = T(.09); put(fx, t, np.sin(2 * np.pi * (f * x + f * 7 * x * x)) * np.exp(-x * 30), g)
def scream(a, b, g=.12):  # distant crowd: detuned formant wails
    for _ in range(12): x = T(b - a); f = R.uniform(300, 700); v = saw(f, x + .003 * np.sin(2 * np.pi * R.uniform(3, 7) * x) , 8); put(fx, a, filt(v, [700, 1500], 'band') * np.minimum(x / .1, 1) * np.minimum((b - a - x) / .2, 1), g * .35)

# score map: loud, then a hard stop under each deadpan line
hit(0); tense(0, 2.35); thunder(.08, 1.3); scream(.2, 2.4); steps(0, 4.1, .3); wind(0, 1.9, .5)
bubble(2.4, 6); wind(4.2, 6, .1); pop(2.5, 420)
hit(6.1, .7); tense(6.1, 10.35); thunder(6.8, .7); steps(6, 6.6, .4); x = T(.35); put(fx, 6.5, sweep(2400, 900, .35) * (1 - x / .35), .5); wind(8.2, 10.4, .5); thunder(8.7, .8); thunder(9.8, .8); scream(8.3, 10.3, .08)
bubble(10.4, 12.2, .45); [put(music, 10.5 + i * .4, pluck(m, .8), .5) for i, m in enumerate((62, 65, 69, 74))]
tense(12.2, 14.0, lift=2); whoosh(13.25, .4, 1.); thunder(14.05, 1.); put(music, 14.1, tuba(33, .5), .7)
hit(14.6, 1.2); tense(14.7, 16.95, lift=3); thunder(14.75, 1.4); thunder(15.9, 1.); wind(14.6, 17, .8)
wind(17, 26, .13); bubble(17, 19.2, .2); pop(17.5, 380)
for t in (19.55, 19.95): pop(t, 700, .35)
put(music, 20.35, tuba(38, .35), .6); put(music, 20.75, tuba(37, .6), .6)
x = T(.4); put(fx, 21.7, np.sin(2 * np.pi * (300 * x + 600 * x * x)) * np.exp(-x * 5), .3); put(fx, 22.1, bell(88, 1.2), .5)
x = T(.9); put(fx, 23.8, np.sin(2 * np.pi * (190 * x - 60 * x * x)) * np.exp(-x * 1.5), .35); pop(24.75, 300, .5); whoosh(25.4, .8, .5)
x = T(.75); put(fx, 26.15, filt(R.normal(size=len(x)), [1200, 4800], 'band') * (.5 + .5 * np.sin(2 * np.pi * (14 * x + 14 * x * x))) * np.linspace(.3, 1, len(x)), .2); put(fx, 26.9, drum(120, .15), .6)
[put(music, 27.0 + i * .055, bell(m, 1.4), .5) for i, m in enumerate((72, 76, 79, 84, 88, 91))]
warm(27.45, 36.75); whoosh(29.3, .5, .5); steps(34.6, 36.8, .4); hit(36.8, 1.2); thunder(36.85, 1.4)
warm(38.85, 41.15); pop(41.4, 420); bubble(41.2, 42.5, .25)
[pop(42.55 + i * .03, 350 + 60 * i, .25) for i in range(6)]
for m in (36, 48, 52, 55, 60, 64, 67, 72): put(music, 42.95, pluck(m, 1.), .5); put(music, 42.95, brass(m, .3), .16)
put(music, 42.95, drum(55, .5), .8); put(music, 42.95, bell(84, 1.), .5)
for t in (4.2, 6, 8.2, 10.4, 12.2, 17, 19.2, 21.6, 23.8, 26, 32, 34.6, 38.8, 41.2): whoosh(t, .26, .3)

room, hall = verb(.35), verb(2.2, 3500); G = {'gale': 1.3, 'pim': .62, 'tonk': .85, 'narr': .8, 'crowd': 1.25}
for i, c in enumerate(json.load(open('src/captions.json'))):
    p = f'build/voices/{i:02d}.wav'
    if not os.path.exists(p): continue
    a, _ = sf.read(p); a = filt(a, 90, 'high'); w = c['who']
    if w == 'gale':
        quiet = 20 < c['t'][0] < 27; a = np.tanh(a * (1.2 if quiet else 2.2)); lo = np.interp(np.arange(len(a)) * .5, np.arange(len(a)), a); a = np.concatenate([a, np.zeros(SR)]); a = a + .3 * filt(np.pad(lo, (0, SR)), 400); a = a + fftconvolve(a, hall)[:len(a)] * (.18 if quiet else .28)
    elif w in ('tonk', 'crowd'): a = np.tanh(a * 1.7); a = a + fftconvolve(a, room)[:len(a)] * .15
    a = a / abs(a).max(); put(vox, c['t'][0], a, G[w])
norm = lambda x, g: x / (np.sqrt((x[abs(x) > 1e-3] ** 2).mean()) + 1e-9) * g
music = norm(music + fftconvolve(music, verb(1.1))[:N] * .22, .11); fx = norm(fx, .075)
env = filt(abs(vox), 6); duck = 1 / (1 + 11 * np.clip(env, 0, None)); mix = np.tanh((music * duck + fx * (.15 + .85 * duck) + vox * .55) * 1.25)
mix[-2000:] *= np.linspace(1, 0, 2000); sf.write('build/raw.wav', mix, SR)
subprocess.run('ffmpeg -v error -y -i build/raw.wav -af loudnorm=I=-14:TP=-1.2:LRA=11 -ar 44100 build/audio.wav && ffmpeg -v error -y -i build/audio.wav -b:a 128k build/audio.mp3', shell=True, check=True); print('audio ok')
