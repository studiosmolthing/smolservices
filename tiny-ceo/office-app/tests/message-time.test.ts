import {test} from 'node:test';
import assert from 'node:assert/strict';
import {formatMessageTime} from '../src/message-time.ts';

test('the persisted UTC instant is displayed in the reader’s timezone',()=>{
  const instant='2026-12-31T18:15:00.123Z';
  assert.match(formatMessageTime(instant,'en-GB','UTC')!,/31 Dec.*18:15/);
  assert.match(formatMessageTime(instant,'en-GB','Asia/Singapore')!,/1 Jan.*0?2:15/);
});
test('missing and invalid timestamps do not show a fake time',()=>{
  for(const value of [undefined,'','later','2026-12-31T18:15:00','not-a-dateZ']){
    assert.equal(formatMessageTime(value),undefined);
  }
});
