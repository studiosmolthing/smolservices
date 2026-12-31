import {test} from 'node:test';
import assert from 'node:assert/strict';
import type {ChatMessage,PolicySettings,Ticket} from '../src/api.ts';
import {attentionByBirb,alertBirbIds,canChangeTicketStatus,canConvertTicket,canCustomerReply,canEndChat,latestTicket,messageName,ticketRoutingLabel,captureTicketConfirmation,matchesTicketConfirmation,captureEndChat,matchesEndChat} from '../src/ticket-model.ts';
import {policyDraft,policyInput} from '../src/settings-model.ts';
const ticket:Ticket={id:'ticket',channel:'CHAT',chatActive:true,retryPaused:false,status:'NEW',routingPhase:'QUEUED',subject:'Seeds',birbId:'',assigneeName:'',offerId:'',offeredBirbId:'',version:'1',messages:[]};
const policy:PolicySettings={chatLimit:5,emailLimit:5,idleSeconds:600,disconnectSeconds:30,idleStateId:'',disconnectStateId:'',convertEnabled:false,endChatMode:'CLOSE',version:'1'};
test('only assigned Open and Pending tickets expose the status toggle',()=>{
  assert.equal(canChangeTicketStatus(ticket),false);
  assert.equal(canChangeTicketStatus({...ticket,status:'OPEN',routingPhase:'ASSIGNED',birbId:'birb'}),true);
  assert.equal(canChangeTicketStatus({...ticket,status:'PENDING',routingPhase:'ASSIGNED',birbId:'birb'}),true);
  assert.equal(canChangeTicketStatus({...ticket,status:'CLOSED',routingPhase:'ASSIGNED',birbId:'birb'}),false);
});
test('followups may resume inactive chats and email, never closed tickets',()=>{
  assert(canCustomerReply({...ticket,chatActive:false}));
  assert(canCustomerReply({...ticket,channel:'EMAIL'}));
  assert.equal(canCustomerReply({...ticket,status:'CLOSED'}),false);
});
test('conversion is gated by policy and channel, and End Chat is distinct from Close',()=>{
  assert.equal(canConvertTicket(ticket,policy),false);
  assert(canConvertTicket(ticket,{...policy,convertEnabled:true}));
  assert(canConvertTicket({...ticket,chatActive:false},{...policy,convertEnabled:true}));
  assert.equal(canConvertTicket({...ticket,channel:'EMAIL'},{...policy,convertEnabled:true}),false);
  assert.equal(canEndChat({...ticket,status:'CLOSED'}),false);
  assert.equal(canEndChat({...ticket,channel:'EMAIL'}),false);
});
test('routing labels preserve paused and inactive states from server',()=>{
  assert.equal(ticketRoutingLabel({...ticket,retryPaused:true}),'Retry paused');
  assert.equal(ticketRoutingLabel({...ticket,chatActive:false}),'Inactive chat');
  assert.equal(ticketRoutingLabel({...ticket,status:'CLOSED'}),'No active routing');
});
test('history labels come from saved sender names, not the currently assigned birb',()=>{
  const message:ChatMessage={id:'m',sender:'BIRB',senderName:'Former Lulu',body:'Hi'};
  assert.equal(messageName(message),'Former Lulu');
  assert.equal(messageName({...message,sender:'CUSTOMER',senderName:'Visitor'},true),'You');
});
test('a completed action response is not replaced by an older polled ticket',()=>{
  const closed={...ticket,status:'CLOSED',version:'7'};
  assert.equal(latestTicket({...ticket,version:'6'},closed)?.status,'CLOSED');
  assert.equal(latestTicket({...ticket,channel:'EMAIL',version:'8'},closed)?.channel,'EMAIL');
});
test('policy conversion mode requires conversion enabled',()=>{
  assert.equal(policyInput({...policyDraft(policy),endChatMode:'CONVERT'}),undefined);
  assert.equal(policyInput({...policyDraft(policy),endChatMode:'CONVERT',convertEnabled:true})?.endChatMode,'CONVERT');
});

test('close/convert confirmation is invalid when selection or ticket version changes',()=>{
  for(const kind of ['close','convert'] as const){
    const captured=captureTicketConfirmation(ticket,kind);
    assert(matchesTicketConfirmation(captured,ticket));
    assert.equal(matchesTicketConfirmation(captured,{...ticket,id:'other-ticket'}),false);
    assert.equal(matchesTicketConfirmation(captured,{...ticket,version:'2'}),false);
  }
});
test('End Chat binds reviewed ticket and policy version and action',()=>{
  const captured=captureEndChat(ticket,policy);
  assert.equal(captured.mode,'CLOSE');
  assert(matchesEndChat(captured,ticket,policy));
  assert.equal(matchesEndChat(captured,{...ticket,version:'2'},policy),false);
  assert.equal(matchesEndChat(captured,ticket,{...policy,version:'2',convertEnabled:true,endChatMode:'CONVERT'}),false);
  assert.equal(matchesEndChat(captured,ticket,{...policy,version:'2'}),false);
});

test('alerts follow offered and unanswered assigned conversations, not stale or closed work',()=>{
  const customer:ChatMessage={id:'c',sender:'CUSTOMER',senderName:'Guest',body:'Hello'};
  const reply:ChatMessage={id:'r',sender:'BIRB',senderName:'Lulu',body:'Hi'};
  const assigned={...ticket,status:'OPEN',routingPhase:'ASSIGNED',birbId:'lulu',messages:[customer]};
  assert.deepEqual([...alertBirbIds([{...ticket,routingPhase:'OFFERED',offeredBirbId:'lulu'}])],['lulu']);
  assert.deepEqual([...alertBirbIds([assigned])],['lulu']);
  assert.equal(alertBirbIds([{...assigned,messages:[customer,reply]}]).size,0);
  assert.deepEqual([...alertBirbIds([{...assigned,messages:[customer,reply,customer]}])],['lulu']);
  assert.equal(alertBirbIds([{...assigned,status:'CLOSED'},{...assigned,chatActive:false},ticket]).size,0);
});
test('attention uses distinct ticket/message identities and accepts an offer without a duplicate event',()=>{
  const customer:ChatMessage={id:'c',sender:'CUSTOMER',senderName:'Guest',body:'Hello'};
  const offered={...ticket,id:'one',routingPhase:'OFFERED',offeredBirbId:'lulu',messages:[customer]};
  const assigned={...offered,status:'OPEN',routingPhase:'ASSIGNED',birbId:'lulu'};
  assert.deepEqual([...attentionByBirb([offered]).get('lulu')!],['one:c']);
  assert.deepEqual([...attentionByBirb([assigned]).get('lulu')!],['one:c']);
  assert.deepEqual([...attentionByBirb([offered,{...offered,id:'two'}]).get('lulu')!],['one:c','two:c']);
});
