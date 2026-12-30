import {useEffect,useState} from 'react';
import {ceoApi,googleAuthorizationUrl,type CeoStatus,type PublicOffice} from './ceo-api';
import {Modal} from './Dialogs';
import {OfficeMap,roomKey} from './OfficeMap';
import {Sprite} from './Sprite';
import {titleCase} from './model';
import {clearTicketHint} from './customer-recovery';

const roomNames:Record<string,string>={hq:'Headquarters',annex:'Annex',studio:'Studio'};
const nothing=()=>{};
export function CeoControls({dark,connection,onRoleChange}:{dark:boolean;connection:'connecting'|'ready'|'offline';onRoleChange:(owner:boolean|undefined)=>void}) {
  const [status,setStatus]=useState<CeoStatus>(),[view,setView]=useState<PublicOffice>();
  const [open,setOpen]=useState(false),[room,setRoom]=useState('hq');
  const [busy,setBusy]=useState(false),[error,setError]=useState('');
  useEffect(()=>{
    // Bootstrap and each reconnect may replace the office cookie.
    // Owner login must remain available even if anonymous guest admission is full.
    // Admission failure also sets offline, so query CEO status even then.
    // Preserve the last known role while the network itself is unavailable.
    if(connection!=='offline'){setStatus(undefined);onRoleChange(undefined);}
    let cancelled=false;
    ceoApi.status().then(s=>{if(!cancelled){setStatus(s);onRoleChange(s.ceo);}})
      .catch(()=>{if(!cancelled&&connection!=='offline'){setStatus(undefined);onRoleChange(undefined);}});
    return ()=>{cancelled=true;};
  },[connection,onRoleChange]);
  useEffect(()=>{
    const url=new URL(window.location.href);
    if(url.searchParams.get('ceoLogin')==='failed'){
      setError('CEO sign-in was not completed. Try again.');
      url.searchParams.delete('ceoLogin');
      window.history.replaceState(null,'',url.pathname+url.search+url.hash);
    }
  },[]);
  async function signIn(){
    setBusy(true);setError('');
    try{
      const result=await ceoApi.start();
      const target=googleAuthorizationUrl(result.authorizationUrl);
      if(!target) throw new Error('Invalid sign-in URL.');
      clearTicketHint();window.location.assign(target);
    }catch{setError('CEO sign-in is unavailable. Try again.');setBusy(false);}
  }
  async function signOut(){
    setBusy(true);setError('');
    try{await ceoApi.logout();clearTicketHint();window.location.replace('/');}
    catch{setError('Could not sign out. Try again.');setBusy(false);}
  }
  async function viewOffice(){
    setBusy(true);setError('');setView(undefined);setOpen(true);
    try{setView(await ceoApi.view());}
    catch{setError('CEO office is unavailable. Try again.');}
    finally{setBusy(false);}
  }
  if(!status?.enabled && !error) return null;
  // Fill only display-only shape requirements of the shared map; these values are not real capacities or versions.
  const birds=(view?.birbs??[]).map(b=>({...b,atDesk:true,version:'0',chatUsed:0,emailUsed:0,chatMax:0,emailMax:0}));
  const rooms=['hq',...new Set(birds.map(b=>roomKey(b.room)).filter(r=>r!=='hq'))];
  return <>
    {status?.enabled&&(status.ceo?
      <button disabled={busy} onClick={()=>void signOut()}>Sign out CEO</button>:
      <button disabled={busy} onClick={()=>void signIn()}>CEO sign in</button>)}
    {status?.publicOfficeAvailable&&!status.ceo&&<button disabled={busy} onClick={()=>void viewOffice()}>View CEO office</button>}
    {error&&!open&&<span className="ceo-error" role="alert">{error}</span>}
    {open&&<Modal title="CEO office · Read only" onClose={()=>{setOpen(false);setError('');}} wide error={error}>
      <div className="dialog-form">
        <p className="muted">You can visit but cannot change this office. Customer tickets and private details are hidden.</p>
        {busy&&!view?<p>Loading CEO office…</p>:view?.available?<>
          <div className="room-tabs" aria-label="CEO office rooms">
            {rooms.map(r=><button key={r} aria-pressed={room===r} onClick={()=>setRoom(r)}>{roomNames[r]}</button>)}
          </div>
          <OfficeMap room={rooms.includes(room)?room:'hq'} birbs={birds} availableStates={[]} alertIds={new Set()} dark={dark}
            readOnly onRecruitmentPresented={nothing} onBirb={nothing} onRecruit={nothing}/>
          <div aria-label="CEO birb team">
            {birds.length===0?<p>No birbs yet.</p>:birds.map(b=><div className="birb-person" key={b.id}>
              <Sprite species={b.species} colour={b.colour}/><span>{b.name}</span><span>{titleCase(b.state)}</span>
            </div>)}
          </div>
          <button className="secondary" disabled={busy} onClick={()=>void viewOffice()}>Refresh view</button>
        </>:<p>The CEO office has not been set up yet.</p>}
      </div>
    </Modal>}
  </>;
}
