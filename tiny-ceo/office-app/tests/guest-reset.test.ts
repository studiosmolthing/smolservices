import {test} from 'node:test';
import assert from 'node:assert/strict';
import {resetGuestOffice} from '../src/guest-reset.ts';

test('guest reset makes a single explicit confirmed same-origin POST',async t=>{
  let calls=0;
  t.mock.method(globalThis,'fetch',async (path:string,init:RequestInit)=>{
    calls++;assert.equal(path,'/api/v1/guest-sessions/reset');
    assert.equal(init.method,'POST');assert.equal(init.credentials,'same-origin');
    assert.deepEqual(init.headers,{'Content-Type':'application/json','X-Tiny-Request':'1'});
    assert.equal(init.body,'{"confirm":true}');assert.equal(init.cache,'no-store');
    return new Response('{"ok":true}',{status:200});
  });
  assert.deepEqual(await resetGuestOffice(),{kind:'reload'});
  assert.equal(calls,1);
});
test('ambiguous outcomes reload once, never retry',async t=>{
  let calls=0;
  t.mock.method(globalThis,'fetch',async ()=>{calls++;throw new Error('response lost');});
  assert.deepEqual(await resetGuestOffice(),{kind:'reload'});
  assert.equal(calls,1);
});
test('known forbidden or limit responses explain rejection; stale sessions reload',async t=>{
  let status=429,calls=0;
  t.mock.method(globalThis,'fetch',async ()=>{calls++;return new Response('',{status});});
  let answer=await resetGuestOffice();assert.equal(answer.kind,'rejected');assert.match('message' in answer?answer.message:'',/once/);
  status=403;answer=await resetGuestOffice();assert.equal(answer.kind,'rejected');assert.match('message' in answer?answer.message:'',/CEO/);
  for(status of [401,409,500,502])assert.deepEqual(await resetGuestOffice(),{kind:'reload'});
  assert.equal(calls,6);
});
