"""Run locally with two videos (long first) and a private output directory."""
import hashlib, json, pathlib, subprocess, sys
from PIL import Image
P = pathlib.Path
long, short, target = map(P, sys.argv[1:])
def digest(p):
    with p.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()
sources = [digest(p) for p in (long, short)]
if sources[0] == sources[1]:
    raise ValueError('duplicate videos')
for i in range(5):
    out = target / ('batch-%02d' % (i+1))
    out.mkdir(parents=True, exist_ok=True)
    state = out/'prepared.json'
    frames = []
    for n in range(i*25, (i+1)*25):
        k = int(n >= 84)
        ms = 250 + (n-84*k)*500
        frames.append((k,ms,out/f'{k}-{ms:05}.png'))
    def check():
        records = []
        for k,ms,p in frames:
            with Image.open(p) as im:
                if sorted(im.size) != [1080,1920]: raise ValueError('unexpected resolution')
                im.verify()
            records.append([k,ms,digest(p)])
        return dict(version=1,sources=sources,frames=records)
    if state.exists():
        try:
            if json.loads(state.read_text()) == check():
                print(i+1,'reused',flush=True)
                continue
        except (OSError,ValueError,SyntaxError): pass
    for k,path in enumerate((long,short)):
        subset = [(ms,p) for j,ms,p in frames if j==k]
        if not subset: continue
        with __import__('tempfile').TemporaryDirectory(dir=out) as d:
            subprocess.run(['ffmpeg','-loglevel','error','-ss',str(subset[0][0]/1000),'-i',str(path),'-an','-vf','select=gte(t\\,selected_n*0.5)','-vsync','0','-frames:v',str(len(subset)),'-threads','3',d+'/%03d.png'],check=True)
            for j,(_,p) in enumerate(subset,1): (P(d)/f'{j:03}.png').replace(p)
    tmp = state.with_suffix('.tmp')
    tmp.write_text(json.dumps(check()))
    tmp.replace(state)
    print(i+1,'prepared',len(frames),flush=True)
