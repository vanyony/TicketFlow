import http from 'node:http'
import {performance} from 'node:perf_hooks'

const url = new URL(process.env.URL || 'http://127.0.0.1:18741/api/catalog')
if (!['127.0.0.1','localhost'].includes(url.hostname)) throw Error('Local tests only')
const concurrency = 32
const agent = new http.Agent({keepAlive:true,maxSockets:concurrency})
function get() {
  return new Promise((resolve,reject)=>{
    http.get(url,{agent},res=>{
      res.resume()
      res.on('end',()=>res.statusCode===200 ? resolve() : reject(Error(String(res.statusCode))))
      res.on('error',reject)
    }).on('error',reject)
  })
}
async function round(duration) {
  const times=[]
  const start=performance.now()
  await Promise.all(Array.from({length:concurrency},async()=>{
    while(performance.now()-start<duration) {
      const t=performance.now()
      await get()
      times.push(performance.now()-t)
    }
  }))
  const seconds=(performance.now()-start)/1000
  times.sort((a,b)=>a-b)
  console.log({concurrency,requests:times.length,qps:Math.round(times.length/seconds),
    p99ms:+times[Math.floor(times.length*.99)].toFixed(2)})
}
await round(3000)
for(let i=0;i<3;i++) await round(8000)
agent.destroy()
