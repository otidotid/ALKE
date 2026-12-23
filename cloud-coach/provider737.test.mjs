import test from 'node:test';
import assert from 'node:assert/strict';
import {DatabaseSync} from 'node:sqlite';
import worker,{governedProviderFetch,backupNeurons,backupSafeText,medicalBackupTopic} from './worker.js';
const model='openai/gpt-oss-20b';
const token='test-only-'.repeat(4);
function setup(t){
 const db=new DatabaseSync(':memory:'), original=globalThis.fetch, old=Date.now;
 let now=Math.floor(old()/86400000)*86400+3600, primaryCalls=0, backupCalls=0, status=429, backupError, last, answer='A short walk.';
 Date.now=()=>now*1000;
 t.after(()=>{Date.now=old; globalThis.fetch=original;db.close()});
 globalThis.fetch=async()=>{primaryCalls++;return new Response(JSON.stringify({usage:{total_tokens:200}}),{status,headers:{'Retry-After':'3600'}})};
 const env={ENABLE_WORKERS_AI_FALLBACK:'true',ENABLE_ACTIVITY_AI_DETECTION:'true',ENABLE_SLEEP_AI_DETECTION:'true',ACTIVITY_ACCESS_TOKEN:token,GROQ_API_KEY:'mock',
  DB:{prepare(sql){const q=db.prepare(sql);let args=[];return{bind(...a){args=a;return this},async run(){return {meta:q.run(...args)}},async first(){return q.get(...args)},async all(){return {results:q.all(...args)}}}}},
  AI:{async run(m,p){backupCalls++;last={m,p};if(backupError)throw backupError;return {status:'completed',output:[{type:'message',role:'assistant',status:'completed',content:[{type:'output_text',text:answer}]}],usage:{input_tokens:1000,output_tokens:300}}}}};
 const send=(module='training',e=env,options={})=>governedProviderFetch(e,module,model,'https://example.test',{method:'POST',body:JSON.stringify({input:[{role:'user',content:'run plan'}],max_output_tokens:300})},options);
 const row=()=>db.prepare('SELECT * FROM alke_workers_ai_budget_v733 ORDER BY day DESC LIMIT 1').get();
 const activity=(bins=Array.from({length:30},()=>[110,0.4,22,null,1,1]))=>worker.fetch(new Request('https://example.test/v1/activity/detect',{method:'POST',headers:{authorization:'Bearer '+token,'content-type':'application/json'},body:JSON.stringify({schemaVersion:'activity-detection-v1',requestId:'a'.repeat(64),activityConsent:true,startTs:Math.floor(now/30)*30-900,restingHr:60,bins,excludedIntervals:[],sensitivity:'HIGH'})}),env);
 const sleep=()=>worker.fetch(new Request('https://example.test/v1/sleep/detect',{method:'POST',headers:{authorization:'Bearer '+token,'content-type':'application/json'},body:JSON.stringify({schemaVersion:'sleep-detection-v1',requestId:'b'.repeat(64),sleepConsent:true,startTs:Math.floor(now/300)*300-3600,bins:[[75,.15,30,1,1,.9],[75,.15,30,1,1,.9],...Array.from({length:8},()=>[58,.02,60,1,1,.9]),[75,.15,30,1,1,.9],[75,.15,30,1,1,.9]],offsetMinutes:420,habitualMidsleepSec:10800,excludedIntervals:[]})}),env);
 return {db,env,send,row,activity,sleep,p:()=>primaryCalls,b:()=>backupCalls,last:()=>last,setStatus:v=>status=v,setAnswer:v=>answer=v,setError:v=>backupError=v,advance:v=>now+=v,now:()=>now};
}

const example = {activities:[{type:'WALKING',startBin:0,endBin:20,confidence:'HIGH'}]};
function configure(s){
  s.setAnswer(JSON.stringify(example));
  s.env.ALKE_WORKERS_AI_NEURONS='100';
  s.env.ALKE_MODEL_DAILY_REQUESTS='1';
  s.env.ALKE_MODEL_DAILY_TOKENS='1000';
}
test('cached Groq hold, D1 calls=76, neurons=2204, admission #77 and actual Activity JSON', async t=>{
  const s=setup(t);configure(s);
  assert.equal((await s.activity()).status,200);
  s.db.exec("UPDATE alke_workers_ai_budget_v733 SET calls=76,neurons=2204,blocked_until=0");
  s.advance(900);
  const r=await s.activity();
  assert.equal(r.status,200);assert.equal((await r.json()).activityDetection.activities[0].type,'WALKING');
  assert.equal(s.row().calls,77);assert.equal(s.row().neurons,2204+backupNeurons(model,1000,300));
  assert.equal(s.p(),1); assert.equal(s.b(),2);
});
test('D1 no longer blocks above 96 requests or 8000 neurons across both models',async t=>{
  const s=setup(t);configure(s);
  assert.equal((await s.send()).status,200);
  s.db.exec("UPDATE alke_workers_ai_budget_v733 SET calls=96,neurons=9999");
  for(const mod of ['today_focus','training','steps','coach_brief','nutrition']){
    assert.equal((await s.send(mod)).status,200);
  }
  assert.equal(s.row().calls,101);assert.ok(s.row().neurons>9999);
  assert.equal(s.p(),1);assert.equal(s.b(),6);
});
test('strong usage counters do not mask eligible Groq Activity after a rate hold',async t=>{
  const s=setup(t);configure(s);assert.equal((await s.activity()).status,200);
  s.db.exec("UPDATE alke_groq_budget_v732 SET calls=120,tokens=300000; UPDATE alke_activity_quota_v1 SET calls=150,tokens=220000");
  s.advance(3601);
  let sent=0;globalThis.fetch=async()=>{sent++;return Response.json({choices:[{message:{content:JSON.stringify(example)},finish_reason:'stop'}],usage:{total_tokens:750}})};
  const r=await s.activity();assert.equal(r.status,200);assert.equal(sent,1);assert.equal(s.b(),1);
  const g=s.db.prepare('SELECT * FROM alke_groq_budget_v732').get();assert.equal(g.calls,121);assert.equal(g.tokens,300750);
  const a=s.db.prepare('SELECT * FROM alke_activity_quota_v1').get();assert.equal(a.calls,151);assert.equal(a.tokens,220750);
});
test('concurrent Activity checks admit just one request, with no duplicate inference',async t=>{
 const s=setup(t);configure(s);
 const requests=await Promise.all([s.activity(),s.activity(),s.activity()]);
 assert.deepEqual(requests.map(r=>r.status).sort(),[200,429,429]);
 assert.equal(s.p(),1);assert.equal(s.b(),1);
 s.advance(9);assert.equal((await s.activity()).status,429);
 s.advance(1);assert.equal((await s.activity()).status,200);
 assert.equal(s.b(),2);
});
test('sleep no daily quota, 60-second endpoint cooldown remains',async t=>{
 const s=setup(t);
 s.setAnswer(JSON.stringify({episodes:[{type:'MAIN_SLEEP',startBin:2,endBin:10,confidence:'HIGH'}]}));
 assert.equal((await s.sleep()).status,200);
 s.db.exec("UPDATE alke_sleep_quota_v1 SET calls=25,tokens=100001; UPDATE alke_workers_ai_budget_v733 SET calls=250,neurons=10200");
 s.advance(59);assert.equal((await s.sleep()).status,429);assert.equal(s.b(),1);
 s.advance(1);assert.equal((await s.sleep()).status,200);assert.equal(s.b(),2);
});
test('both providers return 429, next eligible fallback resumes first',async t=>{
 const s=setup(t);configure(s);s.setError(Object.assign(new Error('rate limit'),{status:429}));
 const r=await s.activity();assert.equal(r.status,429);assert.equal(+r.headers.get('Retry-After'),60);
 s.advance(15);assert.equal((await s.activity()).status,429);assert.equal(s.p(),1);assert.equal(s.b(),1);
 s.advance(45);s.setError(undefined);assert.equal((await s.activity()).status,200);
 assert.equal(s.b(),2);assert.equal(s.p(),1);
});
test('actual Cloudflare daily pause does not block recovered Groq',async t=>{
 const s=setup(t);s.setError(new Error('4006 daily quota exceeded'));
 assert.equal((await s.send()).status,429);
 s.advance(3601);s.setStatus(200);
 assert.equal((await s.send()).status,200);assert.equal(s.p(),2);assert.equal(s.b(),1);
});
test('malformed fallback is not reported as successful workout or fresh quota error',async t=>{
 const s=setup(t);s.setAnswer('not valid');
 const r=await s.activity();assert.equal(r.status,502);assert.equal(s.b(),1);
});
test('primary authentication or ambiguous transport failure never attempts backup',async t=>{
 const s=setup(t);s.setStatus(403);assert.equal((await s.send()).status,403);
 globalThis.fetch=async()=>{throw Error('timeout')};await assert.rejects(()=>s.send(),/timeout/);
 assert.equal(s.b(),0);
});
test('Insights has no fallback sharing expansion and no model count block',async t=>{
 const s=setup(t);configure(s);s.setStatus(200);
 for(let i=0;i<7;i++) assert.equal((await s.send('insights')).status,200);
 assert.equal(s.p(),7);assert.equal(s.b(),0);
 s.setStatus(429);assert.equal((await s.send('insights')).status,429);assert.equal(s.b(),0);
});
function isolated(env,question,context) {
 return worker.fetch(new Request('https://example.test/v1/coach/chat',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({userId:'insights-test',conversationId:'ephemeral',question,healthContext:context,recentMessages:[]})}),env);
}
test('Insights through real handler sends one isolated Groq request after usage threshold',async t=>{
 const s=setup(t);configure(s);
 const requests=[];
 globalThis.fetch=async(url,params)=>{
   const payload=JSON.parse(params.body);requests.push(payload);assert.equal(payload.model,'openai/gpt-oss-120b');
   assert.match(JSON.stringify(payload.input),/isolated journal entry/);
   return Response.json({output_text:'Your journal has been updated.',status:'completed',usage:{total_tokens:1600}});
 };
 for(let i=0;i<2;i++) {
   const r=await isolated(s.env,'Produce Your Insight Summary using ALL available evidence','isolated journal entry');
   assert.equal(r.status,200);const j=await r.json();assert.equal(j.memorySaved,false);assert.equal(j.answer,'Your journal has been updated.');
   s.db.exec('UPDATE alke_groq_budget_v732 SET calls=96,tokens=190000');s.advance(3600);
 }
 assert.equal(requests.length,2);assert.equal(s.b(),0);
});
test('Today Focus 120B fallback and subsequent activity 20B have independent provider state',async t=>{
 const s=setup(t);configure(s);s.setAnswer('Your focus is ready. Check your plan.');
 const r=await isolated(s.env,"Create a concise ALKE Today's Focus insight from the latest Synthesis health recap. Charge=60, Effort=23, Rest=80.","Charge=60, Effort=23, Rest=80.");
 assert.equal(r.status,200);assert.match((await r.json()).answer,/focus is ready/);assert.equal(s.b(),1);
 assert.equal(s.last().m,'@cf/openai/gpt-oss-120b');
 s.setAnswer(JSON.stringify(example));
 assert.equal((await s.activity()).status,200);assert.equal(s.last().m,'@cf/openai/gpt-oss-20b');
 assert.equal(s.p(),2);assert.equal(s.b(),2);
});
test('Cloudflare structured native object response accepted above old request threshold',async t=>{
 const s=setup(t);configure(s);let count=0;
 s.env.AI.run=async(m,p)=>{count++;assert.equal(p.response_format.type,'json_schema');return {response:example,usage:{input_tokens:939,output_tokens:568}}};
 assert.equal((await s.activity()).status,200);
 s.db.exec('UPDATE alke_workers_ai_budget_v733 SET calls=76,neurons=2204');s.advance(11);
 const r=await s.activity();assert.equal(r.status,200);assert.equal(s.row().calls,77);assert.equal(s.row().neurons,2237);
 assert.equal((await r.json()).activityDetection.activities[0].type,'WALKING');assert.equal(count,2);
});

test('v739 primary summaries receive actual measured distance and local completion without extra requests', async t=>{
 const s=setup(t);s.env.DISABLE_EXTERNAL_REFERENCES='true';
 let calls=0;
 globalThis.fetch=async(url,p)=>{
   calls++;
   const input=JSON.stringify(JSON.parse(p.body).input);
   assert.match(input,/actual 10.00 km/);
   assert.match(input,/completed locally/);
   assert.match(input,/do not tell the user to perform it again/);
   return Response.json({output_text:input.includes('Help me lower my Fitness Age') ? 'SUMMARY: Your planned run is complete.\nWELL: You recorded your run.\nIMPROVE: Prioritize recovery.' : 'Your planned run is complete. Prioritize recovery.',status:'completed',usage:{total_tokens:500}});
 };
 const evidence='Recorded completed workouts: Treadmill run 60 min, actual 10.00 km, average pace 6:00 /km; Runna plan: 10 km completed locally (planned volume met).';
 for(const [question,context] of [
   ["Create a concise ALKE Today's Focus insight from the latest Synthesis health recap. Charge=60, Effort=20, Rest=80.","Charge=60, Effort=20, Rest=80. "+evidence],
   ['Produce Your Insight Summary using ALL available evidence',evidence],
   ['Help me lower my Fitness Age through sustainable changes.',evidence],
   ['Is my Runna plan done?',evidence],
 ]){
   const response=question==='Is my Runna plan done?' ? await worker.fetch(new Request('https://example.test/v1/coach/chat',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({userId:'test-personal',conversationId:'demo',question,healthContext:context,recentMessages:[]})}),s.env) : await isolated(s.env,question,context);
   assert.equal(response.status,200,await response.clone().text());
   assert.match((await response.json()).answer,/planned run is complete/);
   s.advance(3600);
 }
 assert.equal(calls,4);
 assert.equal(s.b(),0);
});
test('v739 Today fallback retains recorded distance and completion rule',async t=>{
 const s=setup(t);s.setAnswer('Your run is complete. Recover before adding more.');
 const r=await isolated(s.env,"Create a concise ALKE Today's Focus insight from the latest Synthesis health recap. Charge=60, Effort=20, Rest=80.","Charge=60, Effort=20, Rest=80. actual 10.00 km; completed locally (planned volume met)");
 assert.equal(r.status,200,await r.clone().text());
 assert.match(JSON.stringify(s.last().p.input),/actual 10.00 km/);
 assert.match(JSON.stringify(s.last().p.input),/do not tell the user to perform it again/);
 assert.equal(s.b(),1);
});
