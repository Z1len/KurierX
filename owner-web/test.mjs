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
