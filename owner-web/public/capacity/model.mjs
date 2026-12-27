// The planner is advisory. Publication rechecks the exact board revision on the server.
export const WAREHOUSES={LIBOC:'Liboc',CHRASTANY:'Chrášťany',HORNI_POCERNICE:'Horní Počernice'}
export const DEFAULT_TIMES=[300,330,360,390,420,450]
export const clone=x=>JSON.parse(JSON.stringify(x))
export const iso=d=>new Date(d).toISOString().slice(0,10)
export const addDays=(d,n)=>iso(Date.parse(d+'T12:00:00Z')+n*86400000)
export function validDate(s){return typeof s==='string' && /^\d{4}-\d{2}-\d{2}$/.test(s)&&Number.isFinite(Date.parse(s+'T12:00:00Z'))&&iso(s+'T12:00:00Z')===s}
export function monthDays(month){if(!/^\d{4}-\d{2}$/.test(month)||!validDate(month+'-01'))throw Error('Проверь месяц');const out=[];for(let d=month+'-01';d.startsWith(month);d=addDays(d,1))out.push(d);return out}
export const monday=d=>addDays(d,-((new Date(d+'T12:00:00Z').getUTCDay()+6)%7))
export const time=n=>`${String(Math.floor(n/60)).padStart(2,'0')}:${String(n%60).padStart(2,'0')}`
export const phone=v=>{const s=String(v??'').replace(/[\s()-]/g,'').replace(/^\+420/,'');return /^\d{9}$/.test(s)?'+420'+s:null}
export const email=v=> /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(String(v??''))&&String(v).length<=254?String(v).trim():null
export function pragueParts(now=new Date()) {return Object.fromEntries(new Intl.DateTimeFormat('sv-SE',{timeZone:'Europe/Prague',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',hourCycle:'h23'}).formatToParts(now).filter(x=>x.type!=='literal').map(x=>[x.type,x.value]))}
export function requestPhase(month,now=new Date()){const p=pragueParts(now),current=p.year+'-'+p.month; const next=addDays(current+'-20',20).slice(0,7);return month===next&&Number(p.day)<=20?'INITIAL':'CHANGE'}
export function validateDays(days,{threeRings=false}={}) {
 if(!Array.isArray(days)||days.length>31)throw Error('Не больше 31 даты в заявке')
 const seen=new Set()
 for(const d of days){if(!validDate(d.date)||seen.has(d.date)||!['WORK','OFF','IMPORTANT','CLEAR'].includes(d.kind))throw Error('Проверь даты и повторения');seen.add(d.date)
 if(d.kind==='WORK'&&(!Number.isInteger(d.start)||d.start<0||d.start>1439||![3,4].includes(d.rings)||(d.rings===3&&(!threeRings||d.start!==390))))throw Error('Этот блок недоступен')
 if(d.kind==='IMPORTANT'&&(!String(d.reason??'').trim()||String(d.reason).length>600))throw Error('Укажи причину важного выходного')
 if(String(d.reason??'').length>600)throw Error('Комментарий до 600 символов')
 }
 return days
}
export function rule(config,warehouse,date){const w=config[warehouse]??{};const weekday=String(new Date(date+'T12:00:00Z').getUTCDay()||7);return w.dates?.[date]??w.weekdays?.[weekday]??{required:0,slots:DEFAULT_TIMES.map(start=>({start,limit:0}))}}
export function validateRule(r){if(!Number.isInteger(r.required)||r.required<0||r.required>500||!Array.isArray(r.slots)||r.slots.length>48)throw Error('Проверь гарантию и времена');const starts=new Set();for(const s of r.slots){if(!Number.isInteger(s.start)||s.start<0||s.start>1439||starts.has(s.start)||!(s.limit===null||Number.isInteger(s.limit)&&s.limit>=0&&s.limit<=500))throw Error('Проверь лимиты блоков');starts.add(s.start)}return r}
export function blocks(board){return Object.entries(board??{}).flatMap(([uid,rows])=>rows.map(b=>({...b,uid})))}
export function availability(board){const out={};for(const b of blocks(board)){const k=b.warehouse+'|'+b.date;out[k]??={total:0,times:{}};out[k].total++;out[k].times[b.start]=(out[k].times[b.start]??0)+1}return out}
export function differences(before,after){const out=[];for(const uid of new Set([...Object.keys(before??{}),...Object.keys(after??{})])){const a=before?.[uid]??[],b=after?.[uid]??[];if(JSON.stringify(a)!==JSON.stringify(b))out.push({uid,before:a,after:b})}return out}
export function preferences(requests){const map={};for(const r of [...requests].filter(x=>x.status!=='WITHDRAWN'&&x.status!=='REJECTED').sort((a,b)=>(a.sequence??a.createdAtMs??0)-(b.sequence??b.createdAtMs??0)||a.id.localeCompare(b.id))){map[r.uid]??={};for(const d of r.days){if(d.kind==='CLEAR')delete map[r.uid][d.date];else map[r.uid][d.date]={...d,sequence:map[r.uid][d.date]?.kind===d.kind&&map[r.uid][d.date]?.start===d.start&&map[r.uid][d.date]?.rings===d.rings?map[r.uid][d.date].sequence:r.sequence??r.createdAtMs??0,requestId:r.id}}}return map}
function consecutive(board,uid,date){const set=new Set((board[uid]??[]).map(b=>b.date));let n=1;for(let d=addDays(date,-1);set.has(d);d=addDays(d,-1))n++;for(let d=addDays(date,1);set.has(d);d=addDays(d,1))n++;return n}
export function analyse(board,config,people,prefs={},month,adjacent={},accepted={}) {
 const counts=availability(board), all={};for(const u of new Set([...Object.keys(board),...Object.keys(adjacent)]))all[u]=[...(board[u]??[]),...(adjacent[u]??[])];const issues=[]
 for(const date of monthDays(month))for(const warehouse of Object.keys(WAREHOUSES)){const r=validateRule(rule(config,warehouse,date)),c=counts[warehouse+'|'+date]??{total:0,times:{}};if(c.total<r.required)issues.push({kind:'DEFICIT',date,warehouse,count:r.required-c.total,hard:true});for(const [start,count]of Object.entries(c.times)){const slot=r.slots.find(s=>s.start===Number(start));if(!slot||slot.limit!==null&&count>slot.limit)issues.push({kind:'LIMIT',date,warehouse,start:Number(start),count:count-(slot?.limit??0),hard:true})}}
 for(const [uid,rows]of Object.entries(board)){const seen=new Set();const person=people.find(p=>p.uid===uid);if(rows.length&&(!person||person.status&&person.status!=='ACTIVE'||person.plannable===false))issues.push({kind:'INACTIVE',uid,hard:true});for(const b of rows){if(!validDate(b.date)||!b.date.startsWith(month+'-')||!WAREHOUSES[b.warehouse]||seen.has(b.date)||!Number.isInteger(b.start)||b.start<0||b.start>=1440||![3,4].includes(b.rings)||b.rings===3&&(!person?.threeRings||b.start!==390))issues.push({kind:'INVALID',uid,date:b.date,hard:true});seen.add(b.date);const p=prefs[uid]?.[b.date];if(p?.kind==='IMPORTANT'||p?.kind==='OFF')issues.push({kind:p.kind,uid,date:b.date,reason:p.reason??'',hard:false});if(person&&b.warehouse!==person.homeWarehouse&&!(accepted[uid]??[]).some(a=>a.date===b.date&&a.start===b.start&&a.rings===b.rings&&a.warehouse===b.warehouse))issues.push({kind:'TRANSFER',uid,date:b.date,hard:true});if(consecutive(all,uid,b.date)>5)issues.push({kind:'LONG_RUN',uid,date:b.date,hard:false})}
 for(const week of new Set(monthDays(month).map(monday))){const n=all[uid]?.filter(b=>monday(b.date)===week).length??0;if(n!==5)issues.push({kind:'WEEK',uid,date:week,count:n,hard:false})}}
 return {counts,issues,hard:issues.filter(x=>x.hard),warnings:issues.filter(x=>!x.hard)}
}
export function suggest({month,config,people,requests=[],board={},adjacent={}}){
 const plan=clone(board),prefs=preferences(requests),dates=monthDays(month),notes=[];people=people.filter(p=>p.plannable!==false&&(!p.status||p.status==='ACTIVE'));const active=new Set(people.map(p=>p.uid));for(const uid of Object.keys(plan))if(!active.has(uid))delete plan[uid];for(const p of people)plan[p.uid]??=[]
 for(const p of people)plan[p.uid]=plan[p.uid].filter(b=>{const wish=prefs[p.uid]?.[b.date];return !wish||wish.kind==='CLEAR'||wish.kind==='WORK'&&wish.start===b.start&&wish.rings===b.rings})
 const whole=()=>Object.fromEntries(people.map(p=>[p.uid,[...(plan[p.uid]??[]),...(adjacent[p.uid]??[])]]))
 function offer(p,date,start,strict=true){if((plan[p.uid]??[]).some(b=>b.date===date))return null;const r=rule(config,p.homeWarehouse,date),s=r.slots.find(s=>s.start===start);if(!s||s.limit===0)return null;const used=availability(plan)[p.homeWarehouse+'|'+date]?.times[start]??0;if(strict&&s.limit!==null&&used>=s.limit)return null;const wish=prefs[p.uid]?.[date],week=monday(date),w=(whole()[p.uid]??[]).filter(b=>monday(b.date)===week).length;let cost=wish?.kind==='WORK'?-100000:wish?.kind==='IMPORTANT'?300000:wish?.kind==='OFF'?200000:0;cost+=wish?.kind==='WORK'&&wish.start!==start?100000:0;cost+=Math.max(0,w-4)*100+Math.max(0,consecutive(whole(),p.uid,date)-5)*80+(plan[p.uid]?.length??0);if(s.limit!==null&&used>=s.limit)cost+=10000;return {p,date,start,cost,sequence:wish?.sequence??Number.MAX_SAFE_INTEGER,rings:wish?.kind==='WORK'&&wish.start===start?wish.rings:4}}
 function candidates(date,warehouse,strict=true){return people.filter(p=>p.homeWarehouse===warehouse).flatMap(p=>rule(config,warehouse,date).slots.map(s=>offer(p,date,s.start,strict)).filter(Boolean)).sort((a,b)=>a.cost-b.cost||a.sequence-b.sequence||a.p.uid.localeCompare(b.p.uid))}
 function put(c){plan[c.p.uid].push({date:c.date,start:c.start,rings:c.rings,warehouse:c.p.homeWarehouse});plan[c.p.uid].sort((a,b)=>a.date.localeCompare(b.date)||a.start-b.start)}
 // Most constrained dates are filled first. Work preferences/FIFO break otherwise equivalent choices.
 const tasks=dates.flatMap(date=>Object.keys(WAREHOUSES).map(warehouse=>({date,warehouse}))).sort((a,b)=>candidates(a.date,a.warehouse).length-candidates(b.date,b.warehouse).length)
 for(const {date,warehouse}of tasks){const required=rule(config,warehouse,date).required;let count=availability(plan)[warehouse+'|'+date]?.total??0;while(count<required){const c=candidates(date,warehouse)[0];if(!c){notes.push({kind:'NEEDS_OVERRIDE',date,warehouse,missing:required-count,candidates:candidates(date,warehouse,false).slice(0,5).map(x=>({uid:x.p.uid,start:x.start}))});break}put(c);count++}}
 // Fill incomplete 5/2 patterns where places remain. Never silently exceeds slot limits.
 for(const p of people)for(const week of new Set(dates.map(monday))){let count=(whole()[p.uid]??[]).filter(b=>monday(b.date)===week).length;while(count<5){const options=dates.filter(d=>monday(d)===week).flatMap(d=>rule(config,p.homeWarehouse,d).slots.map(s=>offer(p,d,s.start)).filter(Boolean)).sort((a,b)=>a.cost-b.cost||a.sequence-b.sequence||a.date.localeCompare(b.date));if(!options.length)break;put(options[0]);count++}}
 return {board:plan,prefs,notes,...analyse(plan,config,people,prefs,month,adjacent,board)}
}

export function requestDecision(request,board){const rows=board[request.uid]??[];return request.days.every(d=>{const b=rows.find(b=>b.date===d.date);return d.kind==='CLEAR'||d.kind==='WORK'&&b?.start===d.start&&b?.rings===d.rings||(d.kind==='OFF'||d.kind==='IMPORTANT')&&!b})?'APPROVED':'ADJUSTED'}

// Compact, versioned-by-schema wire rows keep a whole 31-day request within Firestore rule quotas.
export function encodeDays(days){return days.map(d=>[d.date,d.kind,d.kind==='WORK'?d.start:0,d.kind==='WORK'?d.rings:0,String(d.reason??'').replace(/\x1f/g,' ').trim()].join('|'))}
export function decodeDays(days){return (days??[]).map(d=>{if(typeof d!=='string')return d;const [date,kind,start,rings,...reason]=d.split('|');return {date,kind,start:Number(start),rings:Number(rings),reason:reason.join('|')}})}

// A deliberately small interchange format. Import changes only the draft; publication is separate.
export function importSchedule(text,people,month,base={}) {
 const lines=String(text).replace(/^\uFEFF/,'').trim().split(/\r?\n/);if(lines.length<2)throw Error('Нужны заголовок и строки CSV')
 const sep=lines[0].includes(';')?';':',',header=lines.shift().split(sep).map(x=>x.trim().toLowerCase())
 if(header.join(',')!=='courierid,date,warehouse,start,rings')throw Error('Заголовок: courierId,date,warehouse,start,rings')
 const board=clone(base),seen=new Set();let count=0
 for(const [i,line]of lines.entries()){if(!line.trim())continue;const c=line.split(sep).map(x=>x.trim());if(c.length!==5)throw Error('Строка '+(i+2)+': нужно пять полей')
 const [id,date,warehouse,start,ringsText]=c,p=people.filter(p=>p.courierId===id)
 if(p.length!==1)throw Error('Строка '+(i+2)+': ID не найден или неоднозначен')
 if(!date.startsWith(month+'-')||!validDate(date)||!WAREHOUSES[warehouse]||!/^([01]\d|2[0-3]):[0-5]\d$/.test(start))throw Error('Строка '+(i+2)+': проверь дату, склад и время')
 const uid=p[0].uid,key=uid+'|'+date;if(seen.has(key))throw Error('Повтор курьера и даты: '+id+' / '+date);seen.add(key)
 const minutes=Number(start.slice(0,2))*60+Number(start.slice(3)),rings=Number(ringsText)
 validateDays([{date,kind:'WORK',start:minutes,rings,reason:''}],p[0]);board[uid]=[...(board[uid]??[]).filter(b=>b.date!==date),{date,warehouse,start:minutes,rings}].sort((a,b)=>a.date.localeCompare(b.date));count++
 }
 if(!count)throw Error('Нет блоков для импорта');return {board,count}
}
export function configuredTimes(config,warehouse){return [...new Set([...DEFAULT_TIMES,...Object.values(config[warehouse]?.weekdays??{}).flatMap(r=>r.slots.map(s=>s.start)),...Object.values(config[warehouse]?.dates??{}).flatMap(r=>r.slots.map(s=>s.start))])].sort((a,b)=>a-b)}

export function assertCoverage(board,config,month){
 const counts=availability(board)
 for(const date of monthDays(month))for(const warehouse of Object.keys(WAREHOUSES)){
  const r=validateRule(rule(config,warehouse,date)),c=counts[warehouse+'|'+date]??{total:0,times:{}}
  if(c.total<r.required)throw Error('Не закрыта гарантия: '+date+' · '+WAREHOUSES[warehouse])
  for(const [start,count]of Object.entries(c.times)){const slot=r.slots.find(s=>s.start===Number(start));if(!slot||slot.limit!==null&&count>slot.limit)throw Error('Превышен текущий лимит: '+date+' · '+time(Number(start)))}
 }
 return counts
}

export function configFields(config,warehouse){return {weekdays:clone(config[warehouse]?.weekdays??{}),dates:clone(config[warehouse]?.dates??{})}}
