import {randomUUID} from 'node:crypto'
import assert from 'node:assert/strict'
const base=process.env.API || 'http://127.0.0.1:18741/api/'
let cookie=''
async function call(path,data) {
  const res=await fetch(base+path,{method:data?'POST':'GET',headers:{cookie,'content-type':'application/json'},body:JSON.stringify(data)})
  if(res.headers.has('set-cookie')) cookie=res.headers.get('set-cookie').split(';')[0]
  const text=await res.text()
  if(!res.ok) throw Error(text)
  return text && JSON.parse(text)
}
const id=Date.now().toString().slice(-11)
await call('register',{username:'pay'+id,password:randomUUID()})
await call('people',{name:'支付测试',code:'TF'+id})
const people=(await call('me')).people.map(p=>p.id)
const {oid}=await call('orders',{tid:201,people,rid:randomUUID()})
for(let i=0;i<2;i++) await assert.rejects(call('orders',{tid:201,people,rid:randomUUID()}),/观演人已/)
await assert.rejects(call('orders',{tid:201,people,rid:randomUUID()}),/429/)
for(let i=0;i<100 && !(await call('orders')).length;i++) await new Promise(r=>setTimeout(r,100))
await Promise.all([1,2].map(()=>call('orders/'+oid+'/pay',{})))
const [order]=await call('orders')
assert.equal(order.state,'PAID')
assert.ok(order.ticket)
await assert.rejects(call('orders/'+oid+'/cancel',{}))
assert.equal((await call('orders'))[0].ticket,order.ticket)
console.log('PASS: repeated payment, ticket issuance and terminal state')
