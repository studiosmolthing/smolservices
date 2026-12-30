import {test} from 'node:test';
import assert from 'node:assert/strict';
import {api,type StateDefinition,type StateInput,type PolicySettings} from '../src/api.ts';
const draft:StateInput={id:'custom-id',name:'Sleeping',colour:'#5079A0',chatEligible:false,emailEligible:true,destination:'SOFA'};
const state:StateDefinition={...draft,name:'SLEEPING',core:false,version:'1'};
const appearance={theme:'LIGHT',accentColor:'#526F87',version:'1'};
const policies:PolicySettings={chatLimit:3,emailLimit:5,idleSeconds:60,disconnectSeconds:0,idleStateId:'custom-id',disconnectStateId:'',convertEnabled:false,endChatMode:'CLOSE',version:'7'};
test('create and update custom state use exact GraphQL fields and server canonical name',async t=>{
  let operation='createState';
  t.mock.method(globalThis,'fetch',async(path:string,request:RequestInit)=>{
    assert.equal(path,'/graphql'); const body=JSON.parse(request.body as string);
    assert.match(body.query,new RegExp(operation+'\\(stateId:\\$stateId'));
    const {id,...fields}=draft;
    assert.deepEqual(body.variables,{stateId:id,...fields,...(operation==='updateState'?{version:'1'}:{})});
    return Response.json({data:{[operation]:{...state,version:operation==='updateState'?'2':'1'}}});
  });
  assert.deepEqual(await api.createState(draft),state);
  operation='updateState';
  assert.equal((await api.updateState({...draft,version:'1'})).version,'2');
});
test('deletion asks for actual current settings rather than locally fabricating fallback',async t=>{
  const returned={states:[],policies:{...policies,idleStateId:'offline-id',version:'8'},appearance};
  t.mock.method(globalThis,'fetch',async(_path:string,request:RequestInit)=>{
    const body=JSON.parse(request.body as string);
    assert.match(body.query,/deleteState\(stateId:\$stateId,version:\$version\)/);
    assert.match(body.query,/policies \{/);
    assert.deepEqual(body.variables,{stateId:state.id,version:state.version});
    return Response.json({data:{deleteState:returned}});
  });
  assert.deepEqual(await api.deleteState(state),returned);
});
test('policy updates send numeric capacities and timeout values, including zero',async t=>{
  t.mock.method(globalThis,'fetch',async(_path:string,request:RequestInit)=>{
    const body=JSON.parse(request.body as string);
    assert.match(body.query,/updatePolicies\(chatLimit:\$chatLimit/);
    assert.deepEqual(body.variables,policies);
    return Response.json({data:{updatePolicies:{...policies,version:'8'}}});
  });
  assert.equal((await api.updatePolicies(policies)).version,'8');
});
test('snapshot reads real state definitions and policy settings',async t=>{
  const returned={birbs:[],tickets:[],settings:{states:[state],policies,appearance}};
  t.mock.method(globalThis,'fetch',async(_path:string,request:RequestInit)=>{
    const body=JSON.parse(request.body as string);assert.match(body.query,/settings \{ states \{ id name colour core chatEligible emailEligible destination version \}/);
    return Response.json({data:{office:returned}});
  });
  assert.deepEqual(await api.snapshot(),returned);
});
