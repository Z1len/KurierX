const {initializeTestEnvironment,assertFails:deny,assertSucceeds:ok}=require('@firebase/rules-unit-testing')
const {doc,setDoc,getDoc,getDocs,collectionGroup,deleteDoc,updateDoc,serverTimestamp,writeBatch}=require('firebase/firestore')
const rules=require('fs').readFileSync('firestore.rules','utf8')
async function run(){
 const env=await initializeTestEnvironment({projectId:'demo-kurierx',firestore:{rules}})
 try{
  await env.clearFirestore()
  const at=uid=>env.authenticatedContext(uid).firestore()
  const owner=at(rules.match(/request.auth.uid == "([A-Za-z0-9]+)"/)[1])
  const a=at("a"),b=at("b"), nobody=env.unauthenticatedContext().firestore()
  for(const uid of ["a","b"]){
   const key='key'+uid,device='device'+uid,db=uid=='a'?a:b
   await ok(setDoc(doc(owner,'activation_keys',key),{trainer:uid=='a',status:"UNUSED"}))
   const batch=writeBatch(db)
   batch.update(doc(db,'activation_keys',key),{status:"USED",activatedAt:serverTimestamp(),userId:uid,deviceId:device})
   batch.set(doc(db,'devices',device),{uid,deviceId:device,status:"ACTIVE",platform:"ANDROID"})
   batch.set(doc(db,'users',uid),{uid,deviceId:device,status:"ACTIVE",role:"USER",activationKeyId:key,firstName:'Test',lastName:'Model',courierId:uid})
   await ok(batch.commit())
  }
  await deny(updateDoc(doc(b,'users/b'),{role:'SKOLITEL'}))
  await deny(updateDoc(doc(b,'activation_keys/keyb'),{trainer:true}))
  const lesson={trainerName:"Test Tester",studentName:"Jan Model",date:"2026-10-10",warehouse:"Liboc",cycle:"OT",start:"07:00",rounds:2,createdAt:serverTimestamp()}
  const lessonPath='training/a/records/demo'
  await ok(setDoc(doc(a,lessonPath),lesson))
  await deny(getDoc(doc(b,lessonPath)))
  await deny(setDoc(doc(b,'training/b/records/demo'),lesson))
  await deny(updateDoc(doc(a,lessonPath),{variant:101}))
  await ok(updateDoc(doc(a,lessonPath),{variant:99,score:20,finishedAt:serverTimestamp()}))
  await ok(setDoc(doc(owner,'trainingConfig/main'),{notes:'fixture'}))
  await ok(getDoc(doc(a,'trainingConfig/main')))
  await deny(getDoc(doc(b,'trainingConfig/main')))
  await deny(setDoc(doc(a,'trainingConfig/main'),{}))
  await ok(updateDoc(doc(owner,'activation_keys/keya'),{trainer:false}))
  await deny(getDoc(doc(a,lessonPath)))
  await ok(getDoc(doc(owner,lessonPath)))
  const request='teamRequests/a',month="2026-10",plan="operations/a/months/"+month
  const details={uid:'a',month,blocks:[{date:'2026-10-11',start:301,rings:2,warehouse:'LIBOC'}],updatedAt:serverTimestamp()}
  const finish={status:'DONE',completedAt:serverTimestamp()}
  await ok(setDoc(doc(owner,request),{id:"1",month,status:"OPEN",createdAt:serverTimestamp()}))
  await deny(getDoc(doc(b,request)))
  await deny(deleteDoc(doc(a,request)))
  await deny(updateDoc(doc(a,request),finish))
  await ok(setDoc(doc(a,plan),details))
  await deny(updateDoc(doc(a,request),finish))
  const batch=writeBatch(a)
  batch.set(doc(a,plan),details)
  batch.update(doc(a,request),finish)
  await ok(batch.commit())
  await deny(updateDoc(doc(a,request),{status:'OPEN'}))
  await ok(deleteDoc(doc(owner,request)))
  await deny(getDoc(doc(b,plan)))
  await deny(getDoc(doc(nobody,plan)))
  await deny(setDoc(doc(b,plan),details))
  const route="operations/a/rings/2",fields={uid:"a",date:"2026-10-11",routeId:"2",orders:[],updatedAt:serverTimestamp()}
  await ok(setDoc(doc(a,route),fields))
  await ok(getDoc(doc(owner,route)))
  await deny(setDoc(doc(a,route),{...fields,uid:"b"}))
  await deny(getDoc(doc(b,route)))
  await deny(setDoc(doc(a,'ownerNotes/entry'),{note:'test'}))
  await ok(setDoc(doc(owner,'ownerNotes/entry'),{note:'test'}))
  await deny(getDoc(doc(a,'ownerNotes/entry')))
  for(const coll of ['reports','points','rings','records','months']){
   await ok(getDocs(collectionGroup(owner,coll)))
   await deny(getDocs(collectionGroup(a,coll)))
  }
  const log={hash:"a".repeat(64),author:"a",action:"PUBLISH",flags:['WALK'],createdAt:serverTimestamp()}
  await ok(setDoc(doc(a,'addressEvents/1'),log))
  await deny(setDoc(doc(b,'addressEvents/2'),log))
  await deny(getDoc(doc(b,'addressEvents/1')))
  await ok(updateDoc(doc(owner,'users/a'),{status:'FROZEN'}))
  await deny(setDoc(doc(a,route),fields))
  console.log("KX checked owner-only data, activation, training revocation, reports, requests and isolation")
 }finally{await env.cleanup()}
}
run().catch(e=>{console.error(e);process.exitCode=1})
