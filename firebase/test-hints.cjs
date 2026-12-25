const {initializeTestEnvironment, assertFails, assertSucceeds} = require('@firebase/rules-unit-testing')
const {doc, collection, setDoc, getDoc, getDocs, deleteDoc, query, limit, serverTimestamp} = require('firebase/firestore')
const {readFileSync} = require('node:fs')
const projectId = 'demo-kurierx'
async function main() {
  const env = await initializeTestEnvironment({projectId, firestore: {rules:readFileSync('test-hints.rules', 'utf8')}})
  const base = 'address_hints/' + 'a'.repeat(64) + '/reports'
  const sample = () => ({tags:['NO_LIFT', 'PARKING'], updatedAt:serverTimestamp()})
  try {
    const as = uid => env.authenticatedContext(uid, {activeTestCourier: uid === 'riderA' || uid === 'riderB'}).firestore()
    const first = as('riderA'), second = as('riderB')
    const entry = doc(first,base,'riderA')
    await assertSucceeds(setDoc(entry,sample()))
    await assertSucceeds(getDoc(doc(second,base,'riderA')))
    await assertSucceeds(getDocs(query(collection(second,base),limit(80))))
    await assertFails(getDocs(collection(second,base)))
    await assertFails(getDocs(query(collection(second,base),limit(81))))
    await assertFails(getDocs(collection(first,'address_hints')))
    await assertFails(setDoc(doc(second,base,'riderA'),sample()))
    await assertFails(deleteDoc(doc(second,base,'riderA')))
    await assertFails(setDoc(doc(first,'address_hints','raw-address','reports','riderA'),sample()))
    for (const bad of [{note:'test'}, {tags:[]}, {tags:['STAIRS','STAIRS']}, {tags:['NO_LIFT','LIFT']}, {tags:['HOUSE','FLATS']}, {tags:['OTHER']}, {updatedAt:123}]) {
      await assertFails(setDoc(entry,{...sample(),...bad}))
    }
    await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(),base,'riderA')))
    for(const uid of ['noProfile','frozen','badDevice','badKey','revoked']) {
      const db = as(uid)
      await assertFails(getDoc(doc(db,base,'riderA')))
      await assertFails(setDoc(doc(db,base,uid),sample()))
    }
    await assertFails(getDoc(doc(second,'users','riderA')))
    await assertSucceeds(setDoc(entry,{...sample(),tags:['WALK']}))
    await assertSucceeds(deleteDoc(entry))
    console.log("Address report access checks passed")
  } finally { await env.cleanup() }
}
main().catch(e=>{ console.error(e); process.exitCode = 1 })
