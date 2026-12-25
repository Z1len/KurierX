"""Offline-only UI smoke checks. Keep this file and synthetic data outside public/."""
from pathlib import Path
from urllib.parse import urlparse
import os
import shutil
import sys
import mimetypes

from playwright.sync_api import sync_playwright, expect

root = Path(__file__).parent / "public"
base = "https://kx.test/"
# Substitute only external services, so the real login flow, read and write
# adapters, views, and navigation run together without traffic to Firebase.
modules = {
    "firebase-app.js": """
export const initializeApp=()=>({}),deleteApp=async()=>{}
""",
    "firebase-auth.js": """
export const inMemoryPersistence={}, initializeAuth=()=>({}), signOut=async()=>{}
export async function signInWithEmailAndPassword(a,email,password) {
    a.currentUser={uid:email==='owner@example.test'?'dDUHublQoTccwtzPa1hmpyiDTd23':'ordinary'}
    return {user:a.currentUser}
}
""",
    "firebase-firestore.js": """
const now=Date.now(), date='2026-03-20', addr='Testovací 123/4', hash='b'.repeat(64)
const lesson={date,trainerName:'Eva Model',studentName:'Jan Žák',warehouse:'LIBOC',rounds:2,
    variant:80,score:17,start:'07:00',cycle:'OT',createdAt:now,finishedAt:now}
const deleted={...lesson,rev:1,action:'DELETE',reason:'Дубликат <img id="unsafe">',actor:'a',state:'DELETED'}
export const Timestamp={now:()=>Date.now()}
const source={
 'users/a':{firstName:'Eva',lastName:'Model',courierId:'T17',activationKeyId:'k',status:'ACTIVE',deviceId:'phone',uid:'a'},
 'devices/phone':{uid:'a',manufacturer:'Example',model:'Phone',androidVersion:15,appVersion:'2.6.0'},
 'activation_keys/k':{userId:'a',trainer:false,status:'USED',displayKey:'TEST',keySuffix:'TEST'},
 'operations/a/rings/2':{uid:'a',routeId:'2',date,startedAt:now,finishedAt:now,type:'OT',warehouse:'LIBOC',
    orders:[{name:'<b id="unsafe">Test</b>',address:addr,hash,tipHellers:3900,packages:6,lat:50.10,lon:14.5},
            {name:'Jan Example',address:addr,hash,tipHellers:1500,packages:7,lat:50.10,lon:14.5}]},
 'training/a/records/1':{...deleted,updatedAt:now},
 'training/a/history/1':{events:[{before:lesson,after:deleted,at:now,fromUid:'a',toUid:'a'}]},
 ['address_hints/'+hash+'/reports/a']:{tags:['NO_LIFT'],updatedAt:now},
 'addressEvents/1':{author:'a',action:'PUBLISH',hash,flags:['NO_LIFT'],createdAt:now}
}
const item=path=>({ref:{path},id:path.split('/').at(-1),exists:()=>path in source,data:()=>structuredClone(source[path])})
export const memoryLocalCache=()=>({}),initializeFirestore=()=>({}),terminate=async()=>{}
export const doc=(db,...parts)=>parts.join('/'), collection=(db,name)=>name,collectionGroup=collection
export const getDocFromServer=async path=>item(path),serverTimestamp=()=>Date.now()
export const query=x=>x, documentId=()=>{}, orderBy=()=>{}, limit=()=>{}
export const getDocsFromServer=async name=>{
   const docs=Object.keys(source).filter(path=>path.split('/').at(-2)===name).map(item)
   return {docs,size:docs.length}
}
export const runTransaction=async(db,fn)=>fn({
 get:async path=>item(path),set:(path,data)=>source[path]=data,
 update:(path,data)=>Object.assign(source[path],data),delete:path=>delete source[path]
})
"""
}


def serve(route):
    parsed = urlparse(route.request.url)
    name = parsed.path.split("/")[-1]
    if parsed.hostname == "kx.test" and name in {x.name for x in root.iterdir()} | {""}:
        file = root / (name or "index.html")
        mime = mimetypes.guess_type(str(file))[0]
        if file.suffix == ".mjs":
            mime = "application/javascript"
        route.fulfill(status=200, body=file.read_bytes(), content_type=mime + "; charset=utf-8")
    elif parsed.hostname == "kx.test" and parsed.path == "/firebase-config.json":
        route.fulfill(status=200, json={"projectId": "kurierx-94dad", "apiKey": "x"*32})
    elif parsed.hostname == "www.gstatic.com" and name in modules:
        route.fulfill(status=200, body=modules[name], content_type="application/javascript",
                      headers={"Access-Control-Allow-Origin": "*"})
    else:
        route.fulfill(status=404, body="")


def run(browser, w, height):
    errors = []
    page = browser.new_page(viewport={"width": w, "height": height})
    page.set_default_timeout(5000)
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.route("**/*", serve)
    page.goto(base)
    el = page.locator

    def click(action):
        el('[data-act="' + action + '"]:visible').first.click()
        if action == "close":
            expect(el("dialog")).not_to_be_visible()
            expect(el("#dialogBody > *")).to_have_count(0)

    def tab(key):
        el('nav [data-id="' + key + '"]').click()
        assert page.evaluate("document.documentElement.scrollWidth <= window.innerWidth+2"), key

    def submit(form):
        el('dialog form[data-save="' + form + '"] button:not([type=button])').click()
        expect(el("dialog")).not_to_be_visible()
        expect(el('#dialogBody > *')).to_have_count(0)
        expect(el('[data-act=sync]')).to_be_enabled()

    def signin(user):
        el('#auth [name=email]').fill(user + "@example.test")
        el('#auth [name=password]').fill("synthetic")
        el('#auth button').click()

    expect(el("#auth button")).to_be_enabled()
    expect(el("#config")).to_have_count(0)
    signin("courier")
    expect(el('#fail')).to_contain_text("только владельцу")
    expect(el('#panel')).not_to_be_visible()
    signin("owner")
    expect(el("#body")).to_contain_text("54 Kč")
    assert page.evaluate("Object.keys(localStorage).length===0 && sessionStorage.length===0")
    tab("people")
    click("person")
    click("role")
    submit("confirm")
    expect(el("#body")).to_contain_text("Školitel")
    tab("blocks")
    click("request")
    submit("confirm")
    click("recall")
    submit("confirm")
    expect(el("#body")).not_to_contain_text("Отозвать запрос")
    tab("rings")
    click("ring")
    expect(el("button.pin")).to_have_count(2)
    el("button.pin").last.click()
    expect(el(".stop.active")).to_contain_text("Jan Example")
    assert el("#unsafe").count() == 0
    click("close")
    tab("orders")
    el("#q").fill("jan")
    expect(el(".stats")).to_contain_text("15 Kč")
    click("clear")
    tab("addresses")
    click("address")
    el('[name=note]').fill("Тестовая заметка")
    submit("note")
    expect(el("#body")).to_contain_text("Тестовая заметка")
    click("address")
    click("drop-note")
    submit("confirm")
    expect(el("#body")).not_to_contain_text("Тестовая заметка")
    tab("records")
    expect(el("#body")).to_contain_text("17 / 20")
    click("forms")
    el('[name=formUrl]').fill("https://example.test/guide")
    submit("forms")
    expect(el('#body')).to_contain_text("Обучений · 0")
    click("lesson")
    expect(el('#changes')).to_contain_text("Дубликат")
    expect(el('#changes')).to_contain_text("Удалено школителем")
    assert el("#unsafe").count() == 0
    assert el("dialog").evaluate("(d)=>d.scrollWidth <= d.clientWidth+2")
    click("restore-lesson")
    submit("confirm")
    expect(el('#body')).to_contain_text("Обучений · 1")
    click("lesson")
    click("edit-lesson")
    el('dialog [name=rounds]').fill('5')
    el('dialog [name=date]').fill('2026-03-21')
    el('dialog [name=score]').fill('0')
    submit("lesson")
    expect(el('#body')).to_contain_text("OT × 5")
    expect(el('#body')).to_contain_text("0 / 20")
    click("lesson")
    expect(el('#changes details')).to_have_count(3)
    click("revert-before")
    submit("confirm")
    expect(el('#body')).to_contain_text("OT × 2")
    expect(el('#body')).to_contain_text("17 / 20")
    click("lesson")
    click("purge-lesson")
    assert not el('dialog form').evaluate("(f)=>f.checkValidity()")
    el('dialog input[type=checkbox]').check()
    submit("confirm")
    expect(el('#body')).not_to_contain_text("Jan Žák")
    tab("keys")
    click("issue")
    el('[name=trainer]').check()
    el('dialog form button').click()
    expect(el('[data-act=sync]')).to_be_enabled()
    expect(el("dialog[open] #value")).to_contain_text("KX-")
    expect(el("dialog[open] .badge.orange")).to_have_text("Školitel")
    click("close")
    tab("logs")
    expect(el('#body')).to_contain_text("Нет лифта")
    click("logout")
    expect(el("#auth")).to_be_visible()
    page.close()
    assert not errors, errors
    print(f"KX Control UI checked at {w}x{height} with synthetic data")


if __name__ == "__main__":
    with sync_playwright() as p:
        binary = os.environ.get("CHROME_BIN") or shutil.which("google-chrome")
        browser = p.chromium.launch(executable_path=binary)
        try:
            for width, h in [(1440, 900), (390, 844)]:
                run(browser, width, h)
        except Exception as error:
            print(error, file=sys.stderr)
            raise
        finally:
            browser.close()
