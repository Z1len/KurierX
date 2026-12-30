"""Private CI input/output transport. Never log screenshots or recognized text."""
import base64, hashlib, io, json, os, pathlib, re, shutil, subprocess, sys, tarfile, time
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

ROOT=pathlib.Path(os.environ['LAB_ROOT'])
ROOT.mkdir(parents=True,exist_ok=True); ROOT.chmod(0o700)
REPO=os.environ['GH_REPO']
APP='cz.courierledger.ocrreplay'

def call(args,timeout=300,check=True):
    p=subprocess.run(args,capture_output=True,stdin=subprocess.DEVNULL,timeout=timeout)
    if check and p.returncode: raise RuntimeError('Private replay subprocess failed; raw output withheld')
    return p.stdout

def api(path): return json.loads(call(['gh','api',path]))
def sha(data): return hashlib.sha256(data).hexdigest()
def b64(data): return base64.b64encode(data).decode()
def unb64(data): return base64.b64decode(data)
def oaep(): return padding.OAEP(mgf=padding.MGF1(hashes.SHA256()),algorithm=hashes.SHA256(),label=None)

def key():
    k=rsa.generate_private_key(public_exponent=65537,key_size=3072)
    (ROOT/'worker.pem').write_bytes(k.private_bytes(serialization.Encoding.PEM,serialization.PrivateFormat.PKCS8,serialization.NoEncryption()))
    (ROOT/'worker.pem').chmod(0o600)
    (ROOT/'public.pem').write_bytes(k.public_key().public_bytes(serialization.Encoding.PEM,serialization.PublicFormat.SubjectPublicKeyInfo))
    print('Ephemeral input key ready; no customer input has been received.')

def build():
    src=pathlib.Path(os.environ['GITHUB_WORKSPACE'])
    source=os.environ['SOURCE_SHA']
    assert re.fullmatch('[a-f0-9]{40}',source)
    call(['git','fetch','--depth=1','origin',source])
    source_dir=ROOT/'source'
    call(['git','worktree','add','--detach',str(source_dir),source])
    srcj=source_dir/'app/src/main/java/cz/courierledger'
    p=ROOT/'project'; dst=p/'app/src/main/java/cz/courierledger';dst.mkdir(parents=True)
    (p/'settings.gradle.kts').write_text('pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }\ndependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }\nrootProject.name="PrivateOcrReplay"\ninclude(":app")\n')
    (p/'build.gradle.kts').write_text('plugins { id("com.android.application") version "8.13.2" apply false; id("org.jetbrains.kotlin.android") version "2.2.21" apply false }\n')
    (p/'gradle.properties').write_text('org.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8\nandroid.useAndroidX=true\n')
    (p/'app/build.gradle.kts').write_text('''plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
 namespace="cz.courierledger"; compileSdk=36
 defaultConfig { applicationId="cz.courierledger.ocrreplay"; minSdk=26; targetSdk=36; versionCode=1; versionName="private"; ndk { abiFilters += "x86_64" } }
 compileOptions { sourceCompatibility=JavaVersion.VERSION_17; targetCompatibility=JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget="17" }
}
dependencies { implementation("com.google.mlkit:text-recognition:16.0.1") }
''')
    (p/'app/src/main/AndroidManifest.xml').write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:label="Private OCR" android:theme="@android:style/Theme.Material.NoActionBar"><activity android:name="cz.courierledger.ui.PrivateOcrReplay" android:exported="true" /></application></manifest>\n')
    files=['ocr/ScreenReader.kt','ocr/ScreenGeometry.kt','ocr/Carons.kt','ocr/ClockDigits.kt','ocr/CardRecovery.kt','ocr/OrderBadges.java']+['trips/'+f+'.kt' for f in ['RouteCheck','FrameReader','ListCapture','DayHistory','BagCounts','ScanIdentity']]
    for f in files:
        d=dst/f;d.parent.mkdir(parents=True,exist_ok=True);shutil.copy2(srcj/f,d)
    text=(srcj/'ocr/OcrEngine.kt').read_text(); text=text[text.index('data class OcrLine'):text.index('class OcrEngine')]
    (dst/'ocr/OcrTypes.kt').write_text('package cz.courierledger.ocr\n'+text)
    text=(srcj/'addresses/AddressHints.kt').read_text(); text=text[text.index('    fun canonical'):text.index('    fun id(')]
    d=dst/'addresses';d.mkdir();(d/'AddressHints.kt').write_text('package cz.courierledger.addresses\nimport java.text.Normalizer\nimport java.util.Locale\ninternal object AddressHints {\n'+text+'}\n')
    text=(srcj/'db/Entities.kt').read_text();d=dst/'db';d.mkdir();(d/'DbTypes.kt').write_text('package cz.courierledger.db\n'+'\n'.join(l for l in text.splitlines() if l.startswith('enum class Warehouse') or l.startswith('enum class RouteType')))
    d=dst/'ui';d.mkdir();shutil.copy2(src/'ci/PrivateOcrReplay.kt',d/'PrivateOcrReplay.kt')
    (ROOT/'source-sha.txt').write_text(source)
    print('Isolated project prepared from the exact requested source.')

def get_input():
    deadline=time.time()+1800
    wanted=sha((ROOT/'public.pem').read_bytes())
    while time.time()<deadline:
        try:
            r=api('repos/'+REPO+'/contents/.ci/ocr-private-payload.json?ref='+os.environ['INPUT_BRANCH'])
            manifest=json.loads(unb64(r['content']))
            if str(manifest.get('run_id'))==os.environ['GITHUB_RUN_ID'] and manifest.get('worker_key_sha256')==wanted:break
        except Exception:pass
        time.sleep(5)
    else: raise RuntimeError('No matching encrypted input arrived')
    assert manifest['source_sha']==os.environ['SOURCE_SHA']
    assert 0<len(manifest['chunks'])<=400
    encrypted=ROOT/'input.cipher'
    with encrypted.open('wb') as f:
        for blob in manifest['chunks']:
            assert re.fullmatch('[a-f0-9]{40}',blob)
            item=api('repos/'+REPO+'/git/blobs/'+blob)
            assert item['encoding']=='base64'
            block=unb64(item['content']);assert len(block)<=4*1024*1024
            f.write(block)
    assert sha(encrypted.read_bytes())==manifest['cipher_sha256']
    private=serialization.load_pem_private_key((ROOT/'worker.pem').read_bytes(),password=None)
    aes=private.decrypt(unb64(manifest['sealed_key']),oaep())
    decrypt=Cipher(algorithms.AES(aes),modes.GCM(unb64(manifest['nonce']),unb64(manifest['tag']))).decryptor()
    archive=ROOT/'input.tar'
    with encrypted.open('rb') as source,archive.open('wb') as dest:
        while block:=source.read(1024*1024):dest.write(decrypt.update(block))
        dest.write(decrypt.finalize())
    inputs=ROOT/'inputs';inputs.mkdir()
    with tarfile.open(archive) as tar:
        members=tar.getmembers();total=0
        for m in members:
            assert m.name=='truth.json' or re.fullmatch(r'(?:list|history)(?:/frame_\d{4}\.png)?',m.name)
            assert m.isdir() or m.isfile()
            assert m.size<=20*1024*1024
            total+=m.size
        assert total<=250*1024*1024
        tar.extractall(inputs,members=members,filter='data')
    for label in ('list', 'history'):
        names = {p.name for p in (inputs / label).glob('*.png')}
        if names != {f'frame_{i:04d}.png' for i in range(5)}:
            raise ValueError('Ten-frame replay requires five numbered images per video')
    return manifest,inputs

def seal_result(result,manifest):
    data=json.dumps(result,ensure_ascii=False).encode()
    recipient=serialization.load_pem_public_key(unb64(manifest['recipient_public_key']))
    aes=os.urandom(32);nonce=os.urandom(12)
    out={'sealed_key':b64(recipient.encrypt(aes,oaep())),'nonce':b64(nonce),'ciphertext':b64(AESGCM(aes).encrypt(nonce,data,None))}
    (ROOT/'result.sealed.json').write_text(json.dumps(out))

def replay():
    manifest,inputs=get_input()
    result={'source_sha':os.environ['SOURCE_SHA'],'run_id':os.environ['GITHUB_RUN_ID']}
    try:
        sdk=pathlib.Path(os.environ['ANDROID_HOME']);adb=str(sdk/'platform-tools/adb')
        def device(args,timeout=120,check=True):return call([adb]+args,timeout,check)
        apk=ROOT/'project/app/build/outputs/apk/debug/app-debug.apk'
        device(['install','-r',str(apk)])
        uid=int(device(['shell','run-as',APP,'id','-u']).strip())
        transfer=ROOT/'frames.tar'
        with tarfile.open(transfer,'w') as t:
            def owner(m):m.uid=uid;m.gid=uid;m.uname='';m.gname='';return m
            for label in ('list','history'):t.add(inputs/label,arcname=label,filter=owner)
        device(['push',str(transfer),'/data/local/tmp/frames.tar'])
        device(['shell','run-as',APP,'mkdir','-p','files'])
        device(['shell','run-as',APP,'tar','-xf','/data/local/tmp/frames.tar','-C','files'])
        truth=json.loads((inputs/'truth.json').read_text())
        device(['shell','am','start','-n',APP+'/cz.courierledger.ui.PrivateOcrReplay','--ei','orders',str(len(truth['list']) if isinstance(truth['list'],list) else len(truth['list']['bags']))])
        deadline=time.time()+900
        while time.time()<deadline:
            marker=device(['shell','run-as',APP,'cat','files/private-replay.done'],check=False).strip()
            if marker==b'ok':break
            if marker and not marker.startswith(b'cat:'):
                raise RuntimeError('Private app returned an error; see encrypted details')
            time.sleep(3)
        else: raise RuntimeError('Private OCR exceeded the replay deadline')
        raw=device(['exec-out','run-as',APP,'cat','files/private-replay.jsonl'])
        frames=[json.loads(line) for line in raw.splitlines() if line.strip()]
        expected=sum(len(list((inputs/label).glob('*.png'))) for label in ('list','history'))
        if len(frames)!=expected:
            raise RuntimeError('Incomplete device output')
        for label in ('list','history'):
            count=len(list((inputs/label).glob('*.png')))
            stamps=[f.get('ms') for f in frames if f.get('video')==label]
            if not count or stamps != [250+i*500 for i in range(count)]:
                raise RuntimeError('Missing or reordered frames: '+label)
        result.update(status='ok',truth=truth,frames=frames)
    except Exception as e:
        result.update(status='error',error=str(e))
        try:result['app_error']=device(['shell','run-as',APP,'cat','files/private-replay.done'],check=False).decode(errors='replace')
        except Exception:pass
    seal_result(result,manifest)
    print('Private evaluation finished. Only its encrypted report is stored.')

if __name__=='__main__': {'key':key,'build':build,'replay':replay}[sys.argv[1]]()
