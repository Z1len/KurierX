const {onDocumentCreated,onDocumentWritten}=require('firebase-functions/v2/firestore')
const {initializeApp}=require('firebase-admin/app')
const {getFirestore}=require('firebase-admin/firestore')
const {getMessaging}=require('firebase-admin/messaging')
const {payload}=require('./payload.cjs')
initializeApp()
exports.capacityNotification=onDocumentCreated({document:'capacity/{space}/people/{uid}/notices/{notice}',region:'europe-west3',maxInstances:2,timeoutSeconds:60,retry:true},async event=>{
 const {space,uid,notice}=event.params,body=payload(space,uid,notice,event.data?.data()??{})
 if(!body)return
 const db=getFirestore(),user=(await db.doc('users/'+uid).get()).data()
 if(user?.status!=='ACTIVE')return
 const key=(await db.doc('activation_keys/'+user.activationKeyId).get()).data()
 if(key?.test||key?.status!=='USED'||key.userId!==uid||key.deviceId!==user.deviceId)return
 const tokens=await db.collection(`capacity/live/people/${uid}/pushTokens`).get()
 for(let offset=0;offset<tokens.size;offset+=400){const docs=tokens.docs.slice(offset,offset+400).filter(d=>typeof d.data().token==='string');if(!docs.length)continue
  const result=await getMessaging().sendEachForMulticast({tokens:docs.map(d=>d.data().token),data:body,android:{priority:'high',ttl:86400000,collapseKey:'capacity-'+notice}})
  const invalid=['messaging/registration-token-not-registered','messaging/invalid-registration-token']
  await Promise.all(result.responses.map((r,i)=>!r.success&&invalid.includes(r.error?.code)?docs[i].ref.delete():Promise.resolve()))
  if(result.responses.some(r=>!r.success&&!invalid.includes(r.error?.code)))throw Error('Temporary FCM delivery failure')
 }
})

// Metadata follows owner status and entitlement edits; do not create synthetic live couriers.
async function refreshPerson(uid,fallbackUser,fallbackKey){
 if(!uid)return
 const db=getFirestore(),active=(await db.doc('users/'+uid).get()).data(),u=active??fallbackUser
 if(!u&&!fallbackKey)return
 const k=(u?(await db.doc('activation_keys/'+u.activationKeyId).get()).data():null)??fallbackKey
 if(!k)return
 const ref=db.doc(`capacity/${k.test?'demo-'+k.demoId:'live'}/people/${uid}`)
 await db.runTransaction(async tx=>{const current=await tx.get(ref);if(!current.exists)return
  tx.update(ref,active?{firstName:active.firstName,lastName:active.lastName,courierId:active.courierId,status:k.status==='USED'?active.status:'REVOKED',threeRings:k.threeRings===true,coordinator:k.coordinator===true}:{status:'DELETED'})
 })
}
exports.capacityUserMetadata=onDocumentWritten({document:'users/{uid}',region:'europe-west3',maxInstances:2,retry:true},event=>refreshPerson(event.params.uid,event.data?.before.data()))
exports.capacityKeyMetadata=onDocumentWritten({document:'activation_keys/{key}',region:'europe-west3',maxInstances:2,retry:true},event=>refreshPerson(event.data?.after.data()?.userId??event.data?.before.data()?.userId,null,event.data?.before.data()))
