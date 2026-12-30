import {test} from 'node:test';
import assert from 'node:assert/strict';
import type {StateDefinition,PolicySettings} from '../src/api.ts';
import {orderedStates,policyDraft,policyInput,formatTimeout,timeoutCountdown,normalizedStateName,safeColour,foregroundFor,destinations} from '../src/settings-model.ts';
import {mapAvailabilityLabel} from '../src/model.ts';
import {readFileSync} from 'node:fs';
const create=(name:string,core:boolean):StateDefinition=>({id:name,name,core,colour:'#526F87',chatEligible:false,emailEligible:false,destination:'DESK',version:'1'});
test('core states are always Online, Away, Offline, then custom states',()=>{
  const states=[create('SLEEPING',false),create('OFFLINE',true),create('PLAYING',false),create('ONLINE',true),create('AWAY',true)];
  assert.deepEqual(orderedStates(states).map(s=>s.name),['ONLINE','AWAY','OFFLINE','SLEEPING','PLAYING']);
  assert.equal(states[0].name,'SLEEPING');
});
const initial:PolicySettings={chatLimit:5,emailLimit:5,idleSeconds:600,disconnectSeconds:30,idleStateId:'away-state',disconnectStateId:'',convertEnabled:false,endChatMode:'CLOSE',version:'4'};
test('policy draft keeps exact backend values, empty fallback and optimistic version',()=>{
  assert.deepEqual(policyInput(policyDraft(initial)),initial);
  assert.deepEqual(policyInput({...policyDraft(initial),chatLimit:'0',idleSeconds:'0'}),{...initial,chatLimit:0,idleSeconds:0});
});
test('reject blank, negative, fractional, or out-of-range policy values',()=>{
  for(const value of ['','-1','1.5','21','Infinity'])assert.equal(policyInput({...policyDraft(initial),chatLimit:value}),undefined);
  assert.equal(policyInput({...policyDraft(initial),idleSeconds:'86401'}),undefined);
  assert.equal(policyInput({...policyDraft(initial),disconnectSeconds:'86400'})?.disconnectSeconds,86400);
});
test('timeout helpers communicate explicit units and disabled timers',()=>{
  assert.equal(formatTimeout(600),'10 min');assert.equal(formatTimeout(30),'30 s');assert.equal(formatTimeout(0),'Disabled');
});
test('state color checks and custom map label are safe and readable',()=>{
  assert.equal(safeColour('red;position:absolute'),'#526F87');
  assert.equal(foregroundFor('#FFFFFF'),'#000000');
  assert.equal(foregroundFor('#000000'),'#FFFFFF');
  assert.equal(mapAvailabilityLabel({state:'COFFEE_BREAK',atDesk:false,connected:true}),'COFFEE BREAK · IDLE');
});
test('custom names match the canonical backend format',()=>{
  assert.equal(normalizedStateName('  Coffee break  '),'COFFEE_BREAK');
  assert.equal(normalizedStateName('  5 minute break  '),undefined);
  assert.equal(normalizedStateName('Sleep & play'),undefined);
});
test('destination catalogue exposes six real destination types and existing sprite art',()=>{
  assert.deepEqual(destinations.map(d=>d.code),['DESK','COFFEE','SOFA','FOOSBALL','MUAY_THAI','TABLE_TENNIS']);
  assert.equal(new Set(destinations.map(d=>d.asset)).size,6);
  const frames=[0,1,2,3].flatMap(i=>Object.keys(JSON.parse(readFileSync(new URL(`../public/art/sprites-${i}.json`,import.meta.url),'utf8')).frames));
  for(const destination of destinations) assert(frames.includes(destination.asset),destination.asset);
});

test('countdown is derived from an actual backend deadline',()=>{
  const now=Date.parse('2026-12-30T18:00:00Z');
  assert.equal(timeoutCountdown('',now),undefined);
  assert.equal(timeoutCountdown('invalid',now),undefined);
  assert.equal(timeoutCountdown('2026-12-30T18:00:30Z',now),'Rule in 30 s');
  assert.equal(timeoutCountdown('2026-12-30T18:00:00Z',now),'Timeout due');
});
