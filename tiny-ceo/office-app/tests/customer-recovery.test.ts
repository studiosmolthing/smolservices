import {test} from 'node:test';
import assert from 'node:assert/strict';
import {CUSTOMER_TICKET_KEY,readTicketHint,saveTicketHint,clearTicketHint} from '../src/customer-recovery.ts';

test('only an opaque UUID is written to tab storage and explicit reset removes it',()=>{
  const values=new Map<string,string>();
  const storage={getItem:(key:string)=>values.get(key)??null,setItem:(key:string,value:string)=>{values.set(key,value);},removeItem:(key:string)=>{values.delete(key);}};
  const id='2db7def2-a10a-4ee1-902c-fc7355f79084';
  saveTicketHint('private message',storage);
  assert.equal(values.size,0);
  saveTicketHint(id,storage);
  assert.deepEqual([...values],[[CUSTOMER_TICKET_KEY,id]]);
  assert.equal(readTicketHint(storage),id);
  clearTicketHint(storage);
  assert.equal(readTicketHint(storage),undefined);
  storage.setItem(CUSTOMER_TICKET_KEY,'invalid');
  assert.equal(readTicketHint(storage),undefined);
});
test('blocked tab storage is a graceful no-op',()=>{
  const storage={getItem(){throw Error();},setItem(){throw Error();},removeItem(){throw Error();}};
  assert.doesNotThrow(()=>saveTicketHint('2db7def2-a10a-4ee1-902c-fc7355f79084',storage));
  assert.equal(readTicketHint(storage),undefined);
  assert.doesNotThrow(()=>clearTicketHint(storage));
});
