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
      const aggregate=Number.isInteger(r.orderCount)&&r.orders.length===0
      rings.push({...r,aggregate,count:aggregate?r.orderCount:r.orders.length,total:aggregate?(Number(r.tipHellers)||0):sum(r.orders,'tipHellers')})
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
  for (const r of rings) {
    const m=metric(r.uid);m.rings++
    if(r.aggregate){m.count+=r.orderCount;m.total+=Number(r.tipHellers)||0}
  }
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
    for(const key of ['orderCount','packages','tipHellers'])if(!Number.isSafeInteger(doc[key]))delete doc[key]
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

// Shared by the record editor and transactions. Empty optional fields remove
// a test value, while 0 is a valid result. Never write UI metadata to a record.
export function lessonVersion(before,patch,mode,now) {
  const revert=mode==='REVERT'
  if(!['OWNER_EDIT','RESTORE','REVERT'].includes(mode)) throw Error('Неизвестное действие')
  const src=revert?patch:{...before,...patch}
  const text=s=>String(s??'').trim().replace(/\s+/gu,' ')
  const name=s=>{
    s=text(s)
    if(s.length>100 || !/^[\p{L} .’'-]+$/u.test(s) || s.split(' ').length<2 ||
       !s.split(' ').every(part=>/\p{L}/u.test(part))) throw Error('Укажи имя и фамилию ученика и наставника')
    return s
  }
  const number=(s,min,max,label)=>{
    if(!/^\d+$/.test(String(s)) || +s<min || +s>max)throw Error(label+' · от '+min+' до '+max)
    return +s
  }
  const result={studentName:name(src.studentName),trainerName:name(src.trainerName),
    date:src.date,start:src.start,warehouse:text(src.warehouse),cycle:src.cycle,
    rounds:number(src.rounds,0,99,'Колец'),createdAt:before.createdAt,
    rev:(before.rev??0)+1,action:mode==='OWNER_EDIT'?'OWNER_EDIT':'RESTORE',
    state:mode==='RESTORE'?'ACTIVE':(src.state==='DELETED'?'DELETED':'ACTIVE'),
    actor:OWNER,reason:mode==='OWNER_EDIT'?String(patch.reason??'').trim().slice(0,240):''}
  if(!/^\d{4}-\d{2}-\d{2}$/.test(src.date) || !Number.isFinite(Date.parse(src.date)) ||
      new Date(src.date).toISOString().slice(0,10)!==src.date) throw Error('Проверь дату обучения')
  if(!/^([01]\d|2[0-3]):[0-5]\d$/.test(src.start)) throw Error('Проверь время начала')
  if(result.warehouse.length<2 || result.warehouse.length>60) throw Error('Укажи склад')
  if(!['OT','REG'].includes(src.cycle)) throw Error('Выбери OT или REG')
  if(text(src.variant)) result.variant=number(src.variant,1,100,'Вариант')
  if(text(src.score)) {
    if(!result.variant)throw Error('Для результата укажи вариант теста')
    result.score=number(src.score,0,20,'Балл')
    result.finishedAt=(revert?patch:before).finishedAt??now
  }
  return result
}
export function sameLesson(row,fresh) {
  if(!fresh)return false
  const fields=['rev','state','action','actor','reason','studentName','trainerName','date','start','warehouse',
    'cycle','rounds','variant','score','createdAt','finishedAt','updatedAt']
  return fields.every(k=>row[k]===fresh[k] || (row[k]?.isEqual?.(fresh[k])??false))
}
export function lessonStats(records) {
  const active=records.filter(t=>t.state!=='DELETED')
  const completed=active.filter(t=>Number.isInteger(t.score))
  return {active:active.length,deleted:records.length-active.length,completed:completed.length,
    average:completed.length?sum(completed,'score')/completed.length:null}
}

export function activityTotals(visible){const aggregate=visible.rings.filter(r=>r.aggregate);return {count:visible.orders.length+sum(aggregate,'count'),tips:sum(visible.orders,'tipHellers')+sum(aggregate,'total')}}
