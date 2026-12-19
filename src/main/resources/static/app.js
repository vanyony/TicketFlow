async function api(path, data, method = data ? 'POST' : 'GET') {
  const res = await fetch('/api/' + path, {
    method, headers: {'Content-Type':'application/json'}, body: JSON.stringify(data)
  })
  const text = await res.text()
  const result = text && JSON.parse(text)
  if (!res.ok) throw Error(res.status===429?'请求过于频繁，请稍后重试':result.message || '请求失败，请重试')
  return result
}

Vue.createApp({
  data: () => ({
    me:{}, login:{}, person:{}, shows:[], sessions:[], tiers:[], people:[], orders:[],
    stock:{}, pid:null, sid:null, tid:null, tab:0, busy:false, message:'',
    states:{WAIT_PAY:'待支付', PAID:'已支付', CANCELLED:'已取消', CLOSED:'已超时'}
  }),
  computed: {
    grouped() { return Map.groupBy(this.orders, row => row.oid) }
  },
  async mounted() {
    Object.assign(this, await api('catalog'))
    this.select(this.shows[0].id)
    await this.refresh()
    setInterval(() => this.tab ? this.refresh() : this.stocks(), 5000)
  },
  methods: {
    date: v => new Date(v).toLocaleString('zh-CN',{hour12:false}),
    async auth(action) { await api(action,this.login); this.login={}; await this.refresh() },
    async logout() { await api('logout',{}); location.reload() },
    async refresh() {
      this.me = await api('me')
      if (this.me.username) this.orders = await api('orders')
    },
    select(id) { this.pid=id; this.session(this.sessions.find(s=>s.performance_id===id).id) },
    session(id) { this.sid=id; this.tid=null; this.stocks() },
    async stocks() {
      const sid = this.sid
      const rows = await api('stocks/'+sid)
      if (sid===this.sid) this.stock = Object.fromEntries(rows.map(t=>[t.id,t.available]))
    },
    async add() { await api('people',this.person); this.person={}; await this.refresh() },
    async remove(id) {
      await api('people/'+id,undefined,'DELETE')
      this.people=this.people.filter(p=>p!==id)
      await this.refresh()
    },
    async buy() {
      this.busy=true
      try {
        const order=await api('orders',{rid:crypto.randomUUID(),tid:this.tid,people:this.people})
        this.message='正在锁票，请稍候…'
        for(let i=0;i<130;i++) {
          const {state}=await api('result/'+order.sid+'/'+order.oid)
          if(state==='RELEASED') throw Error('锁票已释放，请重新购票')
          if(state!=='RESERVED') break
          if(i===129) throw Error('请在票夹确认订单状态')
          await new Promise(r=>setTimeout(r,500))
        }
        this.message=''
        this.people=[]
        this.tab=1
        await this.refresh()
      } finally { this.busy=false; this.stocks() }
    },
    async finish(oid,action) {
      await api('orders/'+oid+'/'+action,{})
      await this.refresh()
      await this.stocks()
    }
  }
}).use({install(app) {
  app.config.errorHandler=(err,vm)=>{
    vm.message=err.message
    setTimeout(()=>vm.message='',4500)
  }
}}).mount('#app')
