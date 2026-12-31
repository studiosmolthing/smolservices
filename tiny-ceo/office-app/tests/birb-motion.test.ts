import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {approvedBird,motionDuration,motionPose,stateMotion,walkMotion,type BirbMotionManifest} from '../src/birb-motion.ts';
const manifest=JSON.parse(readFileSync(new URL('../public/art/birbs/manifest.json',import.meta.url),'utf8')) as BirbMotionManifest;
test('approved species and legacy fallback remain distinct',()=>{
  assert.equal(approvedBird(manifest,'cockatiel','light_grey')?.[0],'bibi');
  assert.equal(approvedBird(manifest,'pigeon','classic')?.[0],'pigeon');
  assert.equal(approvedBird(manifest,'lovebird','sky_blue'),undefined);
});
test('motion follows the actual path and server-selected state',()=>{
  assert.equal(walkMotion(-1,0),'left');assert.equal(walkMotion(2,0),'right');assert.equal(walkMotion(0,2),'front');
  assert.equal(walkMotion(0,0),undefined);
  const atDesk={state:'ONLINE',atDesk:true,connected:true};
  assert.equal(stateMotion(atDesk),'work');
  assert.equal(stateMotion({...atDesk,connected:false}),'idle');
  const away={state:'AWAY',atDesk:false,connected:true};
  assert.equal(stateMotion(away,{destination:'COFFEE'}),'water');
  assert.equal(stateMotion(away,{destination:'SOFA'}),'sleep');
  assert.equal(stateMotion(away,{destination:'FOOSBALL'}),'wiggleSide');
});
test('motion timing and reduced motion are deterministic',()=>{
  for(const name of ['lulu','coco','bibi','dudu']){
    const bird=manifest.birds[name];
    assert.equal(motionDuration(bird,'wiggleSide'),2400);
    assert.equal(motionPose(bird,'wiggleSide',154),24);
    assert.equal(motionPose(bird,'wiggleSide',155),25);
    assert.equal(motionPose(bird,'wiggleSide',2400),24);
    assert.equal(motionPose(bird,'wiggleSide',2000,true),24);
  }
});
