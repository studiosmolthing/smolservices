import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import {api,type Birb,type Channel,type Ticket,type NewTicket,type StateDefinition} from './api';
import {titleCase,varieties} from './model';
import {orderedStates,safeColour} from './settings-model';
import {StateBadge} from './StateBadge';
import {Sprite} from './Sprite';
import {PresenceControls} from './PresenceControls';
type Mutate = <T>(action:()=>Promise<T>)=>Promise<T|undefined>;
export function Modal({title,children,onClose,wide=false,error}:{title:string;children:ReactNode;onClose:()=>void;wide?:boolean;error?:string}) {
  const ref=useRef<HTMLDialogElement>(null);
  useEffect(()=>{
    ref.current?.showModal();
    return ()=>ref.current?.close();
  },[]);
  return <dialog ref={ref} aria-label={title} className={`modal ${wide?'wide':''}`} onCancel={event=>{event.preventDefault();event.stopPropagation();onClose();}}>
    <div className="window-header"><span>{title}</span><button className="icon-button" aria-label="Close" onClick={onClose}>×</button></div>
    {error&&<p className="dialog-error" role="alert">{error}</p>}
    {children}
  </dialog>;
}
export function RecruitDialog({onClose,onDone,mutate,busy,disabled,error}:{onClose:()=>void;onDone:(birb:Birb)=>void;mutate:Mutate;busy:boolean;disabled:boolean;error?:string}) {
  const [index,setIndex]=useState(()=>Math.floor(Math.random()*varieties.length));
  const [name,setName]=useState<string>(varieties[index].name);
  const id=useRef(crypto.randomUUID());
  const v=varieties[index];
  const choose=(newIndex:number)=>{setIndex(newIndex);setName(varieties[newIndex].name);};
  async function submit(event:FormEvent){
    event.preventDefault();
    const birb=await mutate(()=>api.recruit(id.current,name.trim(),v.species,v.colour));
    if(birb)onDone(birb);
  }
  return <Modal title="Recruit a birb" onClose={onClose} error={error}>
    <form className="dialog-form" onSubmit={submit}>
      <div className="recruit-preview"><Sprite species={v.species} colour={v.colour} size={104}/><div><span className="eyebrow">A new tiny employee!</span><h2>{name||v.name}</h2><p>{titleCase(v.species)} · {v.label}</p></div></div>
      <label>Name<input value={name} onChange={e=>setName(e.target.value)} required maxLength={40} placeholder="e.g. Lulu"/></label>
      <div className="variety-grid">{varieties.map((item,i)=><button key={i} type="button" className={index===i?'selected':''} onClick={()=>choose(i)} aria-label={`${item.species} ${item.label}`} aria-pressed={index===i}><Sprite species={item.species} colour={item.colour} size={40}/><small>{item.label}</small></button>)}</div>
      <p className="muted">Every birb starts off duty. Set them Online to receive customer tickets.</p>
      <div className="form-actions"><button type="button" className="secondary" onClick={()=>choose((index+1+Math.floor(Math.random()*(varieties.length-1)))%varieties.length)}>Surprise me</button><button className="primary" disabled={busy||disabled||!name.trim()}>{busy?'Recruiting…':'✦ Welcome aboard'}</button></div>
    </form>
  </Modal>;
}
export function StateButtons({birb,availableStates,mutate,busy,disabled}:{birb:Birb;availableStates:StateDefinition[];mutate:Mutate;busy:boolean;disabled:boolean}) {
  const list=orderedStates(availableStates);
  const renderButton=(state:StateDefinition)=><button key={state.id} className={birb.state===state.name?'selected':''} data-state={state.name} aria-pressed={birb.state===state.name}
    disabled={busy||disabled||birb.state===state.name} onClick={()=>void mutate(()=>api.changeState(birb,state.name))}
    style={!state.core?{borderColor:safeColour(state.colour)}:undefined}>
    {!state.core&&<span className="state-swatch" style={{backgroundColor:safeColour(state.colour)}} aria-hidden="true"/>}{titleCase(state.name)}</button>;
  return <div aria-label={`${birb.name} availability`}><div className="state-buttons">{list.filter(s=>s.core).map(renderButton)}</div>
    {list.some(s=>!s.core)&&<div className="state-buttons custom-state-buttons">{list.filter(s=>!s.core).map(renderButton)}</div>}</div>;
}
const assignedTo=(t:Ticket,birb?:Birb)=>!birb||t.birbId===birb.id||t.offeredBirbId===birb.id;
export function InboxDialog({birb,tickets,birbs,availableStates,onClose,mutate,busy,disabled,error}:{birb?:Birb;tickets:Ticket[];birbs:Birb[];availableStates:StateDefinition[];onClose:()=>void;mutate:Mutate;busy:boolean;disabled:boolean;error?:string}) {
  const visible=tickets.filter(t=>assignedTo(t,birb));
  const [id,setId]=useState(visible[0]?.id||'');
  const ticket=visible.find(t=>t.id===id)||visible[0];
  const [reply,setReply]=useState('');
  const replyId=useRef(crypto.randomUUID());
  const assigned=birbs.find(b=>b.id===ticket?.birbId);
  const offered=birbs.find(b=>b.id===ticket?.offeredBirbId);
  async function sendReply(e:FormEvent) {
    e.preventDefault();if(!ticket||!reply.trim())return;
    const result=await mutate(()=>api.reply(ticket,replyId.current,reply.trim()));
    if(result){setReply('');replyId.current=crypto.randomUUID();}
  }
  return <Modal title={birb?`${birb.name}’s inbox`:'Office inbox'} onClose={onClose} wide error={error}>
    <div className="inbox-heading">{birb&&<Sprite species={birb.species} colour={birb.colour} size={48}/>}<div><h2>{birb?birb.name:'All tickets'}</h2><p>{visible.length} ticket{visible.length===1?'':'s'}</p></div>{birb&&<StateBadge state={birb.state} definition={availableStates.find(s=>s.name===birb.state)}/>}</div>
    {birb&&<div className="inbox-presence"><PresenceControls birb={birb} mutate={mutate} busy={busy} disabled={disabled}/><small className="muted">Laptop and desk activity are separate from availability.</small></div>}
    <div className="inbox-layout">
      <nav className="ticket-list" aria-label="Tickets">{visible.length===0?<p className="muted">No tickets yet.</p>:visible.map(t=><button key={t.id} className={ticket?.id===t.id?'selected':''} onClick={()=>{setId(t.id);setReply('');replyId.current=crypto.randomUUID();}}>
        <span>{t.channel==='CHAT'?'💬':'✉️'} {t.subject||'Customer question'}</span><small>{titleCase(t.status)} · {titleCase(t.routingPhase)}{t.channel==='CHAT'&&!t.chatActive&&t.status!=='CLOSED'?' · Inactive chat':''}</small>
      </button>)}</nav>
      {ticket?<article className="conversation">
        <h3>{ticket.subject||'Customer question'}</h3><p className="muted ticket-id">#{ticket.id.slice(0,8)}</p>
        <div className="message-list">{ticket.messages.map(m=><div key={m.id} className={m.sender.toUpperCase()==='BIRB'?'message from-birb':'message'}><strong>{m.sender.toUpperCase()==='BIRB'?(assigned?.name||'Birb'):'Customer'}</strong><p>{m.body}</p></div>)}</div>
        {ticket.routingPhase==='OFFERED'&&ticket.status!=='CLOSED'&&<div className="offer-banner"><p>New ticket offered to {offered?.name||'a birb'}</p><button className="primary" disabled={busy||disabled} onClick={()=>void mutate(()=>api.acceptOffer(ticket))}>✓ Accept ticket</button></div>}
        {ticket.status!=='CLOSED'&&Boolean(ticket.birbId)&&<form onSubmit={sendReply} className="reply-box"><label htmlFor="reply">Reply as {assigned?.name||'birb'}</label><textarea id="reply" value={reply} onChange={e=>setReply(e.target.value)} placeholder="How can I help?" required maxLength={2000}/><div className="form-actions"><button className="secondary" type="button" disabled={busy||disabled} onClick={()=>void mutate(()=>api.close(ticket))}>✓ Close ticket</button><button className="primary" disabled={busy||disabled||!reply.trim()}>Send reply</button></div></form>}
        {ticket.status==='CLOSED'&&<p className="closed">✓ This ticket is closed.</p>}
        {ticket.routingPhase==='QUEUED'&&ticket.status!=='CLOSED'&&<p className="muted">{ticket.retryPaused?'Three offers were missed. Waiting for availability or capacity to change.':'Waiting for an available birb.'}</p>}
      </article>:<article className="empty"><span>✉</span><h3>A quiet day!</h3><p>Open Ask a Birb to create a ticket.</p></article>}
      {ticket&&<aside className="ticket-details"><h3>Details</h3><dl><dt>Channel</dt><dd>{titleCase(ticket.channel)}{ticket.channel==='CHAT'&&<small className="channel-activity">{ticket.chatActive?'Active conversation':'Inactive conversation'}</small>}</dd><dt>Status</dt><dd>{titleCase(ticket.status)}</dd><dt>Assignment</dt><dd>{assigned?.name||offered?.name||'Unassigned'}</dd><dt>Routing</dt><dd>{ticket.retryPaused?'Waiting for availability change':titleCase(ticket.routingPhase)}</dd></dl></aside>}
    </div>
  </Modal>;
}
export function AskBirb({tickets,onClose,mutate,busy,disabled,error}:{tickets:Ticket[];onClose:()=>void;mutate:Mutate;busy:boolean;disabled:boolean;error?:string}) {
  const [channel,setChannel]=useState<Channel>('CHAT'),[name,setName]=useState(''),[email,setEmail]=useState('visitor@example.test'),[subject,setSubject]=useState(''),[message,setMessage]=useState('');
  const [created,setCreated]=useState<Ticket>();
  const ids=useRef({ticketId:crypto.randomUUID(),firstMessageId:crypto.randomUUID()});
  const ticket=tickets.find(t=>t.id===created?.id)||created;
  async function submit(e:FormEvent) {
    e.preventDefault();
    const data:NewTicket={...ids.current,channel,customerName:name.trim(),customerEmail:email.trim(),subject:subject.trim(),message:message.trim()};
    const result=await mutate(async()=>{await api.initCustomer();return api.createTicket(data);});
    if(result)setCreated(result);
  }
  function reset(){setCreated(undefined);setMessage('');setSubject('');ids.current={ticketId:crypto.randomUUID(),firstMessageId:crypto.randomUUID()};}
  return <section role="region" aria-label="Ask a Birb" className="customer-chat">
    <div className="window-header"><span>🐤 Ask a Birb</span><button className="icon-button" aria-label="Close chat window" onClick={onClose}>×</button></div>
    {error&&<p className="dialog-error" role="alert">{error}</p>}
    {ticket?<div className="chat-content"><div className="chat-ticket-head"><h3>{ticket.subject}</h3><span className="status">{titleCase(ticket.status)}</span></div><div className="customer-messages">
      {ticket.messages.map(m=><div className={m.sender.toUpperCase()==='BIRB'?'message from-birb':'message'} key={m.id}><strong>{m.sender.toUpperCase()==='BIRB'?'Birb':'You'}</strong><p>{m.body}</p></div>)}
      {ticket.status==='CLOSED'?<p className="closed">Thanks for visiting! Your ticket has been closed.</p>:ticket.channel==='CHAT'&&!ticket.chatActive?<p className="muted">This chat is inactive. The ticket is still {titleCase(ticket.status).toLowerCase()}.</p>:<p className="muted">{ticket.routingPhase==='QUEUED'?(ticket.retryPaused?'No birb accepted yet. We will try again when availability changes.':'Waiting for an available birb…'):ticket.routingPhase==='OFFERED'?'A birb is checking your ticket…':'Your birb will reply here.'}</p>}
      </div><button className="secondary full-width" onClick={reset}>Start a new {titleCase(channel).toLowerCase()}</button></div>:<form className="dialog-form" onSubmit={submit}>
      <p>Hi! What can our tiny team help with?</p>
      <div className="state-buttons">{(['CHAT','EMAIL'] as Channel[]).map(value=><button key={value} type="button" className={channel===value?'selected':''} onClick={()=>setChannel(value)}>{value==='CHAT'?'💬 Chat':'✉ Email'}</button>)}</div>
      <label>Name<input required maxLength={80} value={name} onChange={e=>setName(e.target.value)} placeholder="Your display name"/></label>
      <label>Demo email<input type="email" required maxLength={120} value={email} onChange={e=>setEmail(e.target.value)} pattern="[^@\s]+@[^@\s]+\.test" title="Use a fictional email ending in .test."/></label>
      <label>Subject<input required maxLength={120} value={subject} onChange={e=>setSubject(e.target.value)} placeholder="Seed questions"/></label>
      <label>Message<textarea rows={3} required maxLength={1500} value={message} onChange={e=>setMessage(e.target.value)} placeholder="Hi birb!"/></label>
      <small className="muted">Demo only. Use fictional names and .test email addresses. Do not enter real personal details, passwords, or sensitive messages. No real email is sent.</small>
      <button className="primary full-width" disabled={busy||disabled||!name.trim()||!subject.trim()||!message.trim()}>{busy?'Sending…':channel==='CHAT'?'Start chat':'Send ticket'}</button>
    </form>}
  </section>;
}
