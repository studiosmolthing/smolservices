import {test} from 'node:test';
import assert from 'node:assert/strict';
import {pollDelay,shouldPoll} from '../src/polling.ts';

test('poll only a visible, online browser', () => {
  assert.equal(shouldPoll(false,true),true);
  assert.equal(shouldPoll(true,true),false);
  assert.equal(shouldPoll(false,false),false);
  assert.equal(shouldPoll(true,false),false);
});
test('retry backoff respects ingress retry window and caps at 30 seconds', () => {
  assert.deepEqual([0,1,2,3,99].map(pollDelay), [1000,10000,20000,30000,30000]);
});
