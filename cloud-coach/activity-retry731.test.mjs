import test from 'node:test';
import assert from 'node:assert/strict';
import worker from './worker.js';
const token = 'test-only-'.repeat(4);
const now = Math.floor(Date.now()/86400000)*86400+3600;
const bin = [110,0.4,22,null,1,1];
const env = {ENABLE_ACTIVITY_AI_DETECTION:'true', ACTIVITY_ACCESS_TOKEN:token, GROQ_API_KEY:'mock-test-only', DB:{prepare(){return {run:async()=>({meta:{changes:1}}),bind(){return this;}};}}};
function req(mode,bins=Array.from({length:30},()=>bin),excludedIntervals=[],gaitEvidence) {
  const body={schemaVersion:'activity-detection-v1',requestId:'a'.repeat(64),activityConsent:true,startTs:now-900,restingHr:60,bins,excludedIntervals};
  if(mode!==undefined) body.sensitivity=mode;
  if(gaitEvidence!==undefined) body.gaitEvidence=gaitEvidence;
  return new Request('https://example.test/v1/activity/detect',{method:'POST',headers:{authorization:'Bearer '+token,'content-type':'application/json'},body:JSON.stringify(body)});
}
import {DatabaseSync} from 'node:sqlite';
test('activity accounting and backoff',async t=>{
 const db=new DatabaseSync(':memory:');
 const original=globalThis.fetch,old=Date.now;
 const start=Math.floor(old()/86400000)*86400+3600;
 let current=start; Date.now=()=>current*1000;
 t.after(()=>{globalThis.fetch=original; Date.now=old; db.close()});
 const dbEnv={...env,DB:{prepare(sql){
  const q=db.prepare(sql);let args=[];
  return {bind(...a){args=a;return this},async run(){return {meta:q.run(...args)}},async first(){return q.get(...args)}}
 }}};
 const call=async()=>worker.fetch(req('HIGH'),dbEnv);
 const read=()=>db.prepare("SELECT * FROM alke_activity_quota_v1").get();
 let count=0;
 globalThis.fetch=async()=>{count++;return new Response('',{status:429,headers:{'retry-after':'1415'}})};
 const a=await call();
 assert.equal(a.status,429);assert.equal(a.headers.get("X-ALKE-Activity-Reason"),'provider_rate');
 assert.equal(a.headers.get('Retry-After'),'1415');assert.equal(read().tokens,0);assert.equal(read().calls,1);
 const b=await call();assert.equal(b.headers.get('Retry-After'),'10');
 assert.equal(b.headers.get("X-ALKE-Activity-Reason"),'cooldown');assert.equal(count,1);
 db.exec('UPDATE alke_activity_quota_v1 SET last_ts=0,calls=100');
 const c=await call();assert.equal(c.headers.get("X-ALKE-Activity-Reason"),'provider_rate');
 assert.equal(+c.headers.get('Retry-After'),1415);
 db.exec('UPDATE alke_activity_quota_v1 SET last_ts=0,calls=1,tokens=149999');
 assert.equal((await call()).headers.get("X-ALKE-Activity-Reason"),'provider_rate');assert.equal(count,1);
 db.exec('UPDATE alke_activity_quota_v1 SET last_ts=0,tokens=0');
 const hold=await call();assert.equal(hold.headers.get("X-ALKE-Activity-Reason"),"provider_rate");
 assert.equal(count,1);assert.equal(read().tokens,0);assert.equal(read().calls,1);
 current+=1416;

 globalThis.fetch=async()=>new Response(JSON.stringify({choices:[{finish_reason:'stop',message:{content:'{"activities":[]}'}}],usage:{total_tokens:1040}}));
 assert.equal((await call()).status,200);assert.equal(read().tokens,1040);
 db.exec('UPDATE alke_activity_quota_v1 SET last_ts=0');
 globalThis.fetch=async()=>new Response('',{status:401});
 assert.equal((await call()).headers.get("X-ALKE-Activity-Reason"),'provider_config');
 assert.equal(read().tokens,1040);
 db.exec('UPDATE alke_activity_quota_v1 SET last_ts=0');
 globalThis.fetch=async()=>{throw new Error('timeout')};
 assert.equal((await call()).status,503);assert.ok(read().tokens>1040);
});
test("activity precheck and independent model routing",async t=>{
 const {anyEligibleActivity,validateActivityResponse,alternateActivityModel}=await import("./worker.js")
 const original=globalThis.fetch,old=Date.now;Date.now=()=>now*1000;
 t.after(()=>{globalThis.fetch=original;Date.now=old})
 let calls=0;
 globalThis.fetch=async()=>{calls++;return new Response(JSON.stringify({choices:[{finish_reason:"stop",message:{content:'{"activities":[]}'}}],usage:{total_tokens:1234}}))}
 const stationary=Array.from({length:30},()=>[55,0,0,null,1,1])
 const x=await worker.fetch(req("HIGH",stationary),env)
 assert.equal(x.status,200);assert.equal((await x.json()).activityDetection.status,"COMPLETE")
 assert.equal(calls,0)
 for(const mode of ["LOW","MEDIUM","HIGH"]) {
  for(const bs of [stationary,Array.from({length:30},()=>bin),Array.from({length:30},(_,i)=>i%2?[60,0,0,null,1,1]:[null,null,null,null,0,0])]){
   const v=await req(mode,bs).json()
   const masked=bs.map(b=>b[1]===null?null:b)
   let any=false;
   for(let start=0;start<30;start++)for(let end=start+1;end<=30;end++)for(const type of ["WALKING","RUNNING","CLIMBING_STAIRS","CYCLING","STRENGTH_TRAINING","HIIT","WORKOUT"]){
    if(validateActivityResponse({activities:[{type,startBin:start,endBin:end,confidence:"HIGH"}]},v)?.length) any=true;
   }
   assert.equal(anyEligibleActivity(v,masked),any)
  }
 }
 assert.equal(alternateActivityModel({}),"openai/gpt-oss-120b")
 assert.equal(alternateActivityModel({ACTIVITY_AI_MODEL:"openai/gpt-oss-120b"}),"openai/gpt-oss-20b")
})
