// Canonicalization and address namespace mirror AddressHints.kt on Android.
export const OWNER = 'dDUHublQoTccwtzPa1hmpyiDTd23'
export const flags = {
  NO_LIFT:'Нет лифта', LIFT:'Есть лифт', FLATS:'Многоквартирный',
  HOUSE:'Частный дом', PARKING:'Проблемы с парковкой', WALK:'Далеко пешком'
}
export const warehouses = {LIBOC:'Liboc', CHRASTANY:'Chrášťany', HORNI_POCERNICE:'Horní Počernice'}
export const warehouse = key => warehouses[key] ?? key
export const norm = s => String(s ?? '').toLowerCase().normalize('NFD').replace(/\p{Mn}+/gu,'')
export const canonical = text => norm(text).replace(/\b(\d{3})\s+(\d{2})\b/g,'$1$2').replace(/[^a-z0-9]+/g,' ').trim()
export async function digest(value) {
  const bytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value))
  return Array.from(new Uint8Array(bytes), x => x.toString(16).padStart(2,'0')).join('')
}
export const addressId = text => digest('kurierx.hints.v1|' + canonical(text))
export function newKey() {
  const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'
  const code = Array.from(crypto.getRandomValues(new Uint8Array(12)), n => alphabet[n % 32]).join('')
  return 'KX-' + code.match(/.{4}/g).join('-')
}
export const escape = s => String(s ?? '').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'})[c])
export const sum = (rows, key) => rows.reduce((a,b) => a + (Number(b[key]) || 0),0)
export const userName = u => u ? [u.firstName,u.lastName].join(' ').trim() || u.courierId || u.uid : ''
export const match = (q, ...fields) => {
  const hay = norm(fields.join(' '))
  return norm(q).trim().split(/\s+/).every(t => hay.includes(t))
}
export const dateFilter = (date, f) => date && (!f.from || date >= f.from) && (!f.to || date <= f.to)
export const monthFilter = (month, f) => month && (!f.from || month >= f.from.slice(0,7)) && (!f.to || month <= f.to.slice(0,7))
export function filterData(data, f) {
  const users = new Map(data.users.map(u => [u.uid,u]))
  const person = uid => [userName(users.get(uid)), users.get(uid)?.courierId, uid].join(' ')
  const allowed = uid => !f.uid || uid === f.uid
  const hits = new Set()
  const rings = [], orders = [], blocks = [], records = []
  for (const r of data.rings) {
    if (!allowed(r.uid) || !dateFilter(r.date, f) || !Array.isArray(r.orders)) continue
    const base = [person(r.uid),r.routeId,r.date,r.type,warehouse(r.warehouse)].join(' ')
    const all = match(f.q,base)
    const group = r.orders.map((o,i) => ({...o, n:i+1, ring:r, uid:r.uid, date:r.date}))
    const found = all ? group : group.filter(o => match(f.q,base,o.address,o.name,o.cargo,o.hash))
    if (all || found.length) {
      rings.push({...r,count:r.orders.length,total:sum(r.orders,'tipHellers')})
      hits.add(r.uid)
      orders.push(...found)
    }
  }
  for (const m of data.months) {
    if (!allowed(m.uid) || !monthFilter(m.month,f) || !Array.isArray(m.blocks)) continue
    for (const b of m.blocks) {
      if (!dateFilter(b.date,f) || !match(f.q,person(m.uid),b.date,warehouse(b.warehouse))) continue
      blocks.push({...b,uid:m.uid})
      hits.add(m.uid)
    }
  }
  for (const t of data.records) {
    if (allowed(t.uid) && dateFilter(t.date,f) && match(f.q, person(t.uid), t.trainerName,t.studentName,t.warehouse,t.date)) {
      records.push(t)
      hits.add(t.uid)
    }
  }
  const metrics = new Map()
  function metric(uid) {
    if (!metrics.has(uid)) metrics.set(uid,{uid, rings:0,blocks:0,count:0,total:0})
    return metrics.get(uid)
  }
  for (const r of rings) metric(r.uid).rings++
  for (const b of blocks) metric(b.uid).blocks++
  for (const o of orders) {
    const m = metric(o.uid)
    m.count++
    m.total += Number(o.tipHellers) || 0
  }
  const people = data.users.filter(u => allowed(u.uid) && (hits.has(u.uid) || match(f.q,person(u.uid),u.deviceId,u.activationKeyId,u.status)))
    .map(u => ({...u,...metric(u.uid)}))
  return {rings,orders,blocks,records,people,metrics,person}
}
export const checkedUrl = s => {
  if (!s?.trim()) return ''
  const u = new URL(s)
  if (u.protocol !== 'https:' || u.username || u.password) throw Error('Укажи защищённую ссылку HTTPS')
  return u.href
}

// Firestore rules validate the document envelope, not every item in nested arrays.
// Keep totals, markup and date sorting independent of untrusted per-device shapes.
export function validateTeam(collection,doc) {
  function text(s) { return typeof s === 'string' ? s.slice(0,512) : '' }
  function num(n) { return Number.isSafeInteger(n) ? n : null }
  if (collection==='rings') {
    doc.warehouse=text(doc.warehouse)
    doc.type=text(doc.type)
    doc.startedAt=num(doc.startedAt)
    doc.finishedAt=num(doc.finishedAt)
    doc.orders=Array.isArray(doc.orders)?doc.orders.filter(item=>item&&typeof item==='object').map(item=>({
      name:text(item.name), address:text(item.address), hash:text(item.hash),
      cargo:text(item.cargo), floor:text(item.floor), window:text(item.window),
      packages:num(item.packages), tipHellers:num(item.tipHellers),
      lat:Number.isFinite(item.lat)?item.lat:null,lon:Number.isFinite(item.lon)?item.lon:null
    })):[]
  } else if(collection==='months') {
    doc.blocks=Array.isArray(doc.blocks)?doc.blocks.filter(item=>item&&typeof item==='object').map(item=>({
      date:text(item.date), start:num(item.start), rings:num(item.rings), warehouse:text(item.warehouse)
    })):[]
  } else if(collection==='addressEvents') {
    doc.flags=Array.isArray(doc.flags)?doc.flags.filter(x=>typeof x==='string'):[]
  } else if(collection==='records') {
    if(!Number.isInteger(doc.score))delete doc.finishedAt
  }
}
