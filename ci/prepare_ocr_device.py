"""Prepare a bounded, KVM-only Android test device. No customer input is read."""
import hashlib, os, pathlib, shutil, subprocess, time, urllib.request, zipfile
root=pathlib.Path(os.environ['LAB_ROOT']);sdk=pathlib.Path(os.environ['ANDROID_HOME'])
if not pathlib.Path('/dev/kvm').exists():raise RuntimeError('KVM is required for this replay')
subprocess.run(['sudo','chmod','666','/dev/kvm'],check=True,capture_output=True,timeout=20)
def unpack(url,wanted,target):
    archive=root/(target.name+'.zip');urllib.request.urlretrieve(url,archive)
    assert hashlib.sha1(archive.read_bytes()).hexdigest()==wanted
    dest=root/(target.name+'-unpack');dest.mkdir()
    with zipfile.ZipFile(archive) as z:
        assert all(not pathlib.PurePosixPath(n).is_absolute() and '..' not in pathlib.PurePosixPath(n).parts for n in z.namelist())
        top=z.namelist()[0].split('/')[0];z.extractall(dest)
    target.parent.mkdir(parents=True,exist_ok=True)
    if target.exists():shutil.rmtree(target)
    (dest/top).rename(target);archive.unlink()
image=sdk/'system-images/android-28/default/x86_64'
unpack('https://dl.google.com/android/repository/sys-img/android/x86_64-28_r04.zip','d47a85c8f4e9fd57df97814ad8884eeb0f3a0ef0',image)
emu=root/'emulator'
unpack('https://dl.google.com/android/repository/emulator-linux_x64-17302827.zip','353722f5ea175d007df3dab42df06b362f51bead',emu)
for p in emu.rglob('*'):
    if p.is_file():p.chmod(0o755)
avds=root/'avd';avds.mkdir();avd=avds/'private_ocr.avd';avd.mkdir()
(avds/'private_ocr.ini').write_text('avd.ini.encoding=UTF-8\npath='+str(avd)+'\ntarget=android-28\n')
(avd/'config.ini').write_text('AvdId=private_ocr\navd.ini.displayname=Private OCR\nabi.type=x86_64\nhw.cpu.arch=x86_64\nhw.cpu.ncore=2\nhw.ramSize=2048\nhw.gpu.enabled=yes\nhw.gpu.mode=swiftshader_indirect\nhw.lcd.width=720\nhw.lcd.height=1280\nhw.lcd.density=240\ndisk.dataPartition.size=2G\nimage.sysdir.1='+str(image)+'\ntag.id=default\ntag.display=Default\n')
pathlib.Path.home().joinpath('.android').mkdir(exist_ok=True)
env=os.environ.copy();env.update(ANDROID_AVD_HOME=str(avds),ANDROID_SDK_ROOT=str(sdk))
log=open(root/'emulator.log','w')
p=subprocess.Popen([str(emu/'emulator'),'-avd','private_ocr','-no-window','-no-audio','-no-snapshot','-no-boot-anim','-gpu','swiftshader_indirect','-memory','2048','-accel','on','-no-metrics'],env=env,stdout=log,stderr=log)
(root/'emulator.pid').write_text(str(p.pid));adb=str(sdk/'platform-tools/adb')
subprocess.run([adb,'start-server'],check=True,capture_output=True,timeout=20)
limit=time.time()+360
while time.time()<limit:
    if p.poll() is not None:
        print((root/'emulator.log').read_text()[-6000:]);raise RuntimeError('Android emulator exited before boot')
    try:
        r=subprocess.run([adb,'shell','getprop','sys.boot_completed'],stdin=subprocess.DEVNULL,capture_output=True,timeout=8)
        if r.stdout.strip()==b'1':print('Accelerated private Android test device booted.');break
    except subprocess.TimeoutExpired:pass
    time.sleep(2)
else:
    print((root/'emulator.log').read_text()[-6000:]);raise RuntimeError('Android boot deadline exceeded')
