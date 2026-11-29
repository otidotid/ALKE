import assert from 'node:assert/strict';
import test from 'node:test';
import worker, { detectReasoningMode } from './worker.js';

const config = {GROQ_API_KEY:'fixture', DISABLE_EXTERNAL_REFERENCES:'true'};
const responses = text => Response.json({status:'completed',output_text:text});
const request = (path, data) => new Request('https://example.test'+path, {
  method:'POST', headers:{'content-type':'application/json'}, body:JSON.stringify(data),
});
async function post(path, data, env = {}) {
  const response = await worker.fetch(request(path, data), {...config,...env});
  assert.equal(response.status, 200, await response.clone().text());
  return response.json();
}
async function chat(question, data = {}, env = {}) {
  return post('/v1/coach/chat', {userId:'test-user', conversationId:'test-chat', question, ...data}, env);
}
function provider(t, reply) {
  const calls = [];
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.equal(url, 'https://api.groq.com/openai/v1/responses');
    const payload = JSON.parse(options.body);
    calls.push(payload);
    return responses(reply(payload));
  });
  return calls;
}

test('Coach receives cross-topic evidence and uses conclusion-first style with requested-number exception', async t => {
  const calls = provider(t, () => 'Pilih latihan ringan yang Anda sukai.');
  const context = [...Array.from({length:22},(_,i) => 'Entry '+i),'Only free during the lunch break.','Caffeine log: after lunch.'].join('\n');
  const result = await chat('Ada ide variasi latihan supaya tidak bosan?', {healthContext:context});
  assert.equal(calls[0].model, 'openai/gpt-oss-120b');
  assert.ok(calls[0].input[1].content.includes(context));
  assert.match(calls[0].input[0].content, /By default leave scores/);
  assert.match(calls[0].input[0].content, /asks for a value/);
  assert.equal(result.answer,'Pilih latihan ringan yang Anda sukai.');
  assert.equal(detectReasoningMode('kasih ide latihan saat nyeri', 'training'), 'injury_caution');
});

test('Insights uses only its own evidence, without looking up or saving conversation memory', async t => {
  const calls = provider(t, () => 'Catatan sore Anda memperlihatkan pola yang layak diamati lagi.');
  let dbCalls = 0;
  const result = await chat('Summarize sleep, workouts and caffeine from Insights.', {
    userId:'insights-fixture',healthContext:'Journal and mood fixture',recentMessages:[{role:'user',text:'unrelated memory fixture'}],
  }, {DISABLE_EXTERNAL_REFERENCES:'false',DB:{prepare(){ dbCalls++; throw Error('unexpected'); }}});
  assert.equal(dbCalls,0);
  assert.equal(calls.length,1);
  const prompt = JSON.stringify(calls[0].input);
  assert.match(prompt,/Journal and mood fixture/);
  assert.doesNotMatch(prompt,/unrelated memory fixture/);
  assert.match(prompt,/Use only the supplied Insights evidence/);
  assert.match(prompt,/By default leave scores/);
  assert.deepEqual(result.references,[]);
  assert.equal(result.memorySaved,false);
});

test('nutrition handles dish estimates, a diary question and an actual Indonesian meal differently', async t => {
  const calls = provider(t, p => p.input[0].content.includes('Food Intelligence')
    ? JSON.stringify({foodName:'Nasi goreng',caloriesKcal:520,assumptions:['Porsi warung biasa.']})
    : 'Porsinya paling menentukan perkiraannya.');
  const preview = await chat('Berapa kalori seporsi nasi goreng?');
  assert.equal(preview.intent,'food_preview');
  assert.equal(preview.nutrition,null);
  assert.match(calls[0].input[1].content,/There is no Nutrition Review card/);
  assert.equal((await chat('Berapa kalori saya hari ini?')).intent,'nutrition_summary');
  const meal = await chat('Saya tadi makan nasi goreng');
  assert.equal(meal.intent,'food_log');
  assert.equal(meal.nutrition.caloriesKcal,520);
  assert.match(meal.answer,/Perkiraan/);
  assert.doesNotMatch(meal.answer,/520/);
});

test('steps can review partial-day evidence with measured gait; respects Android rounding and weak coverage', async t => {
  const calls = provider(t, () => JSON.stringify({status:'ADJUST',factor:0.9,confidence:0.9,reason:'Gerak yang terekam mendukung sedikit penyesuaian.'}));
  const day = {schemaVersion:'steps-validator-v1',day:'2026-11-28',rawSteps:25,motionVolume:99,walkMinutes:3,runMinutes:0,stillMinutes:20,
    workoutType:'',workoutMinutes:0,meanHeartRate:null,sensorCoverage:0.55,recentDailySteps:[],algorithmConfidence:0.8};
  const check = async input => (await post('/v1/steps/validate',input,{ENABLE_STEPS_AI_VALIDATOR:'true'})).stepsValidation;
  assert.equal((await check(day)).finalSteps,22); // Same half-even result as Android.
  assert.equal((await check({...day,walkMinutes:0})).status,'PARTIAL');
  assert.equal((await check({...day,sensorCoverage:0.49})).status,'PARTIAL');
  assert.equal(calls.length,1);
});

test('Labs and metabolic estimate accept fenced valid JSON and reject a mismatched record', async t => {
  const ref = 'a'.repeat(64), fingerprint = 'b'.repeat(64), requestId = 'c'.repeat(64);
  const limits = ['No reported range.'];
  const finding = {recordRef:ref,fingerprint,identity:'UNCERTAIN',confidence:'LOW',domains:['other'],interpretation:'Context is limited.',evidence:[],limitations:limits};
  const lab = {schemaVersion:'lab-interpretation-v1',requestId,snapshotDay:'2026-11-28',observations:[
    {recordRef:ref,fingerprint,markerKey:'custom',unit:'unit',source:'manual',value:5}]};
  const metabolic = {schemaVersion:'metabolic-estimate-v1',requestId,snapshotDay:lab.snapshotDay,profile:{age:40,sex:'male'}, observations:[
    {...lab.observations[0],day:'2026-11-27',takenAt:100,valueText:null,displayName:null,sampleCondition:null,hoursSinceMeal:null,
      referenceText:null,note:null,interpretation:{identity:'UNCERTAIN',confidence:'LOW',domains:['other'],interpretation:'Context is limited.',limitations:limits}}]};
  let labRef = ref;
  const calls = provider(t, p => {
    const isLab = p.input[0].content.includes('Interpret laboratory evidence only');
    const payload = isLab ? {schemaVersion:lab.schemaVersion,requestId,findings:[{...finding,recordRef:labRef}]} :
      {schemaVersion:metabolic.schemaVersion,requestId,metabolicAgeDeltaYears:null,confidence:'LOW',recordRefs:[ref],reasoning:'Context is limited.',limitations:limits};
    return '```json\n'+JSON.stringify(payload)+'\n```';
  });
  const env = {ENABLE_LAB_INTERPRETATION:'true',ENABLE_METABOLIC_ESTIMATE:'true'};
  const interpret = () => post('/v1/labs/interpret',{labConsent:true,labRequest:lab},env);
  assert.equal((await interpret()).labInterpretation.findings.length,1);
  labRef = 'd'.repeat(64);
  assert.equal((await interpret()).labInterpretation,null);
  const result = await post('/v1/labs/metabolic',{labConsent:true,metabolicConsent:true,metabolicRequest:metabolic},env);
  assert.equal(result.metabolicEstimate.confidence,'LOW');
  assert.equal(result.metabolicEstimate.metabolicAgeDeltaYears,null);
  assert.match(calls[0].input[0].content,/practical meaning/);
  assert.match(calls[2].input[0].content,/overall conclusion/);
});
