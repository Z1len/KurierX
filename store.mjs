import {OWNER,newKey,digest,checkedUrl,validateTeam,lessonVersion,sameLesson} from './model.mjs?v=270.2'

export const devHost = () => ['localhost','127.0.0.1','[::1]'].includes(location.hostname)
const settingsKey = 'kx-owner-public-config'
export async function resolveProject() {
  const trustedPaths=['./firebase-config.json']
  if (['.web.app','.firebaseapp.com'].some(domain=>location.hostname.endsWith(domain))) {
    trustedPaths.push('/__/firebase/init.json')
  }
  for (const path of trustedPaths) {
    try {
      const r = await fetch(path,{cache:'no-store', redirect:'error'})
      if (r.ok) return config(await r.json())
    } catch { /* No Hosting endpoint when using a private local server. */ }
  }
  if (!devHost()) return null
  try { return config(JSON.parse(localStorage.getItem(settingsKey))) }
  catch { return null }
}
export function config({projectId,apiKey}) {
  if (projectId !== 'kurierx-94dad' || !/^[a-zA-Z0-9_-]{20,100}$/.test(apiKey))
    throw Error('Проверь идентификатор проекта и публичный API key')
  return {projectId,apiKey}
}
export function saveProject(value) {
  if (!devHost()) return
  try { localStorage.setItem(settingsKey,JSON.stringify(config(value))) }
  catch { /* Private browsing mode may prohibit local storage. */ }
}
export async function connect(project, email, password) {
  if (!window.isSecureContext || window.self !== window.top) throw Error('Открой сайт по HTTPS в отдельной вкладке')
  if (!devHost()) {
    const expected=await resolveProject()
    if(!expected || expected.projectId!==project.projectId || expected.apiKey!==project.apiKey) throw Error('Проект Firebase не подтверждён')
  }
  const [appLib,A,F] = await Promise.all(['app','auth','firestore'].map(
    lib => import('https://www.gstatic.com/firebasejs/11.10.0/firebase-' + lib + '.js')))
  const app = appLib.initializeApp(config(project),'control-' + crypto.randomUUID())
  const auth = A.initializeAuth(app, {persistence:A.inMemoryPersistence})
  let db,closed=false
  const close = async () => {
    closed=true
    try { await A.signOut(auth) } finally {
      if (db) await F.terminate(db)
      await appLib.deleteApp(app)
    }
  }
  try {
    const result = await A.signInWithEmailAndPassword(auth,email,password)
    if (result.user.uid !== OWNER) throw Error('Вход разрешён только владельцу KurierX')
    db = F.initializeFirestore(app,{localCache:F.memoryLocalCache()})
    await F.getDocsFromServer(F.query(F.collection(db,'users'),F.limit(1)))
  } catch (e) { await close(); throw e }
  function owner() {
    if (closed || auth.currentUser?.uid !== OWNER) throw Error('Войди повторно')
  }
  const ref = (...parts) => {
    owner()
    if (!parts.every(s => typeof s === 'string' && s && !s.includes('/'))) throw Error('Повреждён идентификатор')
    return F.doc(db,...parts)
  }
  const timestamp = F.serverTimestamp
  const load = async (name,group=false) => {
    if (name==='trainingConfig') {
      const current=await F.getDocFromServer(ref('trainingConfig','main'))
      return current.exists() ? [{...current.data(),_id:'main'}] : []
    }
    const rows = []
    const col = group ? F.collectionGroup(db,name) : F.collection(db,name)
    const size = ['reports','points'].includes(name) ? 80 : 100
    let cursor = null
    while (true) {
      owner()
      const qs = [F.orderBy(F.documentId()),F.limit(size)]
      if (cursor) qs.push(F.startAfter(cursor))
      const page = await F.getDocsFromServer(F.query(col,...qs))
      for (const doc of page.docs) {
        const d = doc.data(), p = doc.ref.path.split('/')
        if (group) {
          const root = ({records:'training',reports:'address_hints',points:'address_hints'})[name] || 'operations'
          if (p.length !== 4 || p[0] !== root) continue
          if (root === 'address_hints') {
            d.hash = p[1]
            if (name==='reports') d.author = doc.id
          } else d.uid = p[1]
        } else if (name==='users') d.uid=doc.id
        validateTeam(name,d)
        rows.push({...d,_id:doc.id,_path:doc.ref.path})
      }
      if (page.size < size) break
      cursor = page.docs.at(-1)
    }
    return rows
  }
  const audit = (tx,action,target,detail='') => tx.set(ref('audit_log',crypto.randomUUID()),{
    action,target,actor:OWNER,detail,createdAt:timestamp()
  })
  const mutate = async (action,target,fn,detail='') => {
    owner()
    await F.runTransaction(db, async tx => {
      owner()
      await fn(tx)
      audit(tx,action,target,detail)
    })
  }
  const check = (v,reason='Данные изменились. Обнови список') => { if (!v) throw Error(reason) }
  const lessonRefs=(uid,id)=>({
    record:ref('training',uid,'records',id), history:ref('training',uid,'history',id),
    retired:ref('training',uid,'retired',id)
  })
  const eventsOf=(snap,row)=>{
    const events=snap.exists()?snap.data().events:[]
    check(Array.isArray(events) && events.length===(row.rev??0),'История изменилась. Обнови список')
    return events
  }
  const lessonHistory=async row=>eventsOf(await F.getDocFromServer(lessonRefs(row.uid,row._id).history),row)
  const changeLesson=(row,patch={},mode='OWNER_EDIT',toUid=row.uid)=>
    mutate(mode==='OWNER_EDIT'?'LESSON_EDIT':'LESSON_RESTORE',row._id,async tx=>{
      const from=lessonRefs(row.uid,row._id),to=lessonRefs(toUid,row._id)
      const before=(await tx.get(from.record)).data()
      check(sameLesson(row,before))
      const events=eventsOf(await tx.get(from.history),row)
      const at=F.Timestamp.now(),after=lessonVersion(before,patch,mode,at)
      if(mode==='RESTORE')check(before.state==='DELETED')
      if(toUid!==row.uid) {
        if(toUid!==OWNER) {
          const user=(await tx.get(ref('users',toUid))).data()
          check(user?.status==='ACTIVE' && user.activationKeyId,'Наставник недоступен. Обнови список')
          const key=(await tx.get(ref('activation_keys',user.activationKeyId))).data()
          check(key?.status==='USED' && key.userId===toUid && key.trainer===true,
            'Назначить можно только действующего Školitel')
        }
        check(!(await tx.get(to.record)).exists() && !(await tx.get(to.history)).exists(),
          'У нового наставника уже есть запись с таким номером')
        tx.delete(from.record)
        tx.delete(from.history)
        tx.set(from.retired,{retired:true})
        tx.delete(to.retired)
      }
      tx.set(to.record,{...after,updatedAt:timestamp()})
      tx.set(to.history,{events:[...events,{before,after,at,fromUid:row.uid,toUid}]})
    })
  const purgeLesson=row=>mutate('LESSON_PURGE',row._id,async tx=>{
    const refs=lessonRefs(row.uid,row._id)
    check(sameLesson(row,(await tx.get(refs.record)).data()))
    tx.delete(refs.record)
    tx.delete(refs.history)
    tx.set(refs.retired,{retired:true})
  })
  return {
    close,load,lessonHistory,changeLesson,purgeLesson,
    role: (key,enabled) => mutate('TRAINER_ROLE',key._id,async tx => {
      const k = ref('activation_keys',key._id), cur = (await tx.get(k)).data()
      check(cur && cur.status===key.status && cur.userId===key.userId && Boolean(cur.trainer)===Boolean(key.trainer))
      if (cur.status==='USED') {
        const u = ref('users',cur.userId), user=(await tx.get(u)).data()
        check(user && user.activationKeyId===key._id && user.uid===cur.userId)
        tx.update(u,{role:enabled?'SKOLITEL':'USER',updatedAt:timestamp()})
      } else check(cur.status==='UNUSED')
      tx.update(k,{trainer:enabled})
    },enabled?'ON':'OFF'),
    issue: async (trainer,options={}) => {
      const displayKey = newKey(), id = await digest(displayKey.replaceAll('-',''))
      await mutate('KEY_CREATED',id,async tx => {
        const k=ref('activation_keys',id)
        check(!(await tx.get(k)).exists())
        const extra={test:options.test===true,coordinator:options.coordinator===true,threeRings:options.threeRings===true,requireContacts:!options.test&&!options.coordinator}
        if(extra.test){const counter=ref('capacityMeta','testCounter'),n=((await tx.get(counter)).data()?.next??0)+1
          extra.testIndex=n;extra.demoId=options.demoId||'default';extra.homeWarehouse='LIBOC';tx.set(counter,{next:n})}
        tx.set(k,{displayKey,status:'UNUSED',trainer,...extra,createdAt:timestamp(),createdBy:OWNER,keySuffix:displayKey.slice(-4)})
      },displayKey.slice(-4))
      return displayKey
    },
    capacityRole: (key,field,enabled)=>mutate('CAPACITY_ROLE',key._id,async tx=>{
      check(['coordinator','threeRings'].includes(field))
      const k=ref('activation_keys',key._id),cur=(await tx.get(k)).data();check(cur&&cur.status===key.status&&cur.userId===key.userId)
      let contact,person
      if(cur.userId){contact=ref('capacity',cur.test?'demo-'+cur.demoId:'live','people',cur.userId);person=(await tx.get(contact)).data()}
      tx.update(k,{[field]:enabled});if(person)tx.update(contact,{[field]:enabled,updatedAt:timestamp()})
    },field+':'+enabled),
    removeKey: key => mutate('KEY_DELETED',key._id,async tx => {
      const k=ref('activation_keys',key._id)
      check((await tx.get(k)).data()?.status==='UNUSED')
      tx.delete(k)
    }),
    profile: (user,fields) => mutate('USER_UPDATED',user.uid,async tx => {
      const {firstName,lastName,courierId} = fields
      check(firstName && lastName && courierId && /^[a-zA-Z0-9_-]{2,30}$/.test(courierId),'Проверь имя и ID курьера')
      const u=ref('users',user.uid), prior=(await tx.get(u)).data()
      check(prior && prior.firstName===user.firstName && prior.lastName===user.lastName && prior.courierId===user.courierId)
      const k=(await tx.get(ref('activation_keys',prior.activationKeyId))).data(),cp=ref('capacity',k?.test?'demo-'+k.demoId:'live','people',user.uid),capacity=(await tx.get(cp)).data()
      tx.update(u,{firstName,lastName,courierId,updatedAt:timestamp()});if(capacity)tx.update(cp,{firstName,lastName,courierId,updatedAt:timestamp()})
    }),
    status: (user,status,reason) => mutate('USER_STATUS',user.uid,async tx => {
      const u=ref('users',user.uid), d=ref('devices',user.deviceId), b=ref('blacklist',user.deviceId)
      const current=(await tx.get(u)).data(), device=(await tx.get(d)).data();const k=(await tx.get(ref('activation_keys',current.activationKeyId))).data();const cp=ref('capacity',k?.test?'demo-'+k.demoId:'live','people',user.uid),capacity=(await tx.get(cp)).data()
      check(current && current.status===user.status && current.deviceId===user.deviceId && device?.uid===user.uid)
      check(['ACTIVE','FROZEN','BLACKLISTED'].includes(status))
      if (status==='BLACKLISTED') tx.set(b,{uid:user.uid,deviceId:user.deviceId,reason,createdAt:timestamp()})
      else if (current.status==='BLACKLISTED') tx.delete(b)
      tx.update(u,{status,updatedAt:timestamp()})
      tx.update(d,{status});if(capacity)tx.update(cp,{status,updatedAt:timestamp()})
    },status),
    request: (uid,month,previous) => mutate('REQUEST_BLOCKS',uid,async tx => {
      const r=ref('teamRequests',uid), prior=(await tx.get(r)).data()
      check(prior?.id===previous?.id && prior?.status!=='OPEN' && /^\d{4}-(0[1-9]|1[0-2])$/.test(month))
      check((await tx.get(ref('users',uid))).exists())
      check(!(await tx.get(ref('operations',uid,'months',month))).data()?.blocks?.length,'Блоки за этот месяц уже есть')
      tx.set(r,{id:crypto.randomUUID(),month,status:'OPEN',createdAt:timestamp()})
    },month),
    recall: entry => mutate('CANCEL_REQUEST',entry._id,async tx => {
      const r=ref('teamRequests',entry._id), prior=(await tx.get(r)).data()
      check(prior && prior.id===entry.id && prior.status==='OPEN')
      tx.delete(r)
    },entry.month),
    forms: ({formUrl,guideUrl,notes}) => mutate('TRAINING_LINKS','main',async tx => {
      tx.set(ref('trainingConfig','main'),{formUrl:checkedUrl(formUrl),guideUrl:checkedUrl(guideUrl),notes})
    }),
    note: (hash,address,note,old) => mutate(note?'NOTE_UPDATED':'NOTE_DELETED',hash,async tx => {
      const n=ref('ownerNotes',hash)
      check(((await tx.get(n)).data()?.note ?? '') === (old ?? ''))
      if (note) tx.set(n,{address,note,updatedAt:timestamp()})
      else tx.delete(n)
    }),
    tags: (hash,tags,before) => mutate('ADDRESS_TAGS',hash,async tx => {
      const r=ref('address_hints',hash,'reports',OWNER)
      check(JSON.stringify((await tx.get(r)).data()?.tags ?? []) === JSON.stringify(before ?? []))
      if (tags.length) tx.set(r,{tags,updatedAt:timestamp()})
      else tx.delete(r)
    }, tags.join(', ')),
    removeHint: (item,kind) => mutate('HINT_REMOVED',item.hash,async tx => {
      const r=ref('address_hints',item.hash,kind,item._id)
      const prior=(await tx.get(r)).data()
      check(prior && prior.updatedAt?.isEqual(item.updatedAt))
      tx.delete(r)
    },item.author)
  }
}
