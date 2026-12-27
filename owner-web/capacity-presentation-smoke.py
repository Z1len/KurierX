"""Synthetic checks for month matrices, fuzzy search and visual audit transitions."""
import os,shutil,importlib.util,mimetypes
from pathlib import Path
from urllib.parse import urlparse
from playwright.sync_api import sync_playwright,expect
ROOT=Path(__file__).parent/'public'
spec=importlib.util.spec_from_file_location('capacity_base',ROOT.parent/'capacity-smoke.py');base=importlib.util.module_from_spec(spec);spec.loader.exec_module(base)
MOCK=base.MOCK.replace("firstName:'Тест',lastName:'1'", "firstName:'Oleksandr',lastName:'Maksymets'").replace("firstName:'Другой',lastName:'Курьер'", "firstName:'Dmytro',lastName:'Nasyrov'")
MOCK=MOCK.replace('const watch=value',r'''
 config[0].dates={'2027-01-02':{required:3,slots:[{start:390,limit:4}]}};
 const block=(day,start=390)=>({date:'2027-01-'+day,start,rings:4,warehouse:'LIBOC'});
 const fixtures=[{id:'one',uid:'a',status:'PENDING',sequence:1,days:[{date:'2027-01-02',kind:'WORK',start:390,rings:4,reason:''}]},{id:'two',uid:'b',status:'PENDING',sequence:2,days:[{date:'2027-01-02',kind:'IMPORTANT',start:0,rings:0,reason:'Семейная причина <img id=unsafe>'}]}];
 const audit=[{id:'publish',displayUid:'a',action:'PUBLISH',details:{month:'2027-01',changes:[{uid:'a',before:[block('01'),block('02'),block('03')],after:[block('01'),block('02',300),block('04')]}],acknowledgement:'Согласован перенос времени'}},{id:'limits',displayUid:'a',action:'LIMITS',details:{warehouse:'LIBOC',before:{dates:{'2027-01-02':{required:2,slots:[{start:390,limit:3}]}}},after:{dates:{'2027-01-02':{required:3,slots:[{start:390,limit:4}]}}}}},{id:'person',displayUid:'a',action:'PERSON',details:{uid:'a',before:{homeWarehouse:'LIBOC'},after:{homeWarehouse:'CHRASTANY'}}}];
 const watch=value''')
MOCK=MOCK.replace('watchRequests:(m,cb)=>watch([])(cb)','watchRequests:(m,cb)=>watch(fixtures)(cb)').replace("watchLogs:watch([{displayUid:'a',action:'PUBLISH',details:{}}])",'watchLogs:watch(audit)')
with sync_playwright() as pw:
 browser=pw.chromium.launch(executable_path=os.environ.get('CHROME_BIN') or shutil.which('google-chrome'))
 for width in [1440,390]:
  page=browser.new_page(viewport={'width':width,'height':1000});errors=[];page.on('pageerror',lambda e:errors.append(str(e)))
  def serve(route):
   path=urlparse(route.request.url).path
   if path=='/capacity/store.mjs':return route.fulfill(body=MOCK,content_type='text/javascript')
   f=ROOT/path.lstrip('/')
   if f.is_file() and ROOT.resolve() in f.resolve().parents:return route.fulfill(body=f.read_bytes(),content_type=mimetypes.guess_type(str(f))[0] or 'application/octet-stream')
   route.abort()
  page.route('**/*',serve);page.goto('https://kx.test/capacity.html');page.locator('#month').fill('2027-01');page.locator('#month').dispatch_event('change')
  expect(page.locator('.month-roster thead th')).to_have_count(32)
  expect(page.locator('.month-roster thead th').nth(2)).to_have_class(__import__('re').compile('coverage-short'))
  if width==1440:assert page.locator('.roster-scroll').evaluate('(el)=>el.scrollWidth<=el.clientWidth+1'),'Whole month should fit desktop width'
  page.locator('[data-action=suggest]').click();expect(page.locator('.draft-review')).to_be_visible();expect(page.locator('.issue-group.critical')).to_have_count(1);expect(page.locator('.issue-table')).not_to_have_count(0)
  if os.environ.get('CAPACITY_SCREENSHOTS'):page.locator('.roster-panel').screenshot(path=f'/tmp/capacity-roster-refined-{width}.png')
  page.locator('[data-tab=people]').click();page.locator('#search').fill('олексанрд');expect(page.locator('.person-card')).to_have_count(1);expect(page.locator('.person-card')).to_contain_text('Oleksandr')
  page.locator('#search').fill('Дмитро');expect(page.locator('.person-card')).to_have_count(1);expect(page.locator('.person-card')).to_contain_text('Dmytro');page.locator('#search').fill('')
  page.locator('[data-tab=requests]').click();expect(page.locator('.request-card')).to_have_count(2);page.locator('[data-request-details=two]').click();expect(page.locator('.expanded-request')).to_contain_text('Семейная причина');assert page.locator('#unsafe').count()==0
  if os.environ.get('CAPACITY_SCREENSHOTS'):page.locator('section').last.screenshot(path=f'/tmp/capacity-requests-refined-{width}.png')
  page.locator('[data-tab=limits]').click();expect(page.locator('.warehouse-rules')).to_have_count(3);expect(page.locator('.warehouse-rules').first.locator('.rules-table').first.locator('tbody tr')).to_have_count(3)
  page.locator('[data-rule-period="LIBOC|2027-01-03|2027-01-31"]').click();expect(page.locator('#limit-scope')).to_have_value('range');expect(page.locator('#limit-date')).to_have_value('2027-01-03');expect(page.locator('#limit-end')).to_have_value('2027-01-31');page.locator('#limit-required').fill('7');page.locator('#limits button.primary').click();page.wait_for_function("window.calls.some(c=>c[0]==='limits')")
  saved=page.evaluate("window.calls.find(c=>c[0]==='limits')[2]");assert saved['dates']['2027-01-03']['required']==7 and saved['dates']['2027-01-31']['required']==7 and saved['dates']['2027-01-02']['required']==3
  if os.environ.get('CAPACITY_SCREENSHOTS'):page.locator('.rules-overview').screenshot(path=f'/tmp/capacity-rules-refined-{width}.png')
  page.locator('[data-tab=logs]').click();page.locator('.audit-details>summary').first.click();expect(page.locator('[data-change-kind=changed]')).to_have_count(1);expect(page.locator('[data-change-kind=removed]')).to_have_count(1);expect(page.locator('[data-change-kind=added]')).to_have_count(1)
  expect(page.locator('[data-change-kind=changed] .block-before')).to_contain_text('06:30');expect(page.locator('[data-change-kind=changed] .block-after')).to_contain_text('05:00');expect(page.locator('.audit-details').first).to_contain_text('Oleksandr Maksymets');expect(page.locator('.audit-feed pre')).to_have_count(0)
  page.locator('.audit-details>summary').nth(1).click();expect(page.locator('.rule-transition .block-before')).to_contain_text('2');expect(page.locator('.rule-transition .block-after')).to_contain_text('3')
  if os.environ.get('CAPACITY_SCREENSHOTS'):page.locator('.audit-feed').screenshot(path=f'/tmp/capacity-audit-refined-{width}.png')
  assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'),'Page should not overflow horizontally'
  assert not errors,errors
  page.close();print(f'Whole-month roster, grouped review, fuzzy Cyrillic search, range settings and visual audit passed at {width}px')
 browser.close()
