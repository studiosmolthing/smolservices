import { test } from 'node:test';
import assert from 'node:assert/strict';
import { findPath, spriteKey } from '../src/model.ts';
test('shortest path walks around an obstacle', () => {
  const path = findPath({x:0,y:0}, {x:2,y:0}, {width:3,height:3}, [{x:1,y:0,w:1,h:1}]);
  assert.equal(path?.length,4);
  assert.deepEqual(path?.at(-1),{x:2,y:0});
  assert.equal(path?.some(p=>p.x===1 && p.y===0),false);
});
test('blocked or unreachable target returns null', () => {
  assert.equal(findPath({x:0,y:0},{x:2,y:0},{width:3,height:3},[{x:1,y:0,w:1,h:3}]),null);
  assert.equal(findPath({x:0,y:0},{x:1,y:0},{width:3,height:3},[{x:1,y:0,w:1,h:1}]),null);
});
test('all recognised bird appearance keys resolve to sprites', () => {
  assert.equal(spriteKey('Lovebird','SKY_BLUE'),'lovebird_sky_blue');
  assert.equal(spriteKey('missing','unknown'),'cockatiel_lutino');
});
import {readFileSync} from 'node:fs';
for (const room of ['hq','annex','studio']) {
  test(`${room} work spots and destinations are reachable through the blueprint`, () => {
    const map=JSON.parse(readFileSync(new URL(`../public/art/${room}.room.json`,import.meta.url),'utf8'));
    for (const destination of map.destinations) {
      for (const slot of destination.arrivalSlots) {
        assert.notEqual(findPath(map.entrance.tile,slot.tile,map.grid,map.collision),null,`${room}: ${slot.id}`);
      }
    }
  });
}
import {mapAvailabilityLabel,presenceLabels} from '../src/model.ts';
test('laptop close does not hide the actual availability or imply idle',()=>{
  const birb={state:'ONLINE',connected:false,atDesk:true};
  assert.equal(mapAvailabilityLabel(birb),'ONLINE · DISCONNECTED');
  assert.deepEqual(presenceLabels(birb),{laptop:'Laptop closed · disconnected',location:'At desk'});
});
test('walk away is independent of disconnect and core state',()=>{
  const birb={state:'AWAY',connected:true,atDesk:false};
  assert.equal(mapAvailabilityLabel(birb),'AWAY · IDLE');
  assert.equal(presenceLabels(birb).location,'Away from desk · idle');
  assert.equal(mapAvailabilityLabel({...birb,connected:false}),'AWAY · DISCONNECTED · IDLE');
});
test('returning after a timeout does not invent an Online state',()=>{
  assert.equal(mapAvailabilityLabel({state:'OFFLINE',atDesk:true,connected:true}),'OFFLINE');
});
