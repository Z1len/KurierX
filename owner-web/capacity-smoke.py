"""Synthetic browser checks for the real capacity UI and planner, without live services."""
from pathlib import Path
from urllib.parse import urlparse
import os,shutil,mimetypes
from playwright.sync_api import sync_playwright,expect
ROOT=Path(__file__).parent/'public'
MOCK=r'''
export async function connectCapacity(){
 const owner=new URL(location.href).searchParams.has('owner'),courier=new URL(location.href).searchParams.has('courier')
 let session={uid:owner?'owner':'a',name:owner?'Владелец':'Тест 1',coordinator:!courier,owner,demoId:'demo-fixture',threeRings:false}
 const people=[{uid:'a',firstName:'Тест',lastName:'1',courierId:'T1',phone:'+420720420111',homeWarehouse:'LIBOC',status:'ACTIVE'}, {uid:'b',firstName:'Другой',lastName:'Курьер',courierId:'T2',homeWarehouse:'LIBOC',status:'ACTIVE'}]
 const config=[{id:'LIBOC',weekdays:Object.fromEntries([1,2,3,4,5,6,7].map(n=>[n,{required:0,slots:[{start:390,limit:null}]}])),dates:{}}]
 const watch=value=>cb=>{cb(structuredClone(value));return ()=>{}}
 window.calls=[];const record=(...a)=>window.calls.push(a)
 return {get session(){return session},identify:async()=>session,watchConfig:watch(config),watchRequests:(m,cb)=>watch([])(cb),watchMonth:(m,cb)=>watch({revision:1,assignments:{a:[]},counts:{}})(cb),watchOwn:(m,cb)=>watch({blocks:[]})(cb),watchTransfers:watch([]),watchPerson:watch(people[0]),watchPeople:watch(people),watchLogs:watch([{displayUid:'a',action:'PUBLISH',details:{}}]),watchTechnical:watch([{displayUid:'a',actorUid:'owner',action:'PUBLISH',details:{}}]),getMonth:async()=>({assignments:{}}),request:async(...a)=>record('request',...a),publish:async(...a)=>record('publish',...a),setRule:async(...a)=>record('limits',...a),setPerson:async(...a)=>record('person',...a),resetDemo:async()=>record('reset'),setDemo:()=>{},signOut:async()=>{},decide:async(...a)=>record('decide',...a)}
}
'''
def run(browser,width,role):
 page=browser.new_page(viewport={'width':width,'height':900});errors=[]
 page.on('pageerror',lambda e:errors.append(str(e)))
 def serve(route):
  path=urlparse(route.request.url).path
  if path=='/capacity/store.mjs':return route.fulfill(body=MOCK,content_type='text/javascript')
  f=ROOT/path.lstrip('/')
  if f.is_file() and ROOT.resolve() in f.resolve().parents:return route.fulfill(body=f.read_bytes(),content_type=mimetypes.guess_type(str(f))[0] or 'application/octet-stream')
  route.abort()
 page.route('**/*',serve);page.goto('https://kx.test/capacity.html?'+role)
 expect(page.locator('header')).to_be_visible();page.locator('#month').fill('2027-01');page.locator('#month').dispatch_event('change')
 if role=='courier':
  expect(page.locator('#app')).not_to_contain_text('Другой Курьер');expect(page.locator('[data-tab]')).to_have_count(0)
  expect(page.locator('#slot')).not_to_contain_text('3 кольца')
  page.locator('[data-day="2027-01-02"]').click();page.locator('#kind').select_option('IMPORTANT');page.locator('[data-action=wish]').click()
  expect(page.locator('#toast')).to_contain_text('Укажи причину')
  page.locator('#reason').fill('Семейная причина <img id=unsafe>');page.locator('[data-day="2027-01-03"]').click()
  expect(page.locator('#reason')).to_have_value('Семейная причина <img id=unsafe>')
  page.locator('[data-action=wish]').click();page.locator('[data-action=send]').click()
  page.wait_for_function("window.calls.some(c=>c[0]==='request')")
  sent=page.evaluate('window.calls.find(c=>c[0]===\'request\')');assert len(sent[2])==2 and all(d['kind']=='IMPORTANT' for d in sent[2])
 else:
  expect(page.locator('#app')).to_contain_text('Другой Курьер')
  page.locator('[data-tab=limits]').click();page.locator('#limit-required').fill('7');page.locator('[data-tab=limits]').click();expect(page.locator('#limit-required')).to_have_value('7');page.locator('[data-tab=board]').click()
  page.locator('#search').fill('+420 720 420 111');expect(page.locator('#app')).not_to_contain_text('Другой Курьер');page.locator('#search').fill('')
  page.locator('[data-action=import]').click();page.locator('#schedule-file').set_input_files({'name':'schedule.csv','mimeType':'text/csv','buffer':b'courierId,date,warehouse,start,rings\nT1,2027-01-02,LIBOC,06:30,4'})
  page.locator('#import-file').click();expect(page.locator('[data-edit="a|2027-01-02"]')).to_have_text('06:30')
  page.locator('[data-action=publish]').click();expect(page.locator('#publish-now')).to_be_visible();page.locator('#publish-now').click();expect(page.locator('#toast')).to_contain_text('Подтверди проверку')
  page.locator('#accept-prefs').check();page.locator('#ack').fill('Проверено');page.locator('#publish-now').click();page.wait_for_function("window.calls.some(c=>c[0]==='publish')")
  page.locator('[data-tab=people]').click();page.locator('[data-person=a]').click();expect(page.locator('dialog')).to_contain_text('+420720420111');page.locator('dialog form button').click()
  if role=='owner':page.locator('[data-tab=technical]').click();expect(page.locator('#app')).to_contain_text('фактически: Владелец')
  else:expect(page.locator('[data-tab=technical]')).to_have_count(0)
 assert page.locator('#unsafe').count()==0
 assert not errors,errors
 page.close();print(f'Capacity {role} UI passed at {width}px')
if __name__=='__main__':
 with sync_playwright() as p:
  browser=p.chromium.launch(executable_path=os.environ.get('CHROME_BIN') or shutil.which('google-chrome'))
  try:
   for width in [1440,390]:
    for role in ['courier','coordinator','owner']:run(browser,width,role)
  finally:browser.close()
