import {test} from 'node:test';
import assert from 'node:assert/strict';
import {api,type Birb,type Ticket} from '../src/api.ts';
const ticket:Ticket={id:'ticket',channel:'CHAT',status:'OPEN',routingPhase:'ASSIGNED',chatActive:true,retryPaused:false,subject:'Seeds',birbId:'birb',assigneeName:'Lulu',offerId:'offer',offeredBirbId:'birb',version:'7',messages:[]};
const birb:Birb={id:'birb',name:'Lulu',species:'cockatiel',colour:'lutino',state:'ONLINE',connected:true,atDesk:true,room:'hq',x:13,y:7,version:'4',chatUsed:1,emailUsed:0,chatMax:5,emailMax:5};

test('edit/remove birb use optimistic versions and server responses',async t=>{
  let operation='editBirb';
  t.mock.method(globalThis,'fetch',async(_path:string,request:RequestInit)=>{
    const body=JSON.parse(request.body as string);
    assert.match(body.query,new RegExp(operation+'\\(birbId:\\$birbId'));
    const variables={birbId:birb.id,version:'4'};
    if(operation==='editBirb') {
      assert.deepEqual(body.variables,{...variables,name:'Coco',species:'cockatiel',colour:'grey'});
      return Response.json({data:{editBirb:{...birb,name:'Coco',colour:'grey',version:'5'}}});
    }
    assert.deepEqual(body.variables,variables);
    return Response.json({data:{removeBirb:{id:birb.id,version:'5'}}});
  });
  assert.equal((await api.editBirb(birb,'Coco','cockatiel','grey')).name,'Coco');
  operation='removeBirb';
  assert.deepEqual(await api.removeBirb(birb),{id:birb.id,version:'5'});
});

test('customer reply sends only ticket/message/body and includes historical response names',async t=>{
  t.mock.method(globalThis,'fetch',async(_path:string,request:RequestInit)=>{
    const body=JSON.parse(request.body as string);
    assert.deepEqual(body.variables,{ticketId:ticket.id,messageId:'message-id',body:'More seeds please'});
    assert.match(body.query,/customerReply\(ticketId:\$ticketId,messageId:\$messageId,body:\$body\)/);
    assert.match(body.query,/assigneeName.*messages \{ id sender senderName body createdAt \}/s);
    return Response.json({data:{customerReply:{...ticket,version:'8'}}});
  });
  assert.equal((await api.customerReply(ticket,'message-id','More seeds please')).version,'8');
});

test('end chat, convert and status change retain actual returned lifecycle status',async t=>{
  let operation='endChat';
  t.mock.method(globalThis,'fetch',async(_path:string,request:RequestInit)=>{
    const body=JSON.parse(request.body as string);
    assert.match(body.query,new RegExp(operation+'\\(ticketId:\\$ticketId'));
    assert.deepEqual(body.variables,{ticketId:ticket.id,version:'7',...(operation==='changeTicketStatus'?{status:'PENDING'}:{}),...(operation==='endChat'?{expectedPolicyVersion:'12'}:{})});
    const update=operation==='endChat'?{status:'CLOSED'}:operation==='convertTicket'?{channel:'EMAIL',routingPhase:'QUEUED'}:{status:'PENDING'};
    return Response.json({data:{[operation]:{...ticket,...update,version:'8'}}});
  });
  assert.equal((await api.endChat(ticket,'12')).status,'CLOSED');
  operation='convertTicket';assert.equal((await api.convertTicket(ticket)).channel,'EMAIL');
  operation='changeTicketStatus';assert.equal((await api.changeTicketStatus(ticket,'PENDING')).status,'PENDING');
});

test('customer recovery queries by opaque ID and preserves definitive null versus transport failure',async t=>{
  let result:unknown={data:{customerTicket:ticket}};
  t.mock.method(globalThis,'fetch',async(path:string,request:RequestInit)=>{
    assert.equal(path,'/graphql');
    assert.equal(request.credentials,'same-origin');
    const body=JSON.parse(request.body as string);
    assert.match(body.query,/customerTicket\(ticketId:\$ticketId\)/);
    assert.deepEqual(body.variables,{ticketId:ticket.id});
    return Response.json(result);
  });
  assert.deepEqual(await api.customerTicket(ticket.id),ticket);
  result={data:{customerTicket:null}};
  assert.equal(await api.customerTicket(ticket.id),null);
  result={errors:[{message:'Session expired. Refresh the office.'}]};
  await assert.rejects(api.customerTicket(ticket.id),/Session expired/);
});
