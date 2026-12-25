const {initializeTestEnvironment, assertFails, assertSucceeds} = require('@firebase/rules-unit-testing')
const {doc, collection, setDoc, getDoc, getDocs, deleteDoc, query, limit, serverTimestamp} = require('firebase/firestore')
const {readFileSync} = require('node:fs')
const projectId = 'demo-kurierx'
async function main() {
  if (!readFileSync('test-hints.rules','utf8').includes(readFileSync('points.rules.fragment','utf8'))) throw Error('Pin rules out of sync')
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
    const points = 'address_hints/' + 'a'.repeat(64) + '/points'
    const pid = '12345678-0000-4000-8000-0123456789ab'
    const pin = (kind = 'ENTRANCE') => ({kind, lat:50, lon:14.5, author:'riderA', updatedAt:serverTimestamp()})
    const here = doc(first,points,pid), there = doc(second,points,pid)
    await assertSucceeds(setDoc(here,pin()))
    await assertSucceeds(getDoc(there))
    await assertSucceeds(getDocs(query(collection(second,points),limit(80))))
    await assertFails(getDocs(collection(second,points)))
    await assertFails(getDocs(query(collection(second,points),limit(81))))
    await assertFails(getDoc(doc(as('frozen'),points,pid)))
    await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(),points,pid)))
    await assertFails(setDoc(doc(as('revoked'),points,pid),{...pin(),author:'revoked'}))
    await assertFails(setDoc(doc(first,points,'invalid'),pin()))
    await assertFails(setDoc(there,{...pin(),author:'riderB'}))
    await assertFails(deleteDoc(there))
    for (const bad of [{author:'riderB'}, {note:'test'}, {kind:'OTHER'}, {updatedAt:123}, {lat:12.3}, {lon:100}, {lat:'50'}]) {
      await assertFails(setDoc(here,{...pin(),...bad}))
    }
    await assertSucceeds(setDoc(here,pin('PARKING')))
    await assertSucceeds(deleteDoc(here))
    console.log("Address report access checks passed")
  } finally { await env.cleanup() }
}
main().catch(e=>{ console.error(e); process.exitCode = 1 })
