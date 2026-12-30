import {useEffect,useRef,useState,type FormEvent} from 'react';
import {api,type Birb,type Channel,type ChatMessage,type Ticket,type NewTicket,type StateDefinition,type PolicySettings} from './api';
import {Modal} from './Dialogs';
import {Sprite} from './Sprite';
import {StateBadge} from './StateBadge';
import {PresenceControls} from './PresenceControls';
import {titleCase} from './model';
import {MessageTimestamp} from './MessageTimestamp';
import {readTicketHint,saveTicketHint,clearTicketHint} from './customer-recovery';
import {canChangeTicketStatus,canConvertTicket,canCustomerReply,canEndChat,isClosed,latestTicket,messageName,ticketRoutingLabel,captureTicketConfirmation,matchesTicketConfirmation,captureEndChat,matchesEndChat,type TicketConfirmation,type EndChatConfirmation} from './ticket-model';

type ActionProps={mutate:<T>(action:()=>Promise<T>)=>Promise<T|undefined>;busy:boolean;disabled:boolean;error?:string};
function MessageList({messages,customer=false}:{messages:ChatMessage[];customer?:boolean}) {
  const ref=useRef<HTMLDivElement>(null),stick=useRef(true);
  useEffect(()=>{if(stick.current&&ref.current)ref.current.scrollTop=ref.current.scrollHeight;},[messages.length]);
  return <div className={customer?'customer-messages':'message-list'} ref={ref} role="log" aria-live="polite" onScroll={e=>{const el=e.currentTarget;stick.current=el.scrollHeight-el.scrollTop-el.clientHeight<60;}}>
    {messages.map(message=><div className={message.sender==='BIRB'?'message from-birb':'message'} key={message.id}><div className="message-meta"><strong>{messageName(message,customer)}</strong><MessageTimestamp createdAt={message.createdAt}/></div><p>{message.body}</p></div>)}
  </div>;
}
function TicketBadge({ticket}:{ticket:Ticket}) {
  return <span className={`ticket-status ${ticket.status.toLowerCase()}`}>{titleCase(ticket.status)}</span>;
}
function ChannelBadge({ticket}:{ticket:Ticket}) {
  return <span className="ticket-channel">{ticket.channel==='CHAT'?'💬':'✉'} {titleCase(ticket.channel)}</span>;
}
const assignedTo=(t:Ticket,birb?:Birb)=>!birb||t.birbId===birb.id||t.offeredBirbId===birb.id;
type InboxProps=ActionProps&{birb?:Birb;tickets:Ticket[];birbs:Birb[];availableStates:StateDefinition[];policy?:PolicySettings;onClose:()=>void};
export function InboxDialog({birb,tickets,birbs,availableStates,policy,onClose,mutate,busy,disabled,error}:InboxProps) {
  const visible=tickets.filter(t=>assignedTo(t,birb));
  const [id,setId]=useState(visible[0]?.id||'');
  const ticket=visible.find(t=>t.id===id)||visible[0];
  const [reply,setReply]=useState(''),[confirm,setConfirm]=useState<TicketConfirmation>();
  const replyId=useRef(crypto.randomUUID());
  const assigned=birbs.find(b=>b.id===ticket?.birbId);
  const offered=birbs.find(b=>b.id===ticket?.offeredBirbId);
  useEffect(()=>{setReply('');replyId.current=crypto.randomUUID();setConfirm(undefined);},[ticket?.id]);
  async function sendReply(e:FormEvent) {
    e.preventDefault();
    if(!ticket||!reply.trim())return;
    const result=await mutate(()=>api.reply(ticket,replyId.current,reply.trim()));
    if(result){setReply('');replyId.current=crypto.randomUUID();}
  }
  async function confirmAction(){
    if(!ticket||!confirm||!matchesTicketConfirmation(confirm,ticket)||(confirm.kind==='convert'&&!canConvertTicket(ticket,policy)))return;
    const reviewed={...ticket,id:confirm.ticketId,version:confirm.version};
    const result=await mutate(()=>confirm.kind==='convert'?api.convertTicket(reviewed):api.close(reviewed));
    if(result)setConfirm(undefined);
  }
  const canReply=ticket&&!isClosed(ticket)&&ticket.routingPhase==='ASSIGNED'&&Boolean(ticket.birbId);
  const agentName=ticket?.assigneeName||assigned?.name||'Birb';
  const assignment=ticket?.assigneeName||assigned?.name||(offered?`Offered to ${offered.name}`:'Unassigned');
  return <Modal title={birb?`${birb.name}’s inbox`:'Office inbox'} onClose={onClose} wide error={error}>
    <div className="inbox-heading">{birb&&<Sprite species={birb.species} colour={birb.colour} size={48}/>}<div><h2>{birb?birb.name:'All tickets'}</h2><p>{visible.length} ticket{visible.length===1?'':'s'}</p></div>{birb&&<StateBadge state={birb.state} definition={availableStates.find(s=>s.name===birb.state)}/>}</div>
    {birb&&<div className="inbox-presence"><PresenceControls birb={birb} mutate={mutate} busy={busy} disabled={disabled}/><small className="muted">Laptop and desk activity are separate from availability.</small></div>}
    <div className="inbox-layout">
      <nav className="ticket-list" aria-label="Tickets">{visible.length===0?<p className="muted">No tickets yet.</p>:visible.map(t=><button key={t.id} className={ticket?.id===t.id?'selected':''} onClick={()=>setId(t.id)}>
        <span>{t.channel==='CHAT'?'💬':'✉️'} {t.subject||'Customer question'}</span><small>{titleCase(t.status)} · {ticketRoutingLabel(t)}</small>
      </button>)}</nav>
      {ticket?<article className="conversation">
        <h3>{ticket.subject||'Customer question'}</h3>
        <div className="ticket-meta"><p className="muted ticket-id">#{ticket.id.slice(0,8)}</p><ChannelBadge ticket={ticket}/><TicketBadge ticket={ticket}/></div>
        <MessageList key={ticket.id} messages={ticket.messages}/>
        {ticket.routingPhase==='OFFERED'&&!isClosed(ticket)&&<div className="offer-banner"><p>New ticket offered to {offered?.name||'a birb'}</p><button className="primary" disabled={busy||disabled} onClick={()=>void mutate(()=>api.acceptOffer(ticket))}>✓ Accept ticket</button></div>}
        {!isClosed(ticket)&&ticket.retryPaused&&<p className="muted">Three offers were missed. Waiting for an eligible birb to become available again.</p>}
        {!isClosed(ticket)&&ticket.channel==='CHAT'&&!ticket.chatActive&&<p className="muted">This chat is inactive. A customer follow-up can resume it.</p>}
        {!isClosed(ticket)&&ticket.routingPhase==='QUEUED'&&!ticket.retryPaused&&<p className="muted">Waiting for an available birb.</p>}
        {canReply&&<form onSubmit={sendReply} className="reply-box"><label htmlFor="office-reply">Reply as {agentName}</label><textarea id="office-reply" value={reply} onChange={e=>setReply(e.target.value)} placeholder="How can I help?" required maxLength={2000}/><div className="form-actions"><button className="primary" disabled={busy||disabled||!reply.trim()}>Send reply</button></div></form>}
        {isClosed(ticket)?<p className="closed">✓ This ticket is closed.</p>:<div className="ticket-actions">
          {canChangeTicketStatus(ticket)&&<div className="ticket-status-controls"><span className="muted">Change status</span><button aria-pressed={ticket.status==='OPEN'} className={ticket.status==='OPEN'?'selected':''} disabled={busy||disabled||ticket.status==='OPEN'} onClick={()=>void mutate(()=>api.changeTicketStatus(ticket,'OPEN'))}>Open</button><button aria-pressed={ticket.status==='PENDING'} className={ticket.status==='PENDING'?'selected':''} disabled={busy||disabled||ticket.status==='PENDING'} onClick={()=>void mutate(()=>api.changeTicketStatus(ticket,'PENDING'))}>Pending</button></div>}
          {!confirm?<div className="form-actions">{canConvertTicket(ticket,policy)&&<button className="secondary" disabled={busy||disabled} onClick={()=>setConfirm(captureTicketConfirmation(ticket,'convert'))}>✉ Convert to email</button>}<button className="secondary" disabled={busy||disabled} onClick={()=>setConfirm(captureTicketConfirmation(ticket,'close'))}>✓ Close ticket</button></div>:<div className="ticket-confirm">
            {!matchesTicketConfirmation(confirm,ticket)&&<p role="alert">The ticket changed. Review its latest status and confirm again.</p>}
            <p>{confirm.kind==='convert'?'Convert this chat to email? The ticket keeps its history and waits for an eligible email birb.':'Close this ticket? This ends the conversation and releases its reserved slot.'}</p>
            <div className="form-actions"><button disabled={busy} onClick={()=>setConfirm(undefined)}>{matchesTicketConfirmation(confirm,ticket)?'Cancel':'Review updated ticket'}</button><button className="primary" disabled={busy||disabled||!matchesTicketConfirmation(confirm,ticket)||(confirm.kind==='convert'&&!canConvertTicket(ticket,policy))} onClick={()=>void confirmAction()}>{confirm.kind==='convert'?'Confirm conversion':'Confirm close'}</button></div>
          </div>}
        </div>}
      </article>:<article className="empty"><span>✉</span><h3>A quiet day!</h3><p>Open Ask a Birb to create a ticket.</p></article>}
      {ticket&&<aside className="ticket-details"><h3>Details</h3><dl><dt>Channel</dt><dd><ChannelBadge ticket={ticket}/>{ticket.channel==='CHAT'&&<small className="channel-activity">{ticket.chatActive?'Active conversation':'Inactive conversation'}</small>}</dd><dt>Status</dt><dd><TicketBadge ticket={ticket}/></dd><dt>Assignment</dt><dd>{assignment}</dd><dt>Routing</dt><dd>{ticketRoutingLabel(ticket)}</dd></dl></aside>}
    </div>
  </Modal>;
}
type AskProps=ActionProps&{tickets:Ticket[];policy?:PolicySettings;active:boolean;onClose:()=>void};
export function AskBirb({tickets,policy,active,onClose,mutate,busy,disabled,error}:AskProps) {
  const [channel,setChannel]=useState<Channel>('CHAT'),[name,setName]=useState(''),[email,setEmail]=useState('visitor@example.test'),[subject,setSubject]=useState(''),[message,setMessage]=useState('');
  const [created,setCreated]=useState<Ticket>(),[followup,setFollowup]=useState(''),[endConfirm,setEndConfirm]=useState<EndChatConfirmation>();
  const ids=useRef({ticketId:crypto.randomUUID(),firstMessageId:crypto.randomUUID()});
  const followupId=useRef(crypto.randomUUID());
  const [restoreId,setRestoreId]=useState(readTicketHint);
  const [restoreState,setRestoreState]=useState<'waiting'|'checking'|'missing'|'error'>('waiting');
  const [retryRestore,setRetryRestore]=useState(0);
  const [confirmStartNew,setConfirmStartNew]=useState(false);
  // A hint is not authentication. Recover only from a scoped server read.
  useEffect(()=>{
    if(!restoreId||!active||disabled||busy)return;
    let cancelled=false;
    setRestoreState('checking');
    api.customerTicket(restoreId).then(found=>{
      if(cancelled)return;
      if(found&&found.id===restoreId){
        setConfirmStartNew(false);setCreated(found);setRestoreId(undefined);
      }
      else setRestoreState('missing');
    }).catch(()=>{if(!cancelled)setRestoreState('error');});
    return ()=>{cancelled=true;};
  },[restoreId,active,disabled,busy,retryRestore]);
  // The current OFFICE snapshot must still contain the authorized ticket. A reconnect
  // can replace the guest session; never display private data from its old workspace.
  const current=tickets.find(t=>t.id===created?.id);
  const ticket=restoreId||disabled||!current?undefined:latestTicket(current,created);
  async function submit(e:FormEvent) {
    e.preventDefault();
    const data:NewTicket={...ids.current,channel,customerName:name.trim(),customerEmail:email.trim(),subject:subject.trim(),message:message.trim()};
    if(disabled||busy||restoreId)return;
    // Persist the opaque ID before the request: a committed ticket may outlive its HTTP response.
    saveTicketHint(data.ticketId);
    const result=await mutate(async()=>{await api.initCustomer();return api.createTicket(data);});
    if(result)setCreated(result);
    else{
      // Never retain the unsent body for a hidden mutation retry. Only authorize a fresh read.
      setMessage('');setSubject('');setName('');setEmail('visitor@example.test');
      setRestoreState('waiting');setRestoreId(data.ticketId);
    }
  }
  async function sendFollowup(e:FormEvent){
    e.preventDefault();if(!ticket||!followup.trim()||!canCustomerReply(ticket))return;
    const result=await mutate(()=>api.customerReply(ticket,followupId.current,followup.trim()));
    if(result){setCreated(result);setFollowup('');followupId.current=crypto.randomUUID();}
  }
  async function endChat(){
    if(!ticket||!endConfirm||!canEndChat(ticket)||!matchesEndChat(endConfirm,ticket,policy))return;
    const reviewed={...ticket,id:endConfirm.ticketId,version:endConfirm.version};
    const result=await mutate(()=>api.endChat(reviewed,endConfirm.policyVersion));
    if(result){setCreated(result);setEndConfirm(undefined);setFollowup('');followupId.current=crypto.randomUUID();}
  }
  function reset(){
    clearTicketHint();setConfirmStartNew(false);setRestoreId(undefined);setRestoreState('waiting');
    setCreated(undefined);setMessage('');setFollowup('');setSubject('');setEndConfirm(undefined);
    ids.current={ticketId:crypto.randomUUID(),firstMessageId:crypto.randomUUID()};followupId.current=crypto.randomUUID();
  }
  const converts=endConfirm?.mode==='CONVERT';
  const startNewControl=confirmStartNew?<div className="ticket-confirm">
    <p>The original request may already exist or still be processing. Starting a different request could create a duplicate. It will not delete or close the previous request.</p>
    <div className="form-actions"><button disabled={busy} onClick={()=>setConfirmStartNew(false)}>Cancel</button><button className="primary" disabled={busy} onClick={reset}>Confirm start new</button></div>
  </div>:<button className="secondary" disabled={busy} onClick={()=>setConfirmStartNew(true)}>Start a new request</button>;
  return <section role="region" aria-label="Ask a Birb" className="customer-chat">
    <div className="window-header"><span>🐤 Ask a Birb</span><button className="icon-button" aria-label="Close chat window" title="Minimise chat (keeps it active)" onClick={onClose}>×</button></div>
    {error&&<p className="dialog-error" role="alert">{error}</p>}
    {restoreId?<div className="dialog-form">
      <p role="status">{disabled?'Reconnect to restore your request.':restoreState==='missing'?'No saved request was found yet. It may still be processing.':restoreState==='error'?'Could not restore your request. Try again.':'Restoring your request…'}</p>
      {(restoreState==='missing'||restoreState==='error')&&<p className="muted">Recovery needs the original valid customer session. If it has expired, the previous conversation cannot be recovered here. You may start a new request instead.</p>}
      {(restoreState==='missing'||restoreState==='error'||disabled)&&<div className="form-actions">
        <button className="secondary" disabled={disabled||busy} onClick={()=>{setRestoreState('waiting');setRetryRestore(n=>n+1);}}>Retry restore</button>
        {startNewControl}
      </div>}
    </div>:created&&!ticket?<div className="dialog-form">
      <p role="status">{disabled?'Reconnect to view your request.':'Waiting to sync your request in this office.'}</p>
      <div className="form-actions"><button className="secondary" disabled={busy||disabled} onClick={()=>{setRestoreState('waiting');setRestoreId(created.id);setCreated(undefined);}}>Retry restore</button>{startNewControl}</div>
    </div>:ticket?<div className="chat-content"><div className="chat-ticket-head"><h3>{ticket.subject}</h3><TicketBadge ticket={ticket}/></div><div className="ticket-meta"><ChannelBadge ticket={ticket}/><small>{ticketRoutingLabel(ticket)}</small></div>
      <MessageList key={ticket.id} messages={ticket.messages} customer/>
      {isClosed(ticket)?<p className="closed">Thanks for visiting! Your ticket has been closed.</p>:ticket.channel==='CHAT'&&!ticket.chatActive?<p className="muted">This chat is inactive. Send a message to resume it.</p>:ticket.retryPaused?<p className="muted">Our birbs missed a few offers. We're waiting for availability.</p>:<p className="muted">{ticket.routingPhase==='QUEUED'?'Waiting for an available birb…':ticket.routingPhase==='OFFERED'?'A birb is checking your ticket…':'Your birb will reply here.'}</p>}
      {canCustomerReply(ticket)&&<form className="customer-reply" onSubmit={sendFollowup}><label htmlFor="customer-reply">Your reply</label><textarea id="customer-reply" rows={2} maxLength={2000} required value={followup} onChange={e=>setFollowup(e.target.value)} placeholder={ticket.channel==='CHAT'?'Type your message…':'Add a follow-up…'}/><small className="muted">Use fictional demo details only.</small><button className="primary full-width" disabled={busy||disabled||!followup.trim()}>Send follow-up</button></form>}
      {canEndChat(ticket)?endConfirm?<div className="ticket-confirm">{!matchesEndChat(endConfirm,ticket,policy)&&<p role="alert">The ticket or End Chat policy changed. Review it and confirm again.</p>}<p>{converts?'End the live chat and continue this ticket as email?':'End chat and close this ticket?'}</p><div className="form-actions"><button disabled={busy} onClick={()=>setEndConfirm(undefined)}>{matchesEndChat(endConfirm,ticket,policy)?'Cancel':'Review updated ticket'}</button><button className="primary" disabled={busy||disabled||!matchesEndChat(endConfirm,ticket,policy)} onClick={()=>void endChat()}>Confirm end chat</button></div></div>:<button className="secondary full-width" disabled={busy||disabled||!policy} onClick={()=>{if(policy)setEndConfirm(captureEndChat(ticket,policy));}}>End chat</button>:<button className="secondary full-width" disabled={busy} onClick={reset}>Start a new request</button>}
      </div>:<form className="dialog-form" onSubmit={submit}>
      <p>Hi! What can our tiny team help with?</p>
      <div className="state-buttons">{(['CHAT','EMAIL'] as Channel[]).map(value=><button key={value} type="button" className={channel===value?'selected':''} aria-pressed={channel===value} onClick={()=>setChannel(value)}>{value==='CHAT'?'💬 Chat':'✉ Email'}</button>)}</div>
      <label>Name<input required maxLength={80} value={name} onChange={e=>setName(e.target.value)} placeholder="Your display name"/></label>
      <label>Demo email<input type="email" required maxLength={120} value={email} onChange={e=>setEmail(e.target.value)} pattern="[^@\s]+@[^@\s]+\.test" title="Use a fictional email ending in .test."/></label>
      <label>Subject<input required maxLength={120} value={subject} onChange={e=>setSubject(e.target.value)} placeholder="Seed questions"/></label>
      <label>Message<textarea rows={3} required maxLength={1500} value={message} onChange={e=>setMessage(e.target.value)} placeholder="Hi birb!"/></label>
      <small className="muted">Demo only. Use fictional names and .test email addresses. Do not enter real personal details, passwords, or sensitive messages. No real email is sent.</small>
      <button className="primary full-width" disabled={busy||disabled||!name.trim()||!subject.trim()||!message.trim()}>{busy?'Sending…':channel==='CHAT'?'Start chat':'Send ticket'}</button>
    </form>}
  </section>;
}
