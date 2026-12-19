import {randomUUID} from 'node:crypto'
import assert from 'node:assert/strict'
const base='http://127.0.0.1:18741/api/'
const run=String(Date.now()).slice(-9)
const sleep=ms=>new Promise(r=>setTimeout(r,ms))
async function prepare(i) {
  let cookie=''
  async function api(path,data) {
    const res=await fetch(base+path,{method:data?'POST':'GET',
      headers:{cookie,'content-type':'application/json'},body:JSON.stringify(data)})
    if(res.headers.has('set-cookie')) cookie=res.headers.get('set-cookie').split(';')[0]
    const txt=await res.text()
    if(!res.ok) throw Error(res.status+' '+txt)
    return txt && JSON.parse(txt)
  }
  await api('register',{username:'race'+run+'_'+i,password:randomUUID()})
  for(const n of [i,99]) await api('people',{name:'测试'+n,code:'TF'+run+String(n).padStart(2,'0')})
  const contacts=(await api('me')).people
  return {api,people:contacts.map(p=>p.id),own:contacts.find(p=>p.name==='测试'+i).id}
}
const clients=[]
for(let i=0;i<24;i+=4) clients.push(...await Promise.all([0,1,2,3].map(j=>prepare(i+j))))
const stock=async()=> (await clients[0].api('stocks/12')).reduce((sum,t)=>sum+t.available,0)
const before=await stock()
for(let round=0;round<5;round++) {
  await sleep(1900)
  const results=await Promise.allSettled(clients.map(({api,people},i)=>
    api('orders',{tid:103+i%2,rid:randomUUID(),people})))
  const winners=results.filter(r=>r.status==='fulfilled')
  const conflicts=results.filter(r=>r.reason?.message.includes('观演人已'))
  const limited=results.filter(r=>r.reason?.message.startsWith('429'))
  console.log({round,accepted:winners.length,conflicts:conflicts.length,limited:limited.length,
    errors:results.length-winners.length-conflicts.length-limited.length})
  assert.equal(winners.length,1)
  assert.equal(conflicts.length,23)
  const {api}=clients[results.indexOf(winners[0])]
  const {oid}=winners[0].value
  assert.equal(await stock(),before-2)
  for(let j=0;j<200;j++) {
    const {state}=await api('result/12/'+oid)
    if(state==='CREATED') break
    await sleep(100)
  }
  const orders=(await Promise.all(clients.map(c=>c.api('orders')))).flat().filter(o=>o.state==='WAIT_PAY')
  assert.equal(orders.length,2)
  assert.ok(orders.every(o=>o.oid===oid))
  await api('orders/'+oid+'/cancel',{})
  assert.equal(await stock(),before)
}
console.log('PASS: 5 rounds, 24 accounts, 2 tiers, 1 shared attendee')
await sleep(5100)
const start=performance.now()
const orders=await Promise.all(clients.map(({api,own},i)=>api('orders',{
  tid:103+i%2,rid:randomUUID(),people:[own]
})))
const accepted=performance.now()-start
await Promise.all(orders.map(async({oid},i)=>{
  for(let j=0;j<200;j++) {
    if((await clients[i].api('result/12/'+oid)).state==='CREATED') return
    await sleep(50)
  }
  assert.fail('order timeout')
}))
console.log({orders:orders.length,acceptedMs:Math.round(accepted),createdMs:Math.round(performance.now()-start)})
assert.equal(await stock(),before-24)
await Promise.all(orders.map(({oid},i)=>clients[i].api('orders/'+oid+'/cancel',{})))
assert.equal(await stock(),before)
