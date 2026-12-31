import { test } from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
const root=new URL('../public/art/birbs/',import.meta.url);
const manifest=JSON.parse(readFileSync(new URL('manifest.json',root),'utf8'));
test('approved v12 atlases have all 19 timelines and matching asset hashes',()=>{
  assert.equal(manifest.version,12);
  assert.equal(Object.keys(manifest.birds).length,8);
  for(const bird of Object.values(manifest.birds) as any[]){
    assert.equal(Object.keys(bird.motions).length,19);
    const bytes=readFileSync(new URL(bird.atlas,root));
    assert.equal(createHash('sha256').update(bytes).digest('hex'),bird.sha256);
    for(const timeline of Object.values(bird.motions) as [number,number][][]){
      for(const [pose,ms] of timeline){
        assert.ok(Number.isInteger(bird.frames[pose])&&bird.frames[pose]>=0);
        assert.ok(bird.frames[pose]<bird.width/manifest.frameWidth*bird.height/manifest.frameHeight);
        assert.ok(Number.isInteger(ms)&&ms>0);
      }
    }
  }
});
test('the four approved cockatiels share exactly Lulu’s side wiggle',()=>{
  const expected=Array.from({length:16},(_,i)=>[24+i%2,i===15?75:155]);
  for(const name of ['lulu','coco','dudu','bibi'])assert.deepEqual(manifest.birds[name].motions.wiggleSide,expected);
});
