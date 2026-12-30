import type {PolicySettings,Ticket,ChatMessage,EndChatMode} from './api';
export const isClosed=(t:Ticket)=>t.status==='CLOSED';
export const canCustomerReply=(t:Ticket)=>!isClosed(t);
export const canEndChat=(t:Ticket)=>t.channel==='CHAT'&&!isClosed(t);
export const canConvertTicket=(t:Ticket,policy?:PolicySettings)=>Boolean(policy?.convertEnabled)&&canEndChat(t);
export const canChangeTicketStatus=(t:Ticket)=>t.routingPhase==='ASSIGNED'&&Boolean(t.birbId)&&['OPEN','PENDING'].includes(t.status);
export function ticketRoutingLabel(ticket:Ticket) {
  if(isClosed(ticket))return 'No active routing';
  if(ticket.channel==='CHAT'&&!ticket.chatActive&&!ticket.birbId)return 'Inactive chat';
  if(ticket.retryPaused)return 'Retry paused';
  const labels:Record<string,string>={QUEUED:'Waiting for birb',OFFERED:'Offered',ASSIGNED:'Assigned',NONE:'Unassigned'};
  return labels[ticket.routingPhase]||ticket.routingPhase;
}
export function messageName(message:ChatMessage,customerView=false) {
  if(message.sender==='CUSTOMER'&&customerView)return 'You';
  return message.senderName||(message.sender==='BIRB'?'Birb':'Customer');
}
export function latestTicket(snapshot:Ticket|undefined,response:Ticket|undefined):Ticket|undefined {
  if(!snapshot)return response;
  if(!response)return snapshot;
  const first=BigInt(snapshot.version), second=BigInt(response.version);
  if(first!==second)return first>second?snapshot:response;
  return snapshot.messages.length>=response.messages.length?snapshot:response;
}

/** Irreversible actions always target the exact ticket/version the user reviewed. */
export type TicketConfirmation={kind:'close'|'convert';ticketId:string;version:string};
export function captureTicketConfirmation(ticket:Ticket,kind:TicketConfirmation['kind']):TicketConfirmation {
  return {kind,ticketId:ticket.id,version:ticket.version};
}
export function matchesTicketConfirmation(confirmation:TicketConfirmation|undefined,ticket:Ticket|undefined):boolean {
  return Boolean(confirmation&&ticket&&confirmation.ticketId===ticket.id&&confirmation.version===ticket.version);
}
export type EndChatConfirmation={ticketId:string;version:string;policyVersion:string;mode:EndChatMode};
function endMode(policy:PolicySettings):EndChatMode {
  return policy.convertEnabled&&policy.endChatMode==='CONVERT'?'CONVERT':'CLOSE';
}
export function captureEndChat(ticket:Ticket,policy:PolicySettings):EndChatConfirmation {
  return {ticketId:ticket.id,version:ticket.version,policyVersion:policy.version,mode:endMode(policy)};
}
export function matchesEndChat(confirmation:EndChatConfirmation|undefined,ticket:Ticket|undefined,policy:PolicySettings|undefined):boolean {
  return Boolean(confirmation&&ticket&&policy&&confirmation.ticketId===ticket.id&&confirmation.version===ticket.version&&
    confirmation.policyVersion===policy.version&&confirmation.mode===endMode(policy));
}

/** A routed offer or an assigned conversation still awaiting a birb reply. */
export function alertBirbIds(tickets:Ticket[]):Set<string> {
  const ids=new Set<string>();
  for(const ticket of tickets){
    if(isClosed(ticket)||ticket.channel==='CHAT'&&!ticket.chatActive)continue;
    if(ticket.routingPhase==='OFFERED'&&ticket.offeredBirbId){ids.add(ticket.offeredBirbId);continue;}
    if(ticket.routingPhase!=='ASSIGNED'||!ticket.birbId)continue;
    for(let i=ticket.messages.length-1;i>=0;i--){
      const sender=ticket.messages[i].sender;
      if(sender==='CUSTOMER'){ids.add(ticket.birbId);break;}
      if(sender==='BIRB')break;
    }
  }
  return ids;
}
