import test from 'node:test'
import assert from 'node:assert/strict'
import {DatabaseSync} from 'node:sqlite'
import {governedGroqFetch} from './worker.js'
test('model usage after retired quota, isolation, settlement, backoff and UTC reset',async t=>{
 const db=new DatabaseSync(':memory:')
 const oldDate=Date.now, original=globalThis.fetch
 let now= Math.floor(oldDate()/86400000)*86400+3600
 Date.now=()=>now*1000
 t.after(()=>{Date.now=oldDate;globalThis.fetch=original;db.close()})
 const env={ALKE_MODEL_DAILY_REQUESTS:'2',ALKE_MODEL_DAILY_TOKENS:'5000',DB:{prepare(sql){
  const q=db.prepare(sql);let args=[]
  return {bind(...a){args=a;return this},async run(){return {meta:q.run(...args)}},async first(){return q.get(...args)}}
 }}}
 const a='openai/gpt-oss-20b',b='openai/gpt-oss-120b'
 let calls=0, status=200, tokens=280
 globalThis.fetch=async()=>{calls++;return new Response(JSON.stringify({usage:{total_tokens:tokens}}),{status,headers:{'Retry-After':'121'}})}
 const send=(module,model,output=400)=>governedGroqFetch(env,module,model,'https://example.test',{method:'POST',body:JSON.stringify({model,max_output_tokens:output,input:'test only'})})
 const row=model=>db.prepare('SELECT * FROM alke_groq_budget_v732 WHERE model=? ORDER BY day DESC LIMIT 1').get(model)
 assert.equal((await send('activity',a)).status,200)
 assert.equal(row(a).tokens,280)
 status=429
 assert.equal((await send('steps',a)).status,429)
 assert.equal(row(a).tokens,280)
 assert.equal(row(a).calls,2)
 assert.equal((await send('activity',a)).headers.get('Retry-After'),'121')
 assert.equal(calls,2)
 status=200
 assert.equal((await send('today_focus',b)).status,200)
 assert.equal((await send('coach',b)).status,200)
 assert.equal((await send('sleep',b)).status,200)
 now+=122
 assert.equal((await send('activity',a)).status,200)
 now=Math.floor(now/86400)*86400+86400
 assert.equal((await send('activity',a,4900)).status,200)
 assert.equal((await send('activity',a)).status,200)
 assert.equal(row(a).calls,2)
 assert.equal(row(a).tokens,560)
 assert.equal(calls,8)
 assert.deepEqual(db.prepare('PRAGMA table_info(alke_groq_budget_v732)').all().map(x=>x.name),['day','model','calls','tokens','blocked_until'])
})
test('automatic and interactive calls can both exceed previous model budgets',async t=>{
 const db=new DatabaseSync(':memory:')
 const original=globalThis.fetch
 t.after(()=>{globalThis.fetch=original;db.close()})
 const env={ALKE_MODEL_DAILY_REQUESTS:'10',ALKE_MODEL_DAILY_TOKENS:'10000',DB:{prepare(sql){
  const q=db.prepare(sql);let args=[]
  return {bind(...a){args=a;return this},async run(){return {meta:q.run(...args)}},async first(){return q.get(...args)}}
 }}}
 const b='openai/gpt-oss-120b'
 globalThis.fetch=async()=>new Response(JSON.stringify({usage:{total_tokens:120}}))
 const send=(module)=>governedGroqFetch(env,module,b,'https://example.test',{method:'POST',body:JSON.stringify({model:b,max_output_tokens:300,input:'test only'})})
 for(let i=0;i<8;i++)assert.equal((await send('today_focus')).status,200)
 assert.equal((await send('sleep')).status,200)
 assert.equal((await send('daily')).status,200)
 assert.equal((await send('nutrition')).status,200)
 assert.equal((await send('daily')).status,200)
 assert.equal(db.prepare('SELECT calls FROM alke_groq_budget_v732').get().calls,12)
})
