import {test} from 'node:test';
import assert from 'node:assert/strict';
import {api,type Birb} from '../src/api.ts';

const bird:Birb={
  id:'birb-test',name:'Lulu',species:'cockatiel',colour:'lutino',state:'ONLINE',
  connected:true,atDesk:true,room:'hq',x:13,y:7,version:'7',
  chatUsed:0,emailUsed:0,chatMax:5,emailMax:5
};

test('laptop mutation sends boolean and current version, returns server presence',async t=>{
  t.mock.method(globalThis,'fetch',async (path:string,options:RequestInit)=>{
    assert.equal(path,'/graphql');
    assert.equal(options.method,'POST');
    assert.equal(options.credentials,'same-origin');
    assert.equal((options.headers as Record<string,string>)['X-Tiny-Request'],'1');
    const body=JSON.parse(options.body as string);
    assert.match(body.query,/setLaptopConnection\(birbId:\$birbId,connected:\$connected,version:\$version\)/);
    assert.match(body.query,/connected atDesk/);
    assert.deepEqual(body.variables,{birbId:bird.id,connected:false,version:'7'});
    return Response.json({data:{setLaptopConnection:{...bird,connected:false,version:'8'}}});
  });
  assert.deepEqual(await api.setLaptopConnection(bird,false),{...bird,connected:false,version:'8'});
});

test('desk mutation uses server availability and coordinates rather than inventing a new state',async t=>{
  t.mock.method(globalThis,'fetch',async (_path:string,options:RequestInit)=>{
    const body=JSON.parse(options.body as string);
    assert.match(body.query,/setAtDesk\(birbId:\$birbId,atDesk:\$atDesk,version:\$version\)/);
    assert.deepEqual(body.variables,{birbId:bird.id,atDesk:false,version:'7'});
    return Response.json({data:{setAtDesk:{...bird,atDesk:false,state:'AWAY',x:4,y:6,version:'8'}}});
  });
  const result=await api.setAtDesk(bird,false);
  assert.equal(result.state,'AWAY');
  assert.equal(result.atDesk,false);
  assert.deepEqual([result.x,result.y],[4,6]);
});

test('presence conflicts are surfaced instead of silently changing the UI',async t=>{
  t.mock.method(globalThis,'fetch',async()=>Response.json({errors:[{message:'The office changed. Refresh and try again.'}]}));
  await assert.rejects(api.setAtDesk(bird,false),/The office changed/);
});
