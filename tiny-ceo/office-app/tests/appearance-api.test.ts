import {test} from 'node:test';
import assert from 'node:assert/strict';
import {api,type AppearanceSettings} from '../src/api.ts';

const input:AppearanceSettings={theme:'BRIGHT',accentColor:'#A9C5DB',version:'4'};
test('appearance update sends the reviewed version and only supported fields',async t=>{
  t.mock.method(globalThis,'fetch',async (path:string,request:RequestInit)=>{
    assert.equal(path,'/graphql');assert.equal(request.credentials,'same-origin');
    assert.equal((request.headers as Record<string,string>)['X-Tiny-Request'],'1');
    const body=JSON.parse(request.body as string);
    assert.match(body.query,/updateAppearance\(theme:\$theme,accentColor:\$accentColor,version:\$version\) \{ theme accentColor version \}/);
    assert.deepEqual(body.variables,input);
    return Response.json({data:{updateAppearance:{...input,version:'5'}}});
  });
  assert.deepEqual(await api.updateAppearance(input),{...input,version:'5'});
});
test('snapshot fetches persisted appearance with settings',async t=>{
  const expected={office:{birbs:[],tickets:[],settings:{states:[],policies:{},appearance:input}}};
  t.mock.method(globalThis,'fetch',async (_path:string,request:RequestInit)=>{
    assert.match(JSON.parse(request.body as string).query,/appearance \{ theme accentColor version \}/);
    return Response.json({data:expected});
  });
  assert.deepEqual((await api.snapshot()).settings.appearance,input);
});
test('failed or stale appearance mutation surfaces an error and no saved value',async t=>{
  t.mock.method(globalThis,'fetch',async()=>Response.json({errors:[{message:'The office changed. Refresh and try again.'}]}));
  await assert.rejects(api.updateAppearance(input),/The office changed/);
});
