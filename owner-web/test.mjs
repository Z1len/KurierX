import test from 'node:test'
import assert from 'node:assert/strict'
import {canonical,addressId,filterData,digest,newKey,escape,checkedUrl,validateTeam,match} from './public/model.mjs'
import {fit,mercator} from './public/map.mjs'
import {config} from './public/store.mjs'
test('Cross-account filtering, summed haléře, order sequence and date boundaries',()=>{
  const uid='a', date='2026-03-10'
  const ring={uid,date,routeId:'19',orders:[
    {name:'Jan Example',address:'Pražská',tipHellers:3900,cargo:'123451'},
    {name:'Eva Example',address:'Testovací',tipHellers:1500,cargo:'456752'}
  ]}
  const data={users:[{uid,firstName:'Test',lastName:'Řidič',courierId:'T17'},{uid:'b'}],
    rings:[ring,{...ring,uid:'b'},{...ring,date:'2026-03-11'}],
    months:[{uid,month:'2026-03',blocks:[{date},{date:'2026-03-09'},{date}]}],
    records:[{uid,date,studentName:'Václav Žák'}]}
  const all=filterData(data,{uid,from:date,to:date})
  assert.equal(all.blocks.length,2)
  assert.equal(all.rings.length,1)
  assert.equal(all.metrics.get(uid).total,5400)
  assert.equal(all.orders.length,2)
  assert.equal(all.records.length,1)
  for(const q of ['eva','TESTOVACI','456752']) {
    const group=filterData(data,{from:date,to:date,uid,q})
    assert.equal(group.orders.length,1)
    assert.equal(group.orders[0].n,2)
    assert.equal(group.rings[0].count,2)
    assert.equal(group.metrics.get(uid).total,1500)
  }
  assert.equal(filterData(data,{q:'ridic'}).orders.length,4)
  assert.equal(filterData(data,{q:'T17'}).orders.length,4)
  assert.equal(filterData(data,{q:'vaclav zak'}).records.length,1)
  assert.ok(match('Karel NovaK','Karel','Novák'))
})
test('Mobile-compatible address ID and activation key format',async()=>{
  const address='Pražská 121/4, Hlavní 123 45'
  assert.equal(canonical(address),'prazska 121 4 hlavni 12345')
  assert.equal(await addressId(address),'97e7cc99455e383694608bf1c3b0c4f1c0d59e28f907c4b833039940e0f2a54f')
  assert.notEqual(await addressId(address),await addressId(address.replace('121/4','4/121')))
  for(let i=0;i<100;i++){
    const key=newKey()
    assert.match(key,/^KX(?:-[A-HJ-NP-Z2-9]{4}){3}$/)
    assert.match(await digest(key.replaceAll('-','')),/^[a-f0-9]{64}$/)
  }
})
test('No direct HTML interpolation or unsafe URLs',()=>{
  assert.equal(escape('<a onclick="x">&'),'&lt;a onclick=&quot;x&quot;&gt;&amp;')
  assert.throws(()=>checkedUrl('javascript:alert(1)'))
  assert.throws(()=>checkedUrl('https://a:b@example.com/'))
  assert.throws(()=>config({projectId:'test',apiKey:'##'}))
  assert.throws(()=>config({projectId:'another-project',apiKey:'x'.repeat(32)}))
  assert.equal(config({projectId:'kurierx-94dad',apiKey:'x'.repeat(32)}).projectId,'kurierx-94dad')
  assert.equal(checkedUrl('https://forms.gle/abc'),'https://forms.gle/abc')
  const ring={orders:[null,false,{}, {name:{toString:0},tipHellers:'12'}]}
  validateTeam('rings',ring)
  assert.equal(ring.orders.length,2)
  assert.equal(ring.orders[1].tipHellers,null)
  assert.equal(ring.orders[1].name,'')
})
test('Map handles missing positions and identical addresses',()=>{
  assert.equal(mercator({lat:null,lon:14}),null)
  assert.equal(mercator({lat:90,lon:-9}),null)
  const p=mercator({lat:50.1,lon:14.5})
  assert.deepEqual(fit([p,p],320,260),{...p,z:17})
  const many=[p,mercator({lat:50.05,lon:14.4})]
  const view=fit(many,300,250)
  for(const v of many) {
    assert.ok(Math.abs(v.x-view.x)*256*2**view.z<150)
    assert.ok(Math.abs(v.y-view.y)*256*2**view.z<125)
  }
})
import {lessonVersion,sameLesson,lessonStats,OWNER} from './public/model.mjs'
const original={trainerName:'Eva Model',studentName:'Jan Žák',date:'2026-03-20',warehouse:'Liboc',
  rounds:2,variant:80,score:17,start:'07:00',cycle:'OT',createdAt:100,finishedAt:200}
test('Owner corrections preserve exams, distinguish zeroes, and support reversal',()=>{
  const edited=lessonVersion(original,{rounds:'0',date:'2026-03-23',trainerName:'Иван Петров',score:'0',uid:'x',_path:'x'},'OWNER_EDIT',300)
  assert.equal(edited.rev,1)
  assert.equal(edited.rounds,0)
  assert.equal(edited.score,0)
  assert.equal(edited.variant,80)
  assert.equal(edited.finishedAt,200)
  assert.equal(edited.actor,OWNER)
  assert.equal(edited.trainerName,'Иван Петров')
  assert.equal(edited.uid,undefined)
  assert.equal(edited._path,undefined)
  const deleted={...edited,rev:2,action:'DELETE',actor:'a',reason:'duplicate',state:'DELETED'}
  assert.equal(lessonVersion(deleted,{rounds:2},'OWNER_EDIT',400).state,'DELETED')
  assert.equal(lessonVersion(deleted,{},'RESTORE',400).state,'ACTIVE')
  const reverted=lessonVersion(deleted,original,'REVERT',400)
  assert.deepEqual(reverted,{...original,rev:3,state:'ACTIVE',actor:OWNER,reason:'',action:'RESTORE'})
  const reset=lessonVersion(reverted,{variant:'',score:''},'OWNER_EDIT',400)
  for(const key of ['variant','score','finishedAt'])assert.ok(!(key in reset))
  assert.equal(lessonVersion(reset,{variant:11,score:20},'OWNER_EDIT',500).finishedAt,500)
})
test('Concurrent edits, exam updates and invalid forms cannot pass a fresh-record check',()=>{
  assert.equal(sameLesson(original,null),false)
  assert.equal(sameLesson({...original,uid:'a',_id:'1'},{...original}),true)
  for(const field of ['rev','score','variant','state','studentName','actor','updatedAt','finishedAt']){
    assert.equal(sameLesson(original,{...original,[field]:777}),false)
  }
  for(const patch of [{date:'2026-02-29'},{variant:0},{score:21},{start:'24:30'},{rounds:'1.2'},
      {trainerName:'Ivan'},{studentName:'<script>'},{cycle:'NONE'},{warehouse:''},{variant:'',score:'2'}]){
    assert.throws(()=>lessonVersion(original,patch,'OWNER_EDIT',500))
  }
})
test('Deleted training remains searchable and does not count towards results',()=>{
  const removed={...original,uid:'a',state:'DELETED'}
  const data={users:[],rings:[],months:[],records:[removed,{...original,score:0}]}
  const {records}=filterData(data,{q:'zak'})
  assert.deepEqual(records,data.records)
  assert.deepEqual(lessonStats(records),{active:1,deleted:1,completed:1,average:0})
  assert.deepEqual(lessonStats([removed]),{active:0,deleted:1,completed:0,average:null})
})

test('Aggregate rings and legacy rows retain correct totals without customer details',async()=>{const {activityTotals}=await import('./public/model.mjs');const data={users:[{uid:'a',firstName:'Test'}],rings:[{uid:'a',date:'2027-01-02',routeId:'1',orders:[],orderCount:12,packages:30,tipHellers:9000},{uid:'a',date:'2027-01-02',routeId:'2',orders:[{tipHellers:1000}]}],months:[],records:[]};const visible=filterData(data,{});assert.deepEqual(activityTotals(visible),{count:13,tips:10000});assert.equal(visible.metrics.get('a').count,13);assert.equal(visible.metrics.get('a').total,10000);assert.equal(visible.orders.length,1);assert.equal(filterData(data,{q:'not found'}).rings.length,0)})
