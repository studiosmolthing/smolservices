import { useEffect, useState } from 'react';
import {createRoot} from 'react-dom/client';
import {OfficeMap,roomKey} from './OfficeMap';
import {RecruitDialog,StateButtons} from './Dialogs';
import {AskBirb,InboxDialog} from './TicketDialogs';
import {BirbProfileDialog} from './BirbProfileDialog';
import {Sprite} from './Sprite';
import {CeoControls} from './CeoControls';
import {PresenceControls} from './PresenceControls';
import {SettingsDialog,type Theme} from './SettingsDialog';
import {StateBadge} from './StateBadge';
import {titleCase} from './model';
import {useOffice} from './useOffice';
import './style.css';
const initialTheme=():Theme=>{try{const t=localStorage.getItem('tiny-ceo-theme');return t==='dark'||t==='bright'?t:'light';}catch{return 'light';}};
function App() {
  const {snapshot,connection,error,busy,mutate,reconnect,clearError}=useOffice();
  const [theme,setTheme]=useState<Theme>(initialTheme),[room,setRoom]=useState('hq');
  const [ceoMode,setCeoMode]=useState(false);
  const [recruit,setRecruit]=useState(false),[inbox,setInbox]=useState<string|null>(null),[settings,setSettings]=useState(false),[chat,setChat]=useState(false),[manageId,setManageId]=useState<string|null>(null),[recruitmentId,setRecruitmentId]=useState<string>();
  const birbs=snapshot?.birbs||[],tickets=snapshot?.tickets||[],availableStates=snapshot?.settings?.states||[];
  const alerts=new Set(tickets.filter(t=>t.status!=='CLOSED' && t.routingPhase==='OFFERED').map(t=>t.offeredBirbId).filter(Boolean));
  const disabled=connection!=='ready';
  const waiting=tickets.filter(t=>t.routingPhase==='QUEUED'&&t.status!=='CLOSED').length;
  const roomNames:Record<string,string>={hq:'Headquarters',annex:'Annex',studio:'Studio'};
  const rooms=['hq',...Array.from(new Set(birbs.map(b=>roomKey(b.room)).filter(r=>r!=='hq')))];
  const selectedBird=birbs.find(b=>b.id===inbox);
  const managedBird=birbs.find(b=>b.id===manageId);
  useEffect(()=>{
    document.documentElement.dataset.theme=theme;
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content',theme==='dark'?'#1a2d3c':'#34495e');
    try{localStorage.setItem('tiny-ceo-theme',theme);}catch{}
  },[theme]);
  useEffect(()=>{if(!rooms.includes(room))setRoom('hq');},[room,rooms.join(',')]);
  return <>
    <header className="topbar">
      <div className="brand"><Sprite species="cockatiel" colour="lutino" size={39}/><div><h1>Tiny CEO</h1><small>by Dubiluco</small></div></div>
      <div className="nav-actions"><CeoControls dark={theme==='dark'} connection={connection} onRoleChange={setCeoMode}/><button onClick={()=>setInbox('all')}><span>✉</span> Inbox {alerts.size>0&&<b className="count">{alerts.size}</b>}</button><button onClick={()=>setSettings(true)}><span>⚙</span> Settings</button><button aria-label={theme==='dark'?'Switch to light mode':'Switch to dark mode'} onClick={()=>setTheme(theme==='dark'?'light':'dark')} title="Switch theme">{theme==='dark'?'☀':'☾'}</button></div>
    </header>
    <main className="main">
      <div className="office-title"><div><div className="eyebrow">{ceoMode?'CEO office · Owner account':'Demo office · Your own tiny office'}</div><h2>Good day, CEO!</h2><p>Little birbs. Big responsibilities. Very important coffee breaks.</p></div><button className="primary recruit" disabled={disabled||busy} onClick={()=>setRecruit(true)}>✦ Recruit birb</button></div>
      <div className={`connection ${connection}`} role="status"><span className="dot"/>{connection==='ready'?'Office connected':connection==='connecting'?'Connecting to the office…':'Backend disconnected · The office cannot make changes while offline'}{connection==='offline'&&<button className="secondary" onClick={reconnect}>Reconnect</button>}</div>
      {error&&<div className="error" role="alert"><span>{error}</span><button className="icon-button" aria-label="Dismiss error" onClick={clearError}>×</button></div>}
      <div className="workspace">
        <section className="map-panel">
          <div className="section-header"><div><h3>Office</h3><small>Tap a birb or its workstation to open the inbox; tap the office props for a little fun.</small></div><div className="room-tabs" aria-label="Office rooms">{rooms.map(r=><button key={r} className={room===r?'selected':''} aria-pressed={room===r} onClick={()=>setRoom(r)}>{roomNames[r]}</button>)}</div></div>
          <OfficeMap room={room} birbs={birbs} availableStates={availableStates} alertIds={alerts} dark={theme==='dark'} recruitmentId={recruitmentId} onRecruitmentPresented={id=>setRecruitmentId(current=>current===id?undefined:current)} onBirb={setInbox} onRecruit={()=>{if(!disabled)setRecruit(true);}}/>
          <footer className="map-footer"><span>☕ Coffee corner</span><span>🏓 Play zone</span><span>🪑 {birbs.filter(b=>roomKey(b.room)===room).length}/8 work spots</span></footer>
        </section>
        <aside className="roster">
          <div className="section-header"><div><h3>Birb team <span className="small-count">{snapshot?birbs.length:'–'}</span></h3><small>Availability & capacity</small></div><span className="online-count">{snapshot?birbs.filter(b=>b.state==='ONLINE'&&b.connected).length:'–'} online</span></div>
          <div className="team-stats"><div><small>Waiting</small><b>{snapshot?waiting:'–'}</b></div><div><small>Offered</small><b>{snapshot?tickets.filter(t=>t.routingPhase==='OFFERED'&&t.status!=='CLOSED').length:'–'}</b></div><div><small>Open</small><b>{snapshot?tickets.filter(t=>t.status==='OPEN').length:'–'}</b></div></div>
          <div className="team-list">{!snapshot?<p className="roster-empty">Waiting for your real office data…</p>:birbs.length===0?<div className="roster-empty"><Sprite species="cockatiel" colour="lutino" size={64}/><h3>A very quiet office.</h3><p>Recruit your first birb, set them online and ask a question.</p></div>:birbs.map(b=><article className="birb-card" key={b.id}>
            <button className="birb-person" onClick={()=>{setRoom(roomKey(b.room));setInbox(b.id);}}><Sprite species={b.species} colour={b.colour}/><span><strong>{b.name} {alerts.has(b.id)&&<b className="offer-mark">!</b>}</strong><small>{titleCase(b.species)} · {roomNames[roomKey(b.room)]}</small></span><StateBadge state={b.state} definition={availableStates.find(s=>s.name===b.state)}/></button>
            <StateButtons birb={b} availableStates={availableStates} mutate={mutate} busy={busy} disabled={disabled}/>
            <PresenceControls birb={b} mutate={mutate} busy={busy} disabled={disabled}/>
            <div className="profile-actions"><button aria-label={`Manage ${b.name}`} disabled={busy||disabled} onClick={()=>setManageId(b.id)}>Edit / remove</button></div>
            <div className="capacity"><div><span>💬 Chat <b>{b.chatUsed}/{b.chatMax}</b></span><progress value={b.chatUsed} max={b.chatMax||1}/></div><div><span>✉ Email <b>{b.emailUsed}/{b.emailMax}</b></span><progress value={b.emailUsed} max={b.emailMax||1}/></div></div>
          </article>)}</div>
        </aside>
      </div>
      <div className="office-note"><strong>How to play:</strong> Recruit → Online → Ask a Birb → Accept the ticket → Reply → Close. All tickets and assignments come from the backend.</div>
    </main>
    <button className="chat-launcher" onClick={()=>setChat(s=>!s)} aria-expanded={chat}><Sprite species="cockatiel" colour="lutino" size={51}/><span><strong>Ask a birb</strong><small>{chat?'Close chat':'Need help?'}</small></span><span className="chat-sparkle" aria-hidden="true">✦</span></button>
    {/* Keep the current customer conversation while the launcher is collapsed. */}
    <div hidden={!chat}><AskBirb tickets={tickets} policy={snapshot?.settings.policies} onClose={()=>setChat(false)} mutate={mutate} busy={busy} disabled={disabled} error={error}/></div>
    {recruit&&<RecruitDialog onClose={()=>setRecruit(false)} onDone={b=>{setRoom(roomKey(b.room));setRecruitmentId(b.id);setRecruit(false);}} mutate={mutate} busy={busy} disabled={disabled} error={error}/>}
    {inbox&&<InboxDialog birb={selectedBird} tickets={tickets} birbs={birbs} availableStates={availableStates} policy={snapshot?.settings.policies} onClose={()=>setInbox(null)} mutate={mutate} busy={busy} disabled={disabled} error={error}/>}
    {managedBird&&<BirbProfileDialog key={managedBird.id} birb={managedBird} onClose={()=>setManageId(null)} mutate={mutate} busy={busy} disabled={disabled} error={error}/>}
    {settings&&<SettingsDialog settings={snapshot?.settings} theme={theme} onTheme={setTheme} onClose={()=>setSettings(false)} error={error} mutate={mutate} busy={busy} disabled={disabled}/>}
  </>;
}
const root=document.getElementById('root');
if(root)createRoot(root).render(<App/>);
if('serviceWorker' in navigator && import.meta.env.PROD) {
  window.addEventListener('load',()=>{navigator.serviceWorker.register('/sw.js').catch(error=>console.warn('Offline shell unavailable',error));});
}
