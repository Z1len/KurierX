import {initializeTestEnvironment,assertFails as deny} from '@firebase/rules-unit-testing'
import * as F from 'firebase/firestore'
import {readFileSync} from 'node:fs'
import assert from 'node:assert/strict'
import {OWNER} from '../owner-web/public/model.mjs'
if (!process.env.FIRESTORE_EMULATOR_HOST?.startsWith('127.0.0.1:')) throw Error('emulator required')
const env=await initializeTestEnvironment({projectId:'demo-kurierx',firestore:{rules:readFileSync('firestore.rules','utf8')}})
try {
 await env.clearFirestore()
 const auth=uid=>env.authenticatedContext(uid).firestore(), root=auth(OWNER), a=auth('a'), b=auth('b')
 const {doc,setDoc,getDoc,updateDoc,deleteDoc,serverTimestamp:stamp,writeBatch,arrayUnion,Timestamp}=F
 const raw=readFileSync('../owner-web/public/store.mjs','utf8')
 // Use the real transaction methods with a local owner identity instead of the login screen.
 const code=raw.slice(0,raw.indexOf('export async function connect')).replace("'./model.mjs'",JSON.stringify(new URL('../owner-web/public/model.mjs',import.meta.url).href))+
 'export function session(F,db){ const auth={currentUser:{uid:OWNER}},closed=false,close=()=>{};\n'+raw.slice(raw.indexOf('  function owner()'))
 const {session}=await import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'))
 const api=session(F,root), rows=()=>api.load('records',true), first=async()=>(await rows())[0]
 for(const uid of ['a','b']){
  await setDoc(doc(root,'activation_keys',uid),{status:'UNUSED',trainer:true})
  const db=uid==='a'?a:b, batch=writeBatch(db)
  batch.update(doc(db,'activation_keys',uid),{userId:uid,deviceId:uid,status:'USED',activatedAt:stamp()})
  batch.set(doc(db,'users',uid),{uid,activationKeyId:uid,deviceId:uid,status:'ACTIVE',role:'USER',firstName:'Eva',lastName:'Model',courierId:uid})
  batch.set(doc(db,'devices',uid),{uid,deviceId:uid,platform:'ANDROID',status:'ACTIVE'})
  await batch.commit()
 }
 const p='training/a/records/one',h='training/a/history/one'
 const initial={trainerName:'Eva Model',studentName:'Jan Žák',date:'2026-12-10',warehouse:'Liboc',cycle:'OT',start:'07:00',rounds:2,createdAt:stamp()}
 const record=doc(a,p)
 await setDoc(record,initial)
 await deny(updateDoc(record,{rounds:5}))
 await deny(deleteDoc(record))
 await deny(getDoc(doc(b,p)))
 await deny(getDoc(doc(a,h)))
 await deny(setDoc(doc(a,h),{events:[]}))
 await deny(setDoc(doc(a,'training/a/retired/one'),{retired:true}))
 const change=async (patch={},options={})=>{
   const before=(await getDoc(record)).data()
   const after={...before,actor:'a',rev:(before.rev??0)+1,state:'ACTIVE',action:'EDIT',reason:'Исправляю число колец',rounds:3,...patch}
   delete after.updatedAt
   const event={before,after,at:Timestamp.now(),fromUid:'a',toUid:'a',...options.event}
   const tx=writeBatch(a)
   tx.set(record,{...after,updatedAt:stamp()})
   if(!options.omit)tx.set(doc(a,h),{events:options.rewrite?[event]:arrayUnion(event)},{merge:true})
   return tx.commit()
 }
 await deny(change({reason:''}))
 await deny(change({reason:' \n\t '}))
 await deny(change({reason:'\u00a0\u200b'}))
 await deny(change({reason:'x'.repeat(501)}))
 await deny(change({actor:'b'}))
 await deny(change({rev:2}))
 await deny(change({action:'OWNER_EDIT'}))
 await deny(change({},{omit:true}))
 await deny(change({},{event:{before:{}}}))
 await deny(change({},{event:{after:{}}}))
 await change()
 console.log('KX verified required reason, immutable snapshots, before/after append and trainer isolation')
 await updateDoc(record,{variant:8})
 await updateDoc(record,{score:17,finishedAt:stamp()})
 await deny(updateDoc(record,{score:18}))
 await deny(change({score:19,rounds:4}))
 await deny(change({rounds:4},{rewrite:true}))
 await change({rounds:4,reason:'Вечернее кольцо'})
 await change({rounds:4,state:'DELETED',action:'DELETE',reason:'Дубликат'})
 await deny(change({rounds:8}))
 await deny(deleteDoc(doc(a,h)))
 await deny(deleteDoc(record))
 let row=await first()
 assert.equal(row.state,'DELETED')
 const events=await api.lessonHistory(row)
 assert.equal(events.length,3)
 assert.equal(events[0].before.rounds,2)
 assert.equal(events[1].after.rounds,4)
 assert.equal(events[2].after.reason,'Дубликат')
 await api.changeLesson(row,{},'RESTORE')
 await assert.rejects(api.purgeLesson(row))
 row=await first()
 assert.equal(row.state,'ACTIVE')
 assert.equal(row.score,17)
 await api.changeLesson(row,{trainerName:'Ivo Model',date:'2026-12-13',rounds:6,score:0},'OWNER_EDIT','b')
 assert.equal((await getDoc(record)).exists(),false)
 await deny(setDoc(record,initial))
 row=await first()
 assert.equal(row.uid,'b')
 assert.equal(row.rev,5)
 assert.equal(row.date,'2026-12-13')
 assert.equal(row.score,0)
 assert.equal((await api.lessonHistory(row)).length,5)
 await api.changeLesson(row,events[0].before,'REVERT','a')
 row=await first()
 assert.equal(row.rounds,2)
 assert.equal(row.uid,'a')
 assert.equal(row.rev,6)
 await api.purgeLesson(row)
 assert.equal((await rows()).length,0)
 for(const uid of ['a','b'])assert.equal((await getDoc(doc(root,'training',uid,'history','one'))).exists(),false)
 await deny(setDoc(record,initial))
 console.log('KX verified trainer delete, owner restore, transfer, reversal and purge, stale-write rejection')
} finally { await env.cleanup() }
