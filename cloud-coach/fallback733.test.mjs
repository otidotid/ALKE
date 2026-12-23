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
 const sleep=()=>worker.fetch(new Request('https://example.test/v1/sleep/detect',{method:'POST',headers:{authorization:'Bearer '+token,'content-type':'application/json'},body:JSON.stringify({schemaVersion:'sleep-detection-v1',requestId:'b'.repeat(64),sleepConsent:true,startTs:now-3600,bins:[[75,.15,30,1,1,.9],[75,.15,30,1,1,.9],...Array.from({length:8},()=>[58,.02,60,1,1,.9]),[75,.15,30,1,1,.9],[75,.15,30,1,1,.9]],offsetMinutes:420,habitualMidsleepSec:10800,excludedIntervals:[]})}),env);
 return {db,env,send,row,activity,sleep,p:()=>primaryCalls,b:()=>backupCalls,last:()=>last,setStatus:v=>status=v,setAnswer:v=>answer=v,setError:v=>backupError=v,advance:v=>now+=v,now:()=>now};
}
test('Groq primary, fallback opt-in and strict module allowlist',async t=>{
 const s=setup(t);s.setStatus(200);assert.equal((await s.send()).status,200);assert.equal(s.b(),0);
 s.setStatus(401);assert.equal((await s.send()).status,401);assert.equal(s.b(),0);
 s.setStatus(429);
 for(const module of ['labs','metabolic','breathing','rhythm','insights','aging_coach'])assert.equal((await s.send(module)).status,429);
 assert.equal((await s.send('training',{...s.env,ENABLE_WORKERS_AI_FALLBACK:'false'})).status,429);
 assert.equal((await s.send('training',{...s.env,AI:undefined})).status,429);
 assert.equal((await s.send('training',{...s.env,DB:undefined})).status,429);
 assert.equal((await s.send('training',s.env,{allowFallback:false})).status,429);
 assert.equal(s.b(),0);
 const res=await s.send();assert.equal(res.status,200);assert.equal(res.headers.get('X-ALKE-Fallback-Provider'),'workers-ai');
 assert.equal(s.last().m,'@cf/'+model);assert.equal(s.last().p.max_output_tokens,300);assert.equal(s.last().p.input[0].content,'run plan');
 assert.equal(s.row().neurons,backupNeurons(model,1000,300));
 assert.deepEqual(s.db.prepare('PRAGMA table_info(alke_workers_ai_budget_v733)').all().map(x=>x.name),['day','calls','neurons','blocked_until','last_activity','last_sleep']);
});
test('backup usage above previous ceilings, real provider limits and UTC reset',async t=>{
 const s=setup(t);
 assert.equal((await s.send()).status,200);assert.equal(s.row().calls,1);
 s.db.exec('UPDATE alke_workers_ai_budget_v733 SET neurons=6400');
 assert.equal((await s.send('activity')).status,200);assert.equal(s.b(),2);
 assert.equal((await s.send('training')).status,200);assert.equal(s.b(),3);
 s.db.exec('UPDATE alke_workers_ai_budget_v733 SET neurons=8000');
 assert.equal((await s.send()).status,200);assert.equal(s.b(),4);
 s.advance(86400);
 assert.equal((await s.send()).status,200);assert.equal(s.row().calls,1);
 s.setError(Object.assign(new Error('4006 daily quota exceeded'),{code:4006}));
 assert.equal((await s.send()).status,429);assert.equal(s.row().blocked_until,Math.floor(s.now()/86400)*86400+86400);
 const before=s.b();assert.equal((await s.send()).status,429);assert.equal(s.b(),before);
});
test('activity fallback uses original evidence validator, independent accounting and no redundant inference',async t=>{
 const s=setup(t);
 const stationary=Array.from({length:30},()=>[55,0,0,null,1,1]);
 assert.equal((await s.activity(stationary)).status,200);assert.equal(s.p(),0);assert.equal(s.b(),0);
 s.setAnswer(JSON.stringify({activities:[{type:'WALKING',startBin:0,endBin:20,confidence:'HIGH'}]}));
 let r=await s.activity();assert.equal(r.status,200,await r.clone().text());
 assert.equal((await r.json()).activityDetection.activities[0].type,'WALKING');
 assert.equal(s.db.prepare('SELECT tokens FROM alke_activity_quota_v1').get().tokens,0);
 assert.equal(s.b(),1);assert.equal(s.p(),1);
 assert.equal((await s.activity()).status,429);assert.equal(s.b(),1);
 s.advance(11);s.db.exec('UPDATE alke_activity_quota_v1 SET calls=100,last_ts=0');
 r=await s.activity();assert.equal(r.status,200,await r.clone().text());assert.equal(s.p(),1);assert.equal(s.b(),2);
 s.advance(11);s.setAnswer(JSON.stringify({activities:[{type:'WALKING',startBin:0,endBin:999,confidence:'HIGH'}]}));
 r=await s.activity();assert.ok(r.status!==200 || (await r.json()).activityDetection.activities.length===0);
});
test('sleep fallback uses original sleep evidence validator',async t=>{
 const s=setup(t);
 s.setAnswer(JSON.stringify({episodes:[{type:'MAIN_SLEEP',startBin:2,endBin:10,confidence:'HIGH'}]}));
 const r=await s.sleep();assert.equal(r.status,200,await r.clone().text());assert.equal((await r.json()).sleepDetection.episodes[0].type,'MAIN_SLEEP');assert.equal(s.b(),1);
});
test('sensitive context minimization, no clinical fallback',()=>{
 assert.ok(medicalBackupTopic('I have chest pain'));
 assert.ok(medicalBackupTopic('hasil darah'));
 assert.equal(backupSafeText('RUNNA: Easy Run\n\nLab Book: private result\n\nHRV recorded'), 'RUNNA: Easy Run\n\nHRV recorded');
});
test('Coach fallback retains real Runna context and memory without a second successful inference',async t=>{
 const s=setup(t);
 s.env.DISABLE_EXTERNAL_REFERENCES='true';
 s.db.exec(`CREATE TABLE coach_memories(user_id TEXT,category TEXT,memory_key TEXT,value TEXT,active INTEGER,updated_at INTEGER);
 CREATE TABLE coach_conversations(user_id TEXT,conversation_id TEXT,summary TEXT,updated_at INTEGER,PRIMARY KEY(user_id,conversation_id));`);
 const userId='fallback-test';
 const hash=Buffer.from(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(userId))).toString('hex');
 s.db.prepare('INSERT INTO coach_memories VALUES(?,?,?,?,1,1)').run(hash,'goal','running','Weekly goal 100km');
 s.setAnswer('Your Runna plan is a 12 km easy run.');
 const call=question=>worker.fetch(new Request('https://example.test/v1/coach/chat',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({userId,conversationId:'demo',question,healthContext:'RUNNA TODAY: 12km Easy Run\n\nLab Book: secret-lab-value\n\nHRV: 56 ms',recentMessages:[{role:'user',text:'Train in the morning'}]})}),s.env);
 const r=await call('What is my Runna training plan today?');
 assert.equal(r.status,200,await r.clone().text());
 assert.match((await r.json()).answer,/12 km easy run/i);
 const context=JSON.stringify(s.last().p.input);
 assert.match(context,/12km Easy Run/);assert.match(context,/Weekly goal 100km/);assert.match(context,/Train in the morning/);assert.doesNotMatch(context,/secret-lab-value/);
 assert.equal(s.p(),1);assert.equal(s.b(),1);
 const medical=await call('I have chest pain. What now?');
 assert.equal(medical.status,429);assert.equal(s.b(),1);
});
