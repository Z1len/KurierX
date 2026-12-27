import {activityTotals} from './model.mjs?v=270.2'
import {OWNER, flags, userName, norm, escape as h, warehouse, filterData, sum, match, addressId, dateFilter, lessonStats} from './model.mjs?v=270.2'
import {connect, config, resolveProject, saveProject, devHost} from './store.mjs?v=270.2'
import {streetMap,mercator} from './map.mjs?v=270.2'

const $ = s=>document.querySelector(s), $$=s=>Array.from(document.querySelectorAll(s))
const auth=$('#auth'), detail=$('#detail'), toast=$('#toast')
const sections={
  home:['Сводка','M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z'],
  people:['Курьеры','M14 21v-2a6 6 0 0 0-12 0v2 M12 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0 M16 4a4 4 0 0 1 0 7.5 M17 14q5 1 5 7'],
  blocks:['Блоки','M3 5h18v16H3z M3 10h18 M8 3v4 M16 3v4 M7 14h3 M14 14h3 M7 17h3'],
  rings:['Кольца','M7 6a2 2 0 1 1-4 0 2 2 0 0 1 4 0 M7 6h10a3 3 0 1 1 0 6H7a3 3 0 1 0 0 6h10 M21 18a2 2 0 1 1-4 0 2 2 0 0 1 4 0'],
  orders:['Заказы','M3 7l9-5 9 5v10l-9 5-9-5z M3 7l9 5 9-5 M12 12v10 M8 4l9 5'],
  addresses:['Адреса','M12 22S4 14 4 9a8 8 0 0 1 16 0q0 5-8 13z M15 9a3 3 0 1 1-6 0 3 3 0 0 1 6 0'],
  records:['Школение','M2 8l10-5 10 5-10 5z M6 10v7q6 5 12 0v-7 M22 8v9'],
  keys:['Ключи','M12 12a6 6 0 1 1-3-3L16 2h6v5h-3v3h-3l-4 3z M6 16h1'],
  logs:['Журнал','M3 11a9 9 0 1 1 3 8 M3 4v7h6 M12 7v5l4 2']
}
const collections={
  users:'Пользователи',activation_keys:'Ключи',devices:'Устройства',teamRequests:'Запросы',
  months:'Календарь',rings:'Кольца',records:'Обучение',trainingConfig:'Формы',reports:'Метки',points:'Точки',
  ownerNotes:'Заметки',addressEvents:'Журнал адресов',audit_log:'Журнал владельца'
}
const groups=['months','rings','records','reports','points']
let data={},failed=[],api=null,view='home',f,visible,users,keys,addresses,pages={},ordersBy={},busy=false
let aggregate='day'
let mapView, toastTimer,idleTimer,lastActivity=Date.now(),exiting=false
const timeZone='Europe/Prague'
const today=(d=new Date())=>d.toLocaleDateString('sv-SE',{timeZone})
const date=s=>s?.split?.('-').reverse().join('.') || '—'
const datetime=t=>t?.toDate?.() || (Number.isFinite(t) && t>0?new Date(t):null)
const time=t=>datetime(t)?.toLocaleTimeString('ru-RU',{timeZone,hour:'2-digit',minute:'2-digit'}) || '—'
const stamp=t=>datetime(t)?.toLocaleString('ru-RU',{timeZone,dateStyle:'short',timeStyle:'short'}) || '—'
const duration=n=>Number.isInteger(n)?[Math.floor(n/60),n%60].map(x=>String(x).padStart(2,'0')).join(':'):'—'
const money=v=>v==null?'—':(v/100).toLocaleString('ru-RU',{maximumFractionDigits:2})+' Kč'
const tags=values=>Array.isArray(values)?values.map(t=>flags[t]||t).join(' · '):''
const person=uid=>uid===OWNER?'Владелец':userName(users?.get(uid)) || uid || '—'
const userId=uid=>users.get(uid)?.courierId || String(uid || '').slice(0,8)
const badge=(s,c='')=>`<span class="badge ${c}">${h(s)}</span>`
const trainer=()=>badge('Školitel','orange')
const btn=(a,t,id='',c='')=>`<button type="button" class="${c}" data-act="${a}" data-id="${h(id)}">${h(t)}</button>`
const personLink=uid=>btn('person',person(uid),uid,'link')+`<small>#${h(userId(uid))}</small>`
const opt=(v,label,selected=false)=>`<option value="${h(v)}" ${selected?'selected':''}>${h(label)}</option>`
const field=(label,key,value='',type='text',extra='')=>`<label>${h(label)}<input name="${key}" type="${type}" value="${h(value)}" ${extra}></label>`
const box=(title,body,ops='')=>`<section class="card stack"><div class="spread"><h2>${h(title)}</h2>${ops}</div>${body}</section>`
const nums=stats=>`<div class="stats">${stats.map(([a,b])=>`<div class="stat"><small>${h(a)}</small><strong>${h(b)}</strong></div>`).join('')}</div>`
const blank=msg=>`<div class="empty">${h(msg || 'По заданным условиям ничего нет')}</div>`
const status=s=>badge(({ACTIVE:'Активен',FROZEN:'Заморожен',BLACKLISTED:'Блокировка',REVOKED:'Отозван',UNUSED:'Свободен',USED:'Выдан'})[s]||s,s==='ACTIVE'||s==='UNUSED'?'positive':'')
const addressesText=r=>addresses.get(r.hash)?.address||r.hash||'—'
const keyOf=u=>keys.get(u.activationKeyId)
const pending=uid=>data.teamRequests.find(t=>t._id===uid)
const roleBtn=k=>k && ['USED','UNUSED'].includes(k.status)?btn('role',k.trainer?'Снять Školitel':'Дать Školitel',k._id):''
const metricsFor=uid=>visible.metrics.get(uid)||{rings:0,count:0,blocks:0,total:0}
const ringLink=r=>btn('ring','Кольцо №'+r.routeId,r._path,'link')
const messages={
  'auth/invalid-email':'Проверь email','auth/invalid-credential':'Неверный email или пароль',
  'auth/too-many-requests':'Слишком много попыток. Подожди и повтори вход.',
  'auth/network-request-failed':'Нет связи с Firebase','permission-denied':'Доступ запрещён правилами Firestore',
  'auth/invalid-api-key':'Проверь конфигурацию Firebase','unavailable':'Нет связи с сервером'
}
const describe=e=>messages[e?.code] || (e?.code?'Сбой Firebase · '+e.code:e?.message || 'Не удалось сохранить')
function notify(text) {
  clearTimeout(toastTimer)
  ;(detail.open?detail:document.body).append(toast)
  toast.textContent=text
  toast.hidden=false
  toastTimer=setTimeout(()=>toast.hidden=true,4700)
}
function modal(title,body,wide=false) {
  mapView?.stop()
  mapView=null
  detail.classList.toggle('wider',wide)
  $('#dialogBody').innerHTML=`<div class="spread top"><h2>${h(title)}</h2>${btn('close','Закрыть')}</div>${body}`
  if(!detail.open) detail.showModal()
  detail.scrollTop=0
}
detail.addEventListener('close',()=>{
  // The dialog close event runs in a later animation frame. A different
  // dialog may already own the same DOM node after a quick response.
  if(detail.open || exiting)return
  mapView?.stop()
  mapView=null
  viewedLesson=null
  confirmAction=null
  $('#dialogBody').replaceChildren()
  document.body.append(toast)
})
function signOut() {
  if(exiting) return
  exiting=true
  clearInterval(idleTimer)
  document.body.replaceChildren()
  api?.close().catch(()=>{})
  location.replace(location.pathname)
}
for (const event of ['pointerdown','keydown','wheel','touchstart']) document.addEventListener(event,()=>{
  if (!api)return
  if (Date.now()-lastActivity>=1200000) signOut()
  else lastActivity=Date.now()
},{passive:true})
window.addEventListener('pagehide',()=>{if(api){document.body.replaceChildren();api.close().catch(()=>{})}})
window.addEventListener('pageshow',e=>{if(e.persisted)location.reload()})
document.addEventListener('visibilitychange',()=>{
  if (api && Date.now()-lastActivity>=1200000) signOut()
})

async function login() {
  const values=await resolveProject()
  if (!devHost()) {
    $('#config').remove()
    if (!values || !window.isSecureContext || window.self!==window.top) {
      $('#fail').textContent='Вход заблокирован. Проверь конфигурацию сервера и подключение HTTPS.'
      return
    }
    const label=document.createElement('small')
    label.textContent='Проект · '+values.projectId
    $('#auth button').before(label)
  } else if(values){
    auth.elements.project.value=values.projectId
    auth.elements.api.value=values.apiKey
  }else $('#config').open=true
  $('#auth button').disabled=false
  auth.onsubmit=async e=>{
    e.preventDefault()
    if(busy)return
    busy=true
    $('#auth button').disabled=true
    $('#fail').textContent='Проверяем права владельца…'
    try {
      const project=devHost()?config({projectId:auth.elements.project.value.trim(),apiKey:auth.elements.api.value.trim()}):values
      const pass=auth.elements.password.value
      auth.elements.password.value=''
      api=await connect(project,auth.elements.email.value.trim(),pass)
      saveProject(project)
      $('#login').remove()
      $('#panel').hidden=false
      lastActivity=Date.now()
      idleTimer=setInterval(()=>{if(Date.now()-lastActivity>=1200000)signOut()},15000)
      init()
      await sync()
    } catch (e) {
      if(api) {notify(describe(e));return}
      $('#fail').textContent=describe(e)
      $('#auth button').disabled=false
    } finally {busy=false}
  }
}
function init() {
  $('nav').innerHTML=Object.entries(sections).map(([v,[label,path]])=>`<button data-act="view" data-id="${v}">
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="${path}"/></svg>${label}</button>`).join('')
  $('#period').innerHTML=['Сегодня','7 дней','Этот месяц','Все даты'].map((t,i)=>btn('period',t,i)).join('')+
    '<input aria-label="Выбрать месяц" id="month" type="month">'
  let searchTimer
  $('#q').oninput=()=>{clearTimeout(searchTimer);pages={};searchTimer=setTimeout(render,90)}
  for(const key of ['uid','from','to']) $('#'+key).onchange=()=>{
    if(key!=='uid')$('#month').value=''
    pages={}
    render()
  }
  $('#month').onchange=e=>setMonth(e.target.value)
}
function setMonth(v) {
  const [y,m]=v.split('-').map(Number)
  if (v && (!Number.isInteger(y) || !Number.isInteger(m) || m<1 || m>12))return notify('Выбери месяц')
  $('#from').value=v?v+'-01':''
  $('#to').value=v?v+'-'+new Date(Date.UTC(y,m,0)).getUTCDate():''
  $('#month').value=v
  pages={}
  render()
}
function period(id) {
  const d=today()
  $('#month').value=''
  if(id===2) return setMonth(d.slice(0,7))
  $('#from').value=id===3?'':id===1?today(new Date(Date.parse(d+'T12:00Z')-6*86400000)):d
  $('#to').value=id===3?'':d
  pages={}
  render()
}
function updateIndex() {
  users=new Map(data.users.map(u=>[u.uid,u]))
  keys=new Map(data.activation_keys.map(k=>[k._id,k]))
  addresses=new Map()
  function index(hash,address='') {
    if(!addresses.has(hash))addresses.set(hash,{hash,address,orders:[],reports:[],points:[]})
    const a=addresses.get(hash)
    if(address)a.address=address
    return a
  }
  for(const r of data.rings)if(Array.isArray(r.orders))for(const o of r.orders) {
    if(o.hash)index(o.hash,o.address).orders.push({o,r})
  }
  for(const v of data.ownerNotes)index(v._id,v.address).note=v.note
  for(const k of ['reports','points'])for(const x of data[k])index(x.hash)[k].push(x)
  const uid=$('#uid').value
  $('#uid').innerHTML=opt('','Все курьеры')+data.users.sort((a,b)=>person(a.uid).localeCompare(person(b.uid),'ru'))
    .map(u=>opt(u.uid,person(u.uid)+' · #'+u.courierId,u.uid===uid)).join('')
}
async function sync() {
  $('#stamp').textContent='Синхронизация…'
  if(!users)$('#body').innerHTML=blank('Загружаем данные курьеров…')
  $('[data-act=sync]').disabled=true
  const next={},errors=[]
  const queue=Object.keys(collections)
  async function fetchNext() {
    while(queue.length && !exiting) {
      const name=queue.shift()
      try {next[name]=await api.load(name,groups.includes(name))}
      catch(e) {errors.push(name);next[name]=[]}
    }
  }
  await Promise.all(Array.from({length:5},fetchNext))
  if(exiting)return
  if(errors.includes('users')) {signOut();return}
  data=next
  failed=errors
  updateIndex()
  $('#stamp').textContent='KX / Прага · '+(failed.length?'часть данных недоступна':'обновлено '+time(Date.now()))
  $('[data-act=sync]').disabled=false
  render()
}
function navigate(id,uid) {
  if(detail.open)detail.close()
  if(uid!==undefined){$('#uid').value=uid;$('#q').value=''}
  view=id
  pages={}
  render()
  $('nav button.active')?.scrollIntoView({block:'nearest',inline:'center'})
  window.scrollTo(0,0)
}
function table(headers,rows) {
  if(!rows.length)return blank()
  return `<div class="table"><table><thead><tr>${headers.map(x=>`<th>${h(x)}</th>`).join('')}</tr></thead><tbody>${
    rows.map(cells=>`<tr>${cells.map((c,i)=>`<td data-label="${h(headers[i])}"><div>${c}</div></td>`).join('')}</tr>`).join('')
  }</tbody></table></div>`
}
const ordering={
  new:['Сначала новые',(a,b)=>String(b.date).localeCompare(String(a.date)) || (b.startedAt??b.ring?.startedAt??0)-(a.startedAt??a.ring?.startedAt??0) || (a.n||a.start||0)-(b.n||b.start||0)],
  old:['Сначала старые',(a,b)=>-ordering.new[1](a,b)],
  cash:['Больше чаевых',(a,b)=>(b.total??b.tipHellers??0)-(a.total??a.tipHellers??0)],
  count:['Больше заказов',(a,b)=>b.count-a.count],
  bags:['Больше пакетов',(a,b)=>b.packages-a.packages],
  blocks:['Больше блоков',(a,b)=>b.blocks-a.blocks],
  name:['По фамилии',(a,b)=>String(a.lastName).localeCompare(String(b.lastName),'ru')],
  student:['По ученику',(a,b)=>String(a.studentName).localeCompare(String(b.studentName),'cs')]
}
function listing(id,title,rows,labels,row,sort=[],tools='') {
  const total=rows.length,size=30,last=Math.max(0,Math.ceil(total/size)-1)
  const page=Math.min(pages[id]||0,last)
  const ord=ordersBy[id] || sort[0]
  if(ord) rows=[...rows].sort(ordering[ord][1])
  const filter=sort.length?`<select aria-label="Сортировка" data-sort="${id}">${sort.map(x=>opt(x,ordering[x][0],ord===x)).join('')}</select>`:''
  const pager=last>0?`<div class="row">${page?btn('prev','← Назад',id):''}<small>${page+1} / ${last+1}</small>${page<last?btn('next','Далее →',id):''}</div>`:''
  return box(title+' · '+total,table(labels,rows.slice(page*size,(page+1)*size).map(row))+pager,`<div class="row">${tools}${filter}</div>`)
}
function summary() {
  const totals=activityTotals(visible);return nums([['Блоков',visible.blocks.length],['Колец',visible.rings.length],['Заказов',totals.count],['Чаевые',money(totals.tips)]])
}
function daily() {
  const days=new Map()
  function day(date) {
    if (aggregate==='month') date=date.slice(0,7)
    if(!days.has(date))days.set(date,{date,count:0,total:0,blocks:0,rings:0})
    return days.get(date)
  }
  for (const o of visible.orders){day(o.date).count++;day(o.date).total+=Number(o.tipHellers)||0}
  for (const b of visible.blocks)day(b.date).blocks++
  for (const r of visible.rings){const d=day(r.date);d.rings++;if(r.aggregate){d.count+=r.count;d.total+=r.total}}
  if (!days.size) return box('Динамика',blank('Нет данных за выбранный период. Проверь фильтры и синхронизацию.'))
  const list=[...days.values()].sort(ordering.new[1]),sample=list.slice(0,31).reverse(), peak=Math.max(1,...sample.map(r=>r.count))
  const chart=`<div class="chart">${sample.map(r=>`<button data-act="${aggregate}" data-id="${h(r.date)}" title="${h(date(r.date))} · ${money(r.total)}" class="bar" style="height:${r.count/peak*80}%"><span>${r.count}</span></button>`).join('')}</div>
    <div class="spread"><small>${h(date(sample[0].date))}</small><small>${h(date(sample.at(-1).date))}</small></div>`
  const monthly=aggregate==='month'
  const controls='<div class="row">'+btn('aggregate','Дни','day',monthly?'':'active')+btn('aggregate','Месяцы','month',monthly?'active':'')+'</div>'
  return box('Динамика заказов',chart,controls)+
    listing(aggregate,monthly?'По месяцам':'По дням',list,[monthly?'Месяц':'Дата','Блоки','Кольца','Заказы','Чаевые'],r=>[btn(aggregate,date(r.date),r.date,'link'),r.blocks,r.rings,r.count,money(r.total)],['new','old','cash','count'])
}
function people() {
  return listing('users','Курьеры',visible.people,['Курьер','Статус','Блоки','Кольца','Заказы','Чаевые','Доступ'],u=>[
    personLink(u.uid),status(u.status),u.blocks,btn('courier-rings',u.rings+' →',u.uid,'link'),u.count,money(u.total),keyOf(u)?.trainer?trainer():'Курьер'
  ],['count','cash','blocks','name'])
}
function rings() {
  return listing('rings','Кольца',visible.rings,['Дата','Курьер','Кольцо','Склад','Заказы','Чаевые','Карта'],r=>[
    h(date(r.date))+`<small>${time(r.startedAt)} – ${time(r.finishedAt)}</small>`,personLink(r.uid),ringLink(r)+`<small>${h(r.type)}</small>`,
    h(warehouse(r.warehouse)),r.count,money(r.total),btn('ring','Открыть',r._path)
  ],['new','old','cash','count'])
}
function orders() {
  const paid=visible.orders.filter(o=>Number.isSafeInteger(o.tipHellers))
  const withTip=paid.filter(o=>o.tipHellers>0)
  const amount=sum(paid,'tipHellers')
  const average=paid.length?money(Math.round(amount/paid.length)):'—'
  const biggest=paid.length?money(paid.reduce((max,o)=>Math.max(max,o.tipHellers),0)):'—'
  const tips=paid.length?'<div class="row">'+badge('С чаевыми · '+withTip.length,'positive')+badge('Без чаевых · '+(paid.length-withTip.length))+badge('В среднем на заказ · '+average)+badge('Максимум · '+biggest,'orange')+'</div>':''
  return tips+listing('orders','Заказы',visible.orders,['Дата','Курьер','Клиент','Пакеты','Чаевые','Кольцо'],o=>[
    h(date(o.date)),personLink(o.uid),`<b>${h(o.name || 'Без имени')}</b>${o.cargo?'<small>Карго '+h(o.cargo)+'</small>':''}${o.hash?btn('address',o.address,o.hash,'link'):'<small>'+h(o.address)+'</small>'}`,h(o.packages>0?o.packages:'?'),money(o.tipHellers),ringLink(o.ring)
  ],['new','old','cash','bags'])
}

function requestControl(uid,month) {
  const request=pending(uid)
  if(request?.status==='OPEN')return `<div class="row">${badge('Ждём за '+request.month,'orange')}${btn('recall','Отозвать запрос',uid)}</div>`
  if (failed.includes('teamRequests') || failed.includes('months'))return badge('Нет доступа')
  const uploaded=data.months.some(v=>v.uid===uid && v.month===month && v.blocks?.length)
  if(uploaded)return badge('Блоки есть','positive')
  return btn('request','Запрос за '+month,uid)
}
function requestMonth() {return $('#month').value || f.from?.slice(0,7) || today().slice(0,7)}
function blocks() {
  const month=requestMonth()
  return box('Импорт скриншота',`<p>Запрос появится у курьера в приложении и останется до импорта или отзыва. На сервер поступают только данные блоков.</p>
    <small>Выбери месяц через фильтр периода. Месяц запроса по умолчанию совпадает с началом периода или текущим месяцем.</small>`,badge(month,'orange'))+
    listing('requests','Запросы',visible.people,['Курьер','Блоков за месяц','Последний запрос','Импорт'],u=>{
      const a=pending(u.uid), m=data.months.find(m=>m.uid===u.uid&&m.month===month)
      return [personLink(u.uid),h(m?.blocks?.length||0),a?`${a.status==='OPEN'?'Отправлен':'Завершён'} · ${h(a.month)}<small>${stamp(a.completedAt || a.createdAt)}</small>`:'—',requestControl(u.uid,month)]
    })+
    listing('blocks','Блоки по дням',visible.blocks,['Дата','Начало','Курьер','Склад','Колец в плане'],b=>[
      h(date(b.date)),duration(b.start),personLink(b.uid),h(warehouse(b.warehouse)),h(b.rings)
    ],['new','old'])
}
let lessonFilter='all'
const lessonLabels={EDIT:'Изменено школителем',DELETE:'Удалено школителем',OWNER_EDIT:'Изменено владельцем',RESTORE:'Восстановлено владельцем'}
const lessonStatus=t=>t.state==='DELETED'?badge(t.action==='DELETE'?'Удалено школителем':'Удалено','red'):
  badge(lessonLabels[t.action] || 'Активно',t.action==='EDIT'?'orange':'positive')
const lessonById=id=>data.records.find(t=>t._path===id)
function training() {
  const stat=lessonStats(visible.records)
  const filters=[['all','Все'],['active','Активные'],['edited','Изменены школителем'],['deleted','Удалённые']]
  const rows=visible.records.filter(t=>lessonFilter==='all' || (lessonFilter==='deleted'?t.state==='DELETED':
    t.state!=='DELETED' && (lessonFilter==='active' || t.action==='EDIT')))
  return box('Результаты A2',`<div class="row">${badge('Обучений · '+stat.active)}${badge('Завершено тестов · '+stat.completed,'positive')}
    ${stat.completed?badge('Средний балл · '+stat.average.toFixed(1)+' из 20','orange'):''}${badge('Удалено · '+stat.deleted,'red')}</div>`,
    btn('forms','Формы и инструкции'))+
    '<div class="row">'+filters.map(([id,text])=>btn('lesson-filter',text,id,id===lessonFilter?'active':'')).join('')+'</div>'+
    listing('training','Записи',rows,['Дата','Ученик','Školitel','Склад','Кольца','Тест A2','Статус'],t=>[
      h(date(t.date))+`<small>${h(t.start)}</small>`,btn('lesson',t.studentName,t._path,'link'),
      t.uid===OWNER?h(t.trainerName):btn('person',t.trainerName,t.uid,'link'),h(warehouse(t.warehouse)),
      h(t.cycle+' × '+t.rounds),t.variant?`<small>№ ${h(t.variant)}</small>`+(t.score!=null?badge(t.score+' / 20','positive')+`<small>${stamp(t.finishedAt)}</small>`:badge('В процессе')):'—',
      `<div class="lesson-status">${lessonStatus(t)}${t.reason?'<small>'+h(t.reason)+'</small>':''}${btn('lesson','Открыть',t._path)}</div>`
    ],['new','old','student'])
}
const lessonFields=[
  ['studentName','Ученик'],['trainerName','Školitel'],['account','Аккаунт'],['date','Дата',date],['start','Начало'],
  ['warehouse','Склад',warehouse],['cycle','Тип'],['rounds','Колец'],['variant','Вариант'],['score','Балл из 20'],
  ['finishedAt','Тест завершён',stamp],['state','Статус',v=>v==='DELETED'?'Удалено':'Активно']
]
function lessonCells(t,uid) {
  return lessonFields.map(([key,,format])=>key==='account'?person(uid)+' · #'+userId(uid):format?format(t[key]):t[key]??'—')
}
function lessonDiff(evt) {
  const a=lessonCells(evt.before,evt.fromUid), b=lessonCells(evt.after,evt.toUid)
  return `<div class="lesson-diff"><small>Поле</small><b>До</b><b>После</b>${lessonFields.map(([,label],i)=>
    `<small>${label}</small><div>${h(a[i])}</div><div class="${a[i]!==b[i]?'orange':''}">${h(b[i])}</div>`).join('')}</div>`
}
let viewedLesson=null
async function lessonDetails(t) {
  const cells=lessonCells(t,t.uid)
  modal(t.studentName,`<div class="row">${lessonStatus(t)}${badge('Версия '+((t.rev??0)+1))}<small>${stamp(t.updatedAt||t.createdAt)}</small></div>
    ${t.reason?'<p class="notice">Причина · '+h(t.reason)+'</p>':''}
    <div class="lesson-grid">${lessonFields.map(([,label],i)=>`<div><small>${label}</small>${h(cells[i])}</div>`).join('')}</div>
    <div class="row">${t.state==='DELETED'?btn('restore-lesson','Восстановить',t._path,'hot'):''}
      ${btn('edit-lesson','Изменить',t._path,t.state==='DELETED'?'':'hot')}${btn('purge-lesson','Удалить навсегда',t._path,'danger')}</div>
    <h3>История изменений</h3><div class="stack" id="changes" aria-live="polite">Загрузка…</div>`,true)
  const slot=$('#changes')
  viewedLesson=null
  try {
    const events=await api.lessonHistory(t)
    if(exiting || !detail.open || !slot.isConnected)return
    viewedLesson={t,events}
    slot.innerHTML=events.length?events.map((evt,i)=>`<details class="revision" ${i===events.length-1?'open':''}>
      <summary>${h(lessonLabels[evt.after.action]||'Изменение')} · ${stamp(evt.at)} · ${h(person(evt.after.actor))}</summary>
      ${evt.after.reason?'<p>Причина · '+h(evt.after.reason)+'</p>':''}
      ${lessonDiff(evt)}
      <div class="row">${btn('revert-before','Вернуть версию до',i)}${i<events.length-1?btn('revert-after','Вернуть версию после',i):''}</div>
    </details>`).reverse().join(''):'Правок пока нет.'
  } catch(e) {slot.textContent=describe(e)}
}
function editLesson(t) {
  const options=new Set([t.uid,OWNER,...data.users.filter(u=>u.status==='ACTIVE' && keyOf(u)?.trainer).map(u=>u.uid)])
  modal('Изменить школение',`<form data-save="lesson" data-id="${h(t._path)}">
    ${t.state==='DELETED'?'<small>После правки запись останется удалённой. Чтобы вернуть её в приложение, нажми «Восстановить».</small>':''}
    ${field('Ученик','studentName',t.studentName,'text','required maxlength="100"')}
    <label>Аккаунт Školitel<select name="toUid">${[...options].map(uid=>opt(uid,person(uid)+(uid===OWNER?'':' · #'+userId(uid)),uid===t.uid)).join('')}</select></label>
    <small>При смене аккаунта запись перейдёт к другому наставнику. Ответы на вопросы хранятся только на исходном телефоне.</small>
    ${field('Имя и фамилия Školitel','trainerName',t.trainerName,'text','required maxlength="100"')}
    <div class="lesson-pair">
    ${field('Дата','date',t.date,'date','required')}${field('Начало','start',t.start,'time','required')}
    ${field('Склад','warehouse',t.warehouse,'text','required maxlength="60"')}
    <label>Тип<select name="cycle">${['OT','REG'].map(v=>opt(v,v,v===t.cycle)).join('')}</select></label>
    ${field('Колец','rounds',t.rounds,'number','required min="0" max="99"')}
    ${field('Вариант','variant',t.variant,'number','min="1" max="100"')}
    ${field('Балл из 20','score',t.score,'number','min="0" max="20"')}</div>
    <small>Пустые поля варианта и балла сбросят тест. Если меняешь вариант, проверь и результат.</small>
    ${field('Причина правки владельца (необязательно)','reason','','text','maxlength="240"')}
    <button class="hot">Сохранить изменения</button></form>`)
  const inputs=$('[data-save=lesson]').elements
  inputs.toUid.onchange=()=>{
    const uid=inputs.toUid.value
    inputs.trainerName.value=uid===t.uid?t.trainerName:uid===OWNER?'':userName(users.get(uid))
  }
}
function lessonAction(action,id) {
  if(action==='revert-before'||action==='revert-after') {
    const {events,t}=viewedLesson
    const evt=events[id],before=action==='revert-before'
    const patch=before?evt.before:evt.after,uid=before?evt.fromUid:evt.toUid
    return ask('Вернуть выбранную версию?',`<p>${h(patch.studentName)} · ${h(date(patch.date))} · ${h(patch.trainerName)}</p>
      <p>Будут восстановлены все поля, включая результат теста. Предыдущие версии сохранятся.</p>
      ${lessonDiff({before:t,after:patch,fromUid:t.uid,toUid:uid})}`,
      ()=>api.changeLesson(t,patch,'REVERT',uid),'Вернуть версию')
  }
  const t=lessonById(id)
  if(!t)return notify('Обнови список обучений')
  const who=`<p>${h(t.studentName)} · ${h(date(t.date))} · ${h(t.trainerName)}</p>`
  if(action==='lesson')return lessonDetails(t)
  if(action==='edit-lesson')return editLesson(t)
  if(action==='restore-lesson')return ask('Восстановить школение?',who+'<small>Запись вернётся в список наставника после синхронизации.</small>',
    ()=>api.changeLesson(t,{},'RESTORE'),'Восстановить')
  if(action==='purge-lesson')return ask('Удалить школение навсегда?',who+
    '<p class="red">Запись и вся история правок будут удалены без возможности восстановления.</p>'+
    '<label class="check"><input type="checkbox" required> Подтверждаю окончательное удаление</label>',
    ()=>api.purgeLesson(t),'Удалить навсегда')
}
function formSettings() {
  const t=data.trainingConfig.find(k=>k._id==='main')||{}
  modal('Материалы для Školitel',`<form data-save="forms">
    ${field('Google Forms · ссылка для заполнения','formUrl',t.formUrl,'url','maxlength="2048" placeholder="https://forms.gle/…"')}
    ${field('Ссылка на инструкцию','guideUrl',t.guideUrl,'url','maxlength="2048" placeholder="https://…"')}
    <label>Как заполнять форму<textarea name="notes" maxlength="2000">${h(t.notes)}</textarea></label>
    <small>После сохранения материалы станут доступны всем наставникам. Проверь доступ к самой форме для их аккаунтов.</small>
    <button class="hot">Сохранить</button></form>`)
}
function access() {
  const list=data.activation_keys.filter(k=>(!f.uid||k.userId===f.uid) && match(f.q,k._id,k.displayKey,k.userId,person(k.userId),userId(k.userId),k.trainer?'Školitel':'',k.status))
    .sort((a,b)=>Number(b.status==='UNUSED')-Number(a.status==='UNUSED') || datetime(b.createdAt)-datetime(a.createdAt))
  return listing('keys','Ключи доступа',list,['Ключ','Статус','Курьер','Дата','Управление'],k=>[
    `<code>KX-••••-••••-${h(k.keySuffix || k.displayKey?.slice(-4))}</code><br>${k.trainer?trainer():''}`,status(k.status),
    k.userId?personLink(k.userId):'—',stamp(k.activatedAt || k.createdAt),`<div class="row">${k.displayKey?btn('reveal','Открыть',k._id):''}
    ${roleBtn(k)}${['USED','UNUSED'].includes(k.status)?btn('capacity-coordinator',k.coordinator?'Снять координатора':'Дать координатора',k._id)+btn('capacity-three',k.threeRings?'Снять 3 кольца':'Дать 3 кольца',k._id):''}${k.status==='UNUSED'?btn('drop','Удалить',k._id,'danger'):''}</div>`
  ],[],btn('issue','+ Создать ключ','','hot'))
}
function reveal(key) {
  modal('Ключ KurierX',`<div class="row">${status(key.status)}${key.trainer?trainer():''}</div>
    <h2><code id="value">${h(key.displayKey)}</code></h2>
    <small>Передавай ключ лично курьеру. Он предназначен для одной активации.</small>${btn('copy','Скопировать','','hot')}`)
}
function personDetails(uid) {
  const u=users.get(uid)
  if(!u) return notify('Профиль не найден среди действующих курьеров')
  const d=data.devices.find(x=>x._id===u.deviceId),k=keyOf(u),m=metricsFor(uid)
  modal(person(uid),`<div class="row">${status(u.status)}${k?.trainer?trainer():''}${badge('#'+u.courierId)}</div>
  <small>За выбранный период с текущими фильтрами</small>
  ${nums([['Блоков',m.blocks],['Колец',m.rings],['Заказов',m.count],['Чаевые',money(m.total)]])}
  <div class="row">${btn('courier-rings','Кольца и карта',uid,'hot')}${btn('courier-orders','Заказы',uid)}${btn('courier-blocks','Блоки',uid)}${btn('courier-records','Ученики',uid)}</div>
  ${box('Доступ',`<div>UID · ${h(uid)}<small>${h(d?[d.manufacturer,d.model,'Android '+d.androidVersion,'KurierX '+d.appVersion].join(' · '):'Устройство не найдено')}</small>
    <small>${h(u.deviceId)}</small></div>
    <div class="row">${k?btn('reveal','Ключ •'+(k.keySuffix || '••••'),k._id):badge('Нет ключа')}${roleBtn(k)}
    ${u.status==='ACTIVE'?btn('freeze','Заморозить',uid):btn('unfreeze','Активировать',uid)}
    ${u.status!=='BLACKLISTED'?btn('deny','В чёрный список',uid,'danger'):''}</div>`)}
  ${box('Календарь',requestControl(uid,requestMonth()))}
  <details><summary>Изменить профиль</summary><form data-save="profile" data-id="${h(uid)}">
  ${field('Имя','firstName',u.firstName,'text','required maxlength="40"')}
  ${field('Фамилия','lastName',u.lastName,'text','required maxlength="50"')}
  ${field('Код курьера','courierId',u.courierId,'text','required maxlength="30"')}
  <button>Сохранить</button></form></details>`)
}
function ringDetails(id) {
  const r=data.rings.find(x=>x._path===id)
  if(Number.isInteger(r.orderCount)&&r.orders.length===0){modal('Кольцо №'+r.routeId+' · '+date(r.date),`<strong>${h(person(r.uid))}</strong>${nums([['Заказов',r.orderCount],['Пакетов',r.packages??0],['Чаевые',money(r.tipHellers)]])}<p>Переданы только общие показатели. Данные клиентов остаются на телефоне курьера.</p>`);return}
  const rows=r.orders.map((o,i)=>{
    const a=addresses.get(o.hash)
    const warns=a?.reports.some(m=>Array.isArray(m.tags) && m.tags.some(t=>['WALK','PARKING','NO_LIFT'].includes(t)))
    const same=r.orders.some((other,j)=>j!==i && (o.hash?o.hash===other.hash:o.address===other.address))
    return {...o,n:i+1,color:warns?'warn':same?'same':''}
  })
  const n=rows.filter(o=>mercator(o)).length
  modal('Кольцо №'+r.routeId+' · '+date(r.date),`<div class="spread">
    <strong>${h(person(r.uid))}</strong><div class="row">${badge(warehouse(r.warehouse))}${badge(r.type)}${badge(time(r.startedAt)+' – '+time(r.finishedAt))}${badge(money(sum(rows,'tipHellers')),'orange')}</div>
    </div><div class="map" id="routeMap"></div><small hidden class="map-error red">Подложку карты загрузить не удалось. Показаны координаты на схеме.</small>
    ${n?`<small>На карте ${n} из ${rows.length}. Пунктир показывает порядок доставок. <span class="red">Красные точки</span> отмечают предупреждения курьеров, <span class="orange">жёлтые</span> — повторяющиеся адреса.</small>`:''}
    <div class="stops">${rows.map(o=>`<button class="stop" type="button" data-act="stop" data-id="${o.n}">
      <span class="num ${o.color}">${o.n}</span><span>${h(o.name || 'Без имени')}
      <small>Пакеты · ${h(o.packages>0?o.packages:'?')} &nbsp; Этаж · ${h(o.floor||'—')} &nbsp; Чаевые · <b class="orange">${money(o.tipHellers)}</b></small>
      <small>${h([o.window,o.cargo?'Карго '+o.cargo:'',!mercator(o)?'Без координат':''].filter(Boolean).join(' · '))}</small>
      ${h(o.address)}</span></button>`).join('')}</div>`,true)
  mapView=streetMap($('#routeMap'),rows,num=>pick(num,false))
}
function pick(num,jump) {
  const node=$$('.stop').find(e=>+e.dataset.id===num)
  for(const item of $$('.stop'))item.classList.toggle('active',item===node)
  if(jump) {mapView?.focus(num); detail.scrollTo({top:0,behavior:'smooth'})}
  else node?.scrollIntoView({block:'center',behavior:'smooth'})
}
function book() {
  const list=[...addresses.values()].map(a=>{
    const orders=a.orders.filter(({r})=>(!f.uid||r.uid===f.uid) && dateFilter(r.date,f))
    const activity=orders.length || [...a.reports,...a.points].some(x=>(!f.uid||x.author===f.uid) && datetime(x.updatedAt) && dateFilter(today(datetime(x.updatedAt)),f))
    return {...a,count:orders.length,activity}
  }).filter(a=>(!(f.uid||f.from||f.to) || a.activity) && match(f.q,a.address,a.hash,a.note,a.reports.map(r=>tags(r.tags)),a.orders.map(({o,r})=>[o.name,person(r.uid)])))
  return listing('addresses','Адреса',list,['Адрес','Заказы','Метки','Точки','Заметка'],a=>[
    btn('address',a.address || 'ID · '+a.hash.slice(0,12)+'…',a.hash,'link'),a.count,h(tags([...new Set(a.reports.flatMap(r=>Array.isArray(r.tags)?r.tags:[]))])||'—'),
    a.points.length,h(a.note||'—')
  ],['count'],btn('open-address','+ Адрес','','hot'))
}
function addressDetails(hash,typed='') {
  const a=addresses.get(hash)||{reports:[],points:[],orders:[]}
  const address=a.address || typed
  const mine=a.reports.find(r=>r.author===OWNER)?.tags||[]
  const reports=a.reports.filter(r=>r.author!==OWNER)
  modal(address || 'Адрес №'+hash.slice(0,12),`<small>ID · ${h(hash)}</small>
    ${address?`<form data-save="note" data-id="${h(hash)}">
      <input type="hidden" name="address" value="${h(address)}">
      <label>Заметка владельца<textarea name="note" maxlength="500" placeholder="Не записывай личные данные и коды доступа">${h(a.note)}</textarea></label>
      <div class="row"><button class="hot">Сохранить заметку</button>${a.note?btn('drop-note','Удалить заметку',hash,'danger'):''}</div></form>`:'<small>Адрес скрыт за идентификатором. Введи полный адрес через «+ Адрес», чтобы найти совпадение.</small>'}
    <form class="card" data-save="tags" data-id="${h(hash)}"><h3>Мои общие метки</h3>
      <div class="row">${Object.entries(flags).map(([v,label])=>`<label class="check"><input type="checkbox" name="tags" value="${v}" ${mine.includes(v)?'checked':''}>${h(label)}</label>`).join('')}</div>
      <button>Обновить метки</button><small>Публикации видят курьеры. Сними все галочки, чтобы убрать свою публикацию.</small>
    </form>
    ${reports.length||a.points.length?table(['Кто','Когда','Метки или точка','Действие'],[...reports,...a.points].map(x=>[
      h(person(x.author)),stamp(x.updatedAt),x.kind?`${x.kind==='PARKING'?'Парковка':'Вход'}<small>${h(x.lat)}, ${h(x.lon)}</small>`:h(tags(x.tags)),
      btn('remove-hint','Удалить',x._path,'danger')
    ])):''}
    ${a.orders.length?box('История доставок',table(['Дата','Курьер','Кольцо'],a.orders
      .filter(({r})=>(!f.uid||r.uid===f.uid) && dateFilter(r.date,f))
      .map(({r})=>[h(date(r.date)),h(person(r.uid)),ringLink(r)]))):''}`)
}
const actions={
  LESSON_EDIT:'Школение изменено', LESSON_RESTORE:'Школение восстановлено', LESSON_PURGE:'Школение удалено навсегда',
  KEY_CREATED:'Создан ключ', KEY_DELETED:'Удалён ключ', TRAINER_ROLE:'Роль Školitel', USER_UPDATED:'Изменён профиль',
  USER_STATUS:'Статус курьера', BLACKLIST:'Блокировка', BLACKLIST_REMOVED:'Снята блокировка',
  USER_DELETED:'Удалён профиль', TRAINING_LINKS:'Материалы обучения', REQUEST_BLOCKS:'Запрос блоков',
  CANCEL_REQUEST:'Отозван запрос', NOTE_UPDATED:'Заметка изменена', NOTE_DELETED:'Заметка удалена',
  PUBLISH:'Добавлены метки', REMOVE:'Метки удалены', POINT:'Добавлена точка', POINT_REMOVE:'Точка удалена',
  ADDRESS_TAGS:'Общие метки', HINT_REMOVED:'Удалена публикация', TAGS:'Метки', TAGS_SET:'Метки обновлены',
  TAGS_DELETED:'Метки удалены', PIN_ADDED:'Точка добавлена', PIN_DELETED:'Точка удалена'
}
function logs() {
  const items=[...data.addressEvents,...data.audit_log].map(x=>{
    const target=x.hash||x.target
    const author=x.author||x.actor
    const title=addresses.get(target)?.address || userName(users.get(target)) || target
    return {...x,author,title,date:datetime(x.createdAt)?today(datetime(x.createdAt)):''}
  }).filter(x=>(!f.uid||[x.author,x.target].includes(f.uid)) && dateFilter(x.date,f) && match(f.q,person(x.author),x.author,x.title,x.hash,x.target,x.detail,tags(x.flags),x.action,actions[x.action]))
    .sort((a,b)=>datetime(b.createdAt)-datetime(a.createdAt))
  return listing('log','События',items,['Время','Автор','Действие','Объект','Подробности'],e=>[
    stamp(e.createdAt),h(person(e.author)),h(actions[e.action]||e.action),e.hash?btn('address',e.title,e.hash,'link'):h(e.title),h(tags(e.flags)||e.detail||'—')
  ])
}
function render() {
  if(!users || exiting)return
  f=Object.fromEntries(['uid','q','from','to'].map(id=>[id,$('#'+id).value]))
  const dated=view!=='keys'
  for(const control of ['from','to'])$('#'+control).parentElement.hidden=!dated
  $('#period').hidden=!dated
  for(const el of $$('nav button'))el.classList.toggle('active',el.dataset.id===view)
  $('#page').textContent=sections[view][0]
  const current=today()
  const week=today(new Date(Date.parse(current+'T12:00Z')-6*86400000))
  const active=f.to===current&&f.from===current?'0':f.to===current&&f.from===week?'1':$('#month').value===current.slice(0,7)?'2':!f.to&&!f.from?'3':''
  for(const node of $$('#period button'))node.classList.toggle('active',node.dataset.id===active)
  const warnings=[]
  if(failed.length)warnings.push('Часть разделов недоступна. Итоги неполные. Проверь подключение и серверные права для разделов '+failed.map(k=>collections[k]).join(', ')+'.')
  if(dated && f.from && f.to && f.from>f.to)warnings.push('Начальная дата позже конечной.')
  $('#warnings').textContent=warnings.join(' ')
  visible=filterData(data,f)
  const pagesView={
    home:()=>summary()+daily()+people(),people:()=>summary()+people(),blocks,
    rings:()=>summary()+rings(),orders:()=>summary()+orders(),records:training,keys:access,addresses:book,logs
  }
  $('#body').innerHTML=pagesView[view]()
}

let confirmAction
function ask(title,body,commit,submit='Подтвердить') {
  confirmAction=commit
  modal(title,`<form data-save="confirm">${body}<button class="hot">${h(submit)}</button></form>`)
}
async function commit(task) {
  if(busy)return
  busy=true
  const form=$('dialog form:focus-within') || $('dialog form')
  if(form)form.inert=true
  try {
    const value=await task()
    if (exiting)return
    // Keep the dialog open when swapping a creation form for its new key.
    // Avoid a close/reopen race and reveal the key before refreshing tables.
    if(value?.displayKey)reveal(value)
    else detail.close()
    await sync()
    if(!value?.displayKey && !exiting)notify('Сохранено')
  }catch(e){notify(describe(e))}
  finally {if(form)form.inert=false;busy=false}
}
function act(action,id) {
  if(action==='logout')return signOut()
  if(action==='close')return detail.close()
  if(!users||busy)return
  const uid=id, k=keys.get(id), u=users.get(id)
  if(action.startsWith('courier-'))return navigate(action.slice(8),id)
  switch(action) {
    case 'view':return navigate(id)
    case 'lesson-filter': lessonFilter=id;pages.training=0;return render()
    case 'lesson':case 'edit-lesson':case 'restore-lesson':case 'purge-lesson':case 'revert-before':case 'revert-after':
      return lessonAction(action,id)
    case 'sync':
      busy=true
      return sync().finally(()=>busy=false)
    case 'period':return period(+id)
    case 'clear':
      lessonFilter='all'
      for(const field of ['uid','q','from','to','month'])$('#'+field).value=''
      pages={}
      return render()
    case 'aggregate':aggregate=id;return render()
    case 'month':
      setMonth(id)
      return navigate('rings')
    case 'day':
      $('#from').value=$('#to').value=id
      $('#month').value=''
      return navigate('rings')
    case 'next':
    case 'prev':
      pages[id]=Math.max(0,(pages[id]||0)+(action==='next'?1:-1))
      render()
      window.scrollTo(0,0)
      return
    case 'person':return personDetails(uid)
    case 'ring':return ringDetails(id)
    case 'stop':return pick(+id,true)
    case 'forms':if(failed.includes('trainingConfig'))return notify('Проверь доступ к материалам');return formSettings()
    case 'address':return addressDetails(id)
    case 'open-address':
      return modal('Найти адрес или создать заметку',`<form data-save="address">
        ${field('Улица, номер дома, город и индекс','address','','text','required maxlength="250"')}
        <small>Укажи адрес как в приложении, включая номер и индекс. Система сопоставит его с метками.</small>
        <button class="hot">Открыть</button></form>`)
    case 'drop-note': {
      const a=addresses.get(id)
      return ask('Удалить заметку?',h(a.address),()=>api.note(id,a.address,'',a.note),'Удалить')
    }
    case 'remove-hint': {
      const hint=[...data.reports,...data.points].find(x=>x._path===id)
      return ask('Снять публикацию?',`<p>${h(addressesText(hint))} · ${h(person(hint.author))}</p>
        <p>${h(hint.kind || tags(hint.tags))}</p><small>Публикация исчезнет у курьеров после обновления данных.</small>`,
      ()=>api.removeHint(hint,hint.kind?'points':'reports'),'Удалить')
    }
    case 'issue':
      return ask('Новый ключ',`<label class="check"><input name="trainer" type="checkbox"> Для наставника Školitel</label>
      <label class="check"><input name="test" type="checkbox"> Для теста: веб, отдельные графики</label>
      <label class="check"><input name="coordinator" type="checkbox"> Координатор: все склады, без доступа к панели владельца</label>
      <label class="check"><input name="threeRings" type="checkbox"> Право на 06:30 · 3 кольца</label>
      <label>Код демо<input name="demoId" value="default" maxlength="60" pattern="[A-Za-z0-9_-]+"></label>
      <small>После активации роль можно изменить в профиле курьера или в списке ключей.</small>`,
      async values=>({displayKey:await api.issue(values.trainer==='on',{test:values.test==='on',coordinator:values.coordinator==='on',threeRings:values.threeRings==='on',demoId:values.demoId||'default'}),trainer:values.trainer==='on',status:'UNUSED'}),'Создать')
    case 'drop':
      return ask('Удалить свободный ключ?',h(k.displayKey),()=>api.removeKey(k),'Удалить')
    case 'role':
      return ask(k.trainer?'Снять роль Školitel?':'Дать роль Školitel?',`<p>${h(k.userId?person(k.userId):'Свободный ключ')} · •${h(k.keySuffix)}</p>
      <small>${k.trainer?'Доступ к меню наставника будет закрыт.':'Наставник получит доступ к обучению и тестированию учеников.'}</small>`,
      ()=>api.role(k,!k.trainer))
    case 'capacity-coordinator':
    case 'capacity-three': {
      const field=action==='capacity-coordinator'?'coordinator':'threeRings'
      return ask('Изменить право доступа?',h(field==='coordinator'?'Координатор видит планирование всех складов и контакты курьеров. Панель владельца закрыта.':'Дополнительный блок 06:30 · 3 кольца, скрытый от других курьеров.'),()=>api.capacityRole(k,field,!k[field]))
    }
    case 'reveal':return reveal(k)
    case 'copy':return navigator.clipboard.writeText($('#value').textContent).then(()=>notify('Ключ скопирован'))
    case 'freeze':
    case 'unfreeze':
    case 'deny': {
      const [title,status]=({freeze:['Заморозить профиль?','FROZEN'],unfreeze:['Активировать профиль?','ACTIVE'],deny:['Заблокировать устройство?','BLACKLISTED']})[action]
      return ask(title,`<p>${h(person(uid))} · #${h(u.courierId)}</p>${action==='deny'?field('Причина','reason','','text','required maxlength="240"'):''}`,
        values=>api.status(u,status,values.reason || ''))
    }
    case 'request': {
      const prev=pending(uid)
      return ask('Запросить блоки?',`<p>${h(person(uid))} · #${h(u.courierId)}</p>
        ${field('За какой месяц','month',requestMonth(),'month','required')}
        <small>Уведомление будет появляться при возврате на главный экран до импорта скриншота или отзыва запроса.</small>`,
        values=>api.request(uid,values.month,prev),'Отправить запрос')
    }
    case 'recall': {
      const entry=pending(uid)
      return ask('Отозвать запрос?',`<p>${h(person(uid))} · ${h(entry.month)}</p>`,()=>api.recall(entry),'Отозвать')
    }
  }
}
document.addEventListener('click',e=>{
  const target=e.target.closest('[data-act]')
  if(target)Promise.resolve().then(()=>act(target.dataset.act,target.dataset.id)).catch(err=>notify(describe(err)))
})
document.addEventListener('change',e=>{
  const id=e.target.dataset.sort
  if(id) {
    ordersBy[id]=e.target.value
    pages[id]=0
    render()
  }
})
detail.addEventListener('submit',async e=>{
  e.preventDefault()
  const {save,id}=e.target.dataset
  const raw=new FormData(e.target)
  const v=Object.fromEntries([...raw].map(([key,val])=>[key,val.trim()]))
  const a=addresses.get(id)
  switch(save) {
    case 'confirm':return commit(()=>confirmAction(v))
    case 'lesson':return commit(()=>api.changeLesson(lessonById(id),v,'OWNER_EDIT',v.toUid))
    case 'forms':return commit(()=>api.forms(v))
    case 'profile':return commit(()=>api.profile(users.get(id),v))
    case 'address':
      if(v.address.length<4)return notify('Введи полный адрес')
      return addressDetails(await addressId(v.address),v.address)
    case 'note':
      if(!v.note)return notify('Введи заметку или нажми «Удалить заметку»')
      return commit(()=>api.note(id,v.address,v.note,a?.note))
    case 'tags': {
      const tags=raw.getAll('tags')
      if(tags.includes('HOUSE')&&tags.includes('FLATS')||tags.includes('LIFT')&&tags.includes('NO_LIFT'))
        return notify('Проверь тип дома и наличие лифта. Метки противоречат друг другу.')
      const previous=a?.reports.find(r=>r.author===OWNER)?.tags
      if(!tags.length && !previous?.length)return notify('Выбери хотя бы одну метку')
      return commit(()=>api.tags(id,tags,previous))
    }
  }
})
login().catch(()=>{$('#fail').textContent='Не удалось открыть настройки. Проверь адрес сайта.'})
