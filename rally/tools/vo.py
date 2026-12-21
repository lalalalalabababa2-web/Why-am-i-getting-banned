import onnxruntime as ort,numpy as np,json,soundfile as sf,espeakng_loader,subprocess
from phonemizer.backend.espeak.wrapper import EspeakWrapper
from phonemizer import phonemize
EspeakWrapper.set_library(espeakng_loader.get_library_path()); EspeakWrapper.set_data_path(espeakng_loader.get_data_path())
V=json.load(open('vo/tok.json'))['model']['vocab']; vo=np.fromfile('vo/v.bin',np.float32).reshape(-1,1,256)
o=ort.SessionOptions(); o.intra_op_num_threads=2; s=ort.InferenceSession('vo/m.onnx',o)
num={1:'one',2:'two',3:'three',4:'four',5:'five',6:'six'}
P={}
for d in('left','right'):
    for k,w in num.items(): P[f'{d[0]}{k}']=f'{d} {w}'
P.update(into='into',tight='tightens!',opens='opens',long='long',crest='over crest',nocut="don't cut!",water='care, water.',d50='fifty',d80='eighty',d100='one hundred',d150='one fifty',d200='two hundred',flat='flat out',finish='over finish. Well done mate.',c3='three.',c2='two.',c1='one.',go='go go go!',easy='careful!',off='Bloody hell! Get us back on the road.',nice="Good, keep pushing.",slow='You can go faster than that.',ready='Okay mate. Wet all the way through. Nice and tidy.')
out=[];tab={};t=0;sr=24000
for k,x in P.items():
    ph=phonemize(x,language='en-gb',backend='espeak',preserve_punctuation=True,with_stress=True).strip()
    ids=[V[c] for c in ph if c in V]
    a=s.run(None,{'input_ids':np.array([[0]+ids+[0]],np.int64),'style':vo[len(ids)],'speed':np.array([1.28 if len(x)<22 else 1.12],np.float32)})[0].reshape(-1)
    n=np.where(np.abs(a)>.012)[0]; a=a[max(0,n[0]-400):n[-1]+900]; a=a/np.abs(a).max()*.85
    tab[k]=[round(t,3),round(len(a)/sr,3)]; a=np.concatenate([a,np.zeros(int(.12*sr))]); out.append(a); t+=len(a)/sr
sf.write('vo/raw.wav',np.concatenate(out),sr); json.dump(tab,open('vo/voice.json','w'))
subprocess.run('ffmpeg -v error -y -i vo/raw.wav -af "highpass=f=380,lowpass=f=3400,acompressor=threshold=0.08:ratio=8:attack=2:release=60:makeup=5,asoftclip=type=tanh:threshold=0.8,volume=0.9" -ar 24000 -ac 1 -b:a 48k vo/voice.mp3',shell=True)
print(tab,t)
