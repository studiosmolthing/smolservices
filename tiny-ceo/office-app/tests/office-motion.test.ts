import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {workstationOccupant,dampedSway,bounceOffset,displayBirbSize,shortMapLabel,placeMapLabel} from '../src/office-motion.ts';
import {findPath,recruitSpawn,walkable,type RoomBlueprint} from '../src/model.ts';

for(const room of ['hq','annex','studio']){
  test(`${room}: a confirmed recruit can reveal beside its capsule and reach every work slot`,()=>{
    const map:RoomBlueprint=JSON.parse(readFileSync(new URL(`../public/art/${room}.room.json`,import.meta.url),'utf8'));
    for(const destination of map.destinations??[]){
      if(!/^desk-|^standing-/.test(destination.objectId))continue;
      for(const {tile} of destination.arrivalSlots){
        const spawn=recruitSpawn(map,tile);
        assert(walkable(spawn,map));
        assert.notEqual(findPath(spawn,tile,map.grid,map.collision),null);
      }
    }
  });
}
test('workstation click only selects the actual at-desk birb on that reserved tile',()=>{
  const slots=[{objectId:'desk-1',arrivalSlots:[{tile:{x:13,y:7}}]}];
  const away={id:'away',atDesk:false,x:13,y:7},other={id:'other',atDesk:true,x:19,y:7},owner={id:'owner',atDesk:true,x:13,y:7};
  assert.equal(workstationOccupant('desk-1-monitor',slots,[away,other,owner])?.id,'owner');
  assert.equal(workstationOccupant('desk-2',slots,[owner]),undefined);
  assert.equal(workstationOccupant('desk-1',slots,[away]),undefined);
});
test('cosmetic sway and ball movement settle instead of drifting',()=>{
  assert.equal(dampedSway(0,1000),0);
  assert.equal(dampedSway(1000,1000),0);
  assert(Math.abs(dampedSway(110,1000))<=17);
  assert.equal(Math.abs(bounceOffset(0,20)),0);
  assert(Math.abs(bounceOffset(1,20))<.000001);
});
test('layered motion atlas retains the original stand, bag, and table art',()=>{
  const {frames}=JSON.parse(readFileSync(new URL('../public/art/motion.json',import.meta.url),'utf8'));
  assert.deepEqual(Object.keys(frames),['boxing-bag-stand','boxing-bag-moving','table-tennis-without-ball']);
  assert.equal(frames['boxing-bag-stand'].frame.w,frames['boxing-bag-moving'].frame.w);
  assert.equal(frames['boxing-bag-stand'].frame.h,frames['boxing-bag-moving'].frame.h);
});

test('readable badges shorten long names and avoid covering birbs or each other',()=>{
  assert.equal(displayBirbSize,88);assert.equal(shortMapLabel('Long birb name'),'Long birb…');
  assert.equal(shortMapLabel('🐥🐣🐦',2),'🐥…');
  const bird={x:30,y:30,w:40,h:40},bounds={w:180,h:180},size={w:60,h:26};
  const first=placeMapLabel(bird,size,bounds,[bird]);assert(first);assert(first.y>=70);
  const second=placeMapLabel(bird,size,bounds,[bird,first]);assert(second);assert.notDeepEqual(first,second);
  assert.equal(placeMapLabel(bird,size,{w:40,h:40},[bird]),undefined);
});
