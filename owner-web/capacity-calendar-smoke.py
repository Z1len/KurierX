"""Synthetic coverage colors and read-only day planning checks."""
import os,shutil,importlib.util,mimetypes
from pathlib import Path
from urllib.parse import urlparse
from playwright.sync_api import sync_playwright,expect
ROOT=Path(__file__).parent/'public'
spec=importlib.util.spec_from_file_location('smoke',ROOT.parent/'capacity-smoke.py');m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
mock=m.MOCK.replace('let session=', 'let session=')
mock=mock.replace("const watch=value", """config[0].dates={'2027-01-02':{required:2,slots:[{start:390,limit:4}]} };
const fixtures=[{id:'one',uid:'a',status:'PENDING',sequence:1,days:[{date:'2027-01-02',kind:'WORK',start:390,rings:4,reason:''}]},{id:'two',uid:'b',status:'PENDING',sequence:2,days:[{date:'2027-01-02',kind:'IMPORTANT',start:0,rings:0,reason:'Семейная причина'}]}];
const watch=value""")
mock=mock.replace('watchRequests:(m,cb)=>watch([])(cb)','watchRequests:(m,cb)=>watch(fixtures)(cb)').replace("assignments:{a:[]}","assignments:{a:[{date:'2027-01-03',warehouse:'LIBOC',start:390,rings:4}]}")
with sync_playwright() as pw:
 browser=pw.chromium.launch(executable_path=os.environ.get('CHROME_BIN') or shutil.which('google-chrome'))
 for width in [1440,390]:
  page=browser.new_page(viewport={'width':width,'height':1000});errors=[];page.on('pageerror',lambda e:errors.append(str(e)))
  def serve(route):
   path=urlparse(route.request.url).path
   if path=='/capacity/store.mjs':return route.fulfill(body=mock,content_type='text/javascript')
   f=ROOT/path.lstrip('/')
   if f.is_file():return route.fulfill(body=f.read_bytes(),content_type=mimetypes.guess_type(str(f))[0] or 'application/octet-stream')
   route.abort()
  page.route('**/*',serve);page.goto('https://kx.test/capacity.html');page.locator('#month').fill('2027-01');page.locator('#month').dispatch_event('change')
  expect(page.locator('[data-focus]')).to_have_count(31)
  expect(page.locator('[data-focus="2027-01-02"]')).to_have_class(__import__('re').compile('short'))
  expect(page.locator('[data-focus="2027-01-03"]')).to_have_class(__import__('re').compile('extra'))
  expect(page.locator('[data-focus="2027-01-04"]')).to_have_class(__import__('re').compile('covered'))
  page.locator('[data-focus="2027-01-02"]').click()
  cols=page.locator('.day-columns>div');expect(cols.nth(0)).to_contain_text('Тест 1');expect(cols.nth(1)).to_contain_text('Другой Курьер');expect(cols.nth(1)).to_contain_text('Семейная причина');expect(cols.nth(2)).to_contain_text('Тест 1')
  assert not page.evaluate('window.calls.length'),'Read-only day view must not write or publish'
  page.locator('[data-settings-date]').click();expect(page.locator('#limit-date')).to_be_enabled();expect(page.locator('#limit-required')).to_have_value('2')
  page.locator('[data-tab=limits]').click();expect(page.locator('#limit-date')).to_be_enabled()
  page.locator('[data-tab=board]').click()
  assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), 'Horizontal page overflow'
  if os.environ.get('CAPACITY_SCREENSHOTS'):page.screenshot(path=f'/tmp/capacity-calendar-{width}.png',full_page=True)
  page.locator('[data-tab=requests]').click();expect(page.locator('.request-card')).to_have_count(2);page.locator('[data-status=APPROVED]').click();expect(page.locator('.request-card')).to_have_count(0)
  assert not errors,errors
  page.close();print(f'Calendar coverage colors, wishes, recommendations, request filters and date settings passed at {width}px')
 browser.close()
