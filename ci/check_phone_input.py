"""Exercise the shipping registration phone field on a fresh offline Android emulator.
No activation, login, contact transmission or real courier records are used.
"""
import re,subprocess,time,xml.etree.ElementTree as ET

def adb(*args):
 return subprocess.check_output(['adb',*map(str,args)],text=True,timeout=25)
def phone():
 for _ in range(3):
  adb('shell','uiautomator','dump','/sdcard/phone-check.xml')
  root=ET.fromstring(adb('exec-out','cat','/sdcard/phone-check.xml'))
  edits=[n for n in root.iter('node') if n.get('class')=='android.widget.EditText']
  if len(edits)>=4:return edits[3]
  time.sleep(1)
 raise AssertionError('Registration inputs are not visible')
def value(expected):
 actual=phone().get('text','')
 assert actual==expected, f'Phone input: expected {expected!r}, observed {actual!r}'
 assert adb('shell','pidof','cz.courierledger').strip()
def clear():
 adb('shell','input','keyevent','KEYCODE_MOVE_END')
 adb('shell','input','keyevent',*(['KEYCODE_DEL']*15))
 value('')
def type_text(text):
 adb('shell','input','text',text.replace(' ','%s'))

def check():
 bounds=list(map(int,re.findall(r'\d+',phone().get('bounds',''))))
 assert len(bounds)==4
 adb('shell','input','tap',(bounds[0]+bounds[2])//2,(bounds[1]+bounds[3])//2)
 for i,digit in enumerate('720420111',1):
  type_text(digit)
  raw='720420111'[:i]
  value(' '.join(raw[n:n+3] for n in range(0,len(raw),3)))
 print('KX phone: sequential 3→4 and 6→7 digit boundaries passed')
 for raw in ['72042011','7204201','720420','72042']:
  adb('shell','input','keyevent','KEYCODE_DEL')
  value(' '.join(raw[n:n+3] for n in range(0,len(raw),3)))
 type_text('0111');value('720 420 111')
 # A middle edit stays at the requested caret instead of jumping to another group.
 adb('shell','input','keyevent','KEYCODE_DPAD_LEFT')
 adb('shell','input','keyevent','KEYCODE_DEL')
 value('720 420 11')
 type_text('6');value('720 420 161')
 print('KX phone: backspace across grouping and middle edit passed')
 clear();type_text('720420111');value('720 420 111')
 clear();type_text('+420720420111');value('720 420 111')
 print('KX phone: complete local and international numbers passed')
 clear()
 print('KX verified production registration phone input, grouping and deletion; no activation attempted')

if __name__=='__main__':check()
