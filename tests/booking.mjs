import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'

const base = process.env.API || 'http://127.0.0.1:18741/api/'
const run = Date.now().toString().slice(-10)
function account() {
  let cookie = ''
  return async (path, data) => {
    const res = await fetch(base + path, {
      method: data ? 'POST' : 'GET',
      headers: {cookie, 'content-type':'application/json'},
      body: JSON.stringify(data)
    })
    if (res.headers.has('set-cookie')) cookie = res.headers.get('set-cookie').split(';')[0]
    const body = await res.text()
    if (!res.ok) throw new Error(res.status + ' ' + body)
    return body && JSON.parse(body)
  }
}
const clients = [account(),account()]
const groups = await Promise.all(clients.map(async (api,i) => {
  await api('register',{username:'test'+run+i,password:randomUUID()})
  for (const n of [i,2]) await api('people',{name:'测试'+n,code:'TF'+run+n})
  return (await api('me')).people.map(p=>p.id)
}))
const stock = async () => (await clients[0]('stocks/11')).reduce((a,t)=>a+t.available,0)
const before = await stock()
const inputs = groups.map((people,i)=>({rid:randomUUID(),tid:101+i,people}))
const results = await Promise.allSettled(clients.map((api,i)=>api('orders',inputs[i])))
assert.equal(results.filter(r=>r.status==='fulfilled').length,1,JSON.stringify(results))
const winner = results.findIndex(r=>r.status==='fulfilled')
const loser = 1-winner
assert.match(results[loser].reason.message,/观演人/)
const {oid} = results[winner].value
async function created(api,order) {
  if(!order.sid) return
  for(let n=0;n<500;n++) {
    const r=await api('result/'+order.sid+'/'+order.oid)
    if(r.state==='CREATED') return
    assert.equal(r.state,'RESERVED')
    await new Promise(resolve=>setTimeout(resolve,100))
  }
  assert.fail('order timeout')
}
await created(clients[winner],results[winner].value)
assert.equal((await clients[winner]('orders',inputs[winner])).oid,oid)
assert.equal(await stock(),before-2)
assert.equal((await clients[loser]('orders')).length,0)
await assert.rejects(clients[loser]('orders/'+oid+'/cancel',{}),/订单不存在/)
await Promise.all([1,2].map(()=>clients[winner]('orders/'+oid+'/cancel',{})))
assert.equal(await stock(),before)
const retry = await clients[loser]('orders',{...inputs[loser],rid:randomUUID()})
await created(clients[loser],retry)
await clients[loser]('orders/'+retry.oid+'/cancel',{})
assert.equal(await stock(),before)
console.log('PASS: cross-tier contention, atomicity, retry, ownership and release')

