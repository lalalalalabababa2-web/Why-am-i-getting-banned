"""Voices every caption with Kokoro TTS. usage: voices.py <dir with kokoro-v1.0.onnx + voices-v1.0.bin>
   pip install kokoro-onnx soundfile scipy"""
import json, sys, numpy as np, soundfile as sf
from scipy.signal import resample
from kokoro_onnx import Kokoro
k = Kokoro(sys.argv[1] + '/kokoro-v1.0.onnx', sys.argv[1] + '/voices-v1.0.bin')
CAST = {'gale': ('af_nova', 1.0, 0.80), 'pim': ('af_sky', 0.85, 1.22), 'tonk': ('am_puck', 1.1, 1.04), 'narr': ('bm_george', 1.0, 0.97), 'crowd': ('am_fenrir', 1.15, 1.1)}
SAY = {'RUN!!!': 'Run!', "it's leek.": "It's leek.", 'THERE IS\nA LINE.': 'There is a line!', 'WE GO NORTH!': 'We go north!', 'PIM!! THE STORM!!': 'Pim! The storm!', '1 made lunch.': 'One made lunch.', '99 players ran\nfrom the storm.': 'Ninety nine players ran from the storm.', '...what?': 'What?'}
def line(text, voice, speed, pitch, fit):
    for _ in range(3):
        a, sr = k.create(text, voice=voice, speed=speed / pitch); loud = np.where(abs(a) > .012)[0]; a = a[loud[0]:loud[-1] + 1200]
        a = resample(a, int(len(a) / pitch * 44100 / sr)); d = len(a) / 44100
        if d <= fit: break
        speed *= min(1.6, d / fit * 1.05)
    return a / (abs(a).max() + 1e-9)
for i, c in enumerate(json.load(open('src/captions.json'))):
    v, s, p = CAST[c['who']]; t = c['text']; t = SAY.get(t, t.replace('\n', ' ').capitalize() if t.isupper() else t.replace('\n', ' ')); fit = c['t'][1] - c['t'][0] + .1
    a = line(t, v, s, p, fit)
    if c['who'] == 'crowd':
        for j, (v2, p2) in enumerate([('af_bella', 1.15), ('am_adam', .95), ('af_jessica', 1.3), ('am_liam', 1.1), ('bf_emma', 1.05)]):
            b = line(t, v2, 1.15, p2, fit); o = 900 * (j + 1); q = np.zeros(max(len(a), len(b) + o)); q[:len(a)] = a; q[o:o + len(b)] += b * .7; a = q
        a /= abs(a).max()
    sf.write(f'build/voices/{i:02d}.wav', a, 44100); print(i, repr(t), round(len(a) / 44100, 2), '/', round(fit, 2))
