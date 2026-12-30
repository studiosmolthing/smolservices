import {useEffect,useState,type FormEvent} from 'react';
import {api,type OfficeSettings,type StateDefinition,type StateInput,type PolicySettings} from './api';
import {Modal} from './Dialogs';
import {ArtSprite} from './Sprite';
import {StateBadge} from './StateBadge';
import {titleCase} from './model';
import {AppearanceEditor} from './AppearanceEditor';
import type {AppearancePreference} from './appearance-model';
import {destinationDetails,destinations,formatTimeout,normalizedStateName,orderedStates,policyDraft,policyInput,safeColour,type PolicyDraft} from './settings-model';

type MutationProps={
  mutate:<T>(action:()=>Promise<T>)=>Promise<T|undefined>;
  busy:boolean;disabled:boolean;
};
type SettingsProps=MutationProps&{
  settings?:OfficeSettings;canResetDemo:boolean;onResetDemo:()=>Promise<void>;appearanceFallback:AppearancePreference;onAppearancePreview:(value:AppearancePreference|undefined)=>void;onAppearanceRemember:(value:AppearancePreference)=>void;onClose:()=>void;error?:string;
};
type StateDraft=StateInput&{version?:string};
const freshState=():StateDraft=>({id:crypto.randomUUID(),name:'',colour:'#5079A0',chatEligible:false,emailEligible:true,destination:'SOFA'});

export function SettingsDialog({settings,canResetDemo,onResetDemo,appearanceFallback,onAppearancePreview,onAppearanceRemember,onClose,error,mutate,busy,disabled}:SettingsProps) {
  const [tab,setTab]=useState<'states'|'team'|'appearance'|'demo'>('states');
  const [confirmReset,setConfirmReset]=useState(false);
  useEffect(()=>{if(!canResetDemo){setConfirmReset(false);if(tab==='demo')setTab('states');}},[canResetDemo,tab]);
  return <Modal title="Office settings" onClose={onClose} wide error={error}>
    <nav className="settings-tabs" aria-label="Settings sections">
      {(['states','team','appearance',...(canResetDemo?['demo' as const]:[])] as const).map(value=><button key={value} className={tab===value?'selected':''} aria-pressed={tab===value} onClick={()=>setTab(value)}>{value==='team'?'Team & timeouts':titleCase(value)}</button>)}
    </nav>
    <div className="settings-content">
      {tab==='demo'&&canResetDemo?<section className="settings-section">
        <h3>Reset demo office</h3>
        <p className="muted">Start fresh with a new guest workspace. Existing birbs, tickets and settings will no longer be accessible; old demo data is retained for the expiry and cleanup policy. The CEO office is not affected.</p>
        <p className="muted">You can reset once per public account (two office generations in total).</p>
        {disabled&&<p className="muted">Reconnect to reset your office.</p>}
        {confirmReset?<div className="delete-confirm" role="alert">
          <strong>Replace your current demo office?</strong>
          <p>This cannot be undone. Your previous conversation and office will not be accessible.</p>
          <div className="form-actions"><button onClick={()=>setConfirmReset(false)}>Cancel</button><button className="danger-button" disabled={disabled||busy} onClick={()=>void onResetDemo()}>Confirm reset</button></div>
        </div>:<div className="form-actions"><button className="danger-outline" disabled={disabled||busy} onClick={()=>setConfirmReset(true)}>Reset demo office</button></div>}
      </section>:tab==='appearance'?<AppearanceEditor appearance={settings?.appearance} fallback={appearanceFallback} disabled={disabled} busy={busy} mutate={mutate} onPreview={onAppearancePreview} onRemember={onAppearanceRemember}/>
      :!settings?<p className="muted">Connect to your office to load availability and routing settings.</p>
      :tab==='states'?<StateSettings states={settings.states} mutate={mutate} busy={busy} disabled={disabled}/>
      :<PolicyEditor value={settings.policies} states={settings.states} mutate={mutate} busy={busy} disabled={disabled}/>}
    </div>
  </Modal>;
}

function DestinationDialog({selected,onChoose,onClose}:{selected:string;onChoose?:(code:string)=>void;onClose:()=>void}) {
  const options=onChoose?destinations:destinations.filter(option=>option.code===selected);
  return <Modal title={onChoose?'Choose a destination':'Office destination'} onClose={onClose}>
    <div className="dialog-form">
      <p className="muted">When a birb changes to this state, the platform directs it to the selected location if space is available.</p>
      {options.length===0&&<p>Destination unavailable.</p>}
      <div className={onChoose?'destination-grid':'destination-info'}>
        {options.map(option=>onChoose?<button type="button" key={option.code} className={selected===option.code?'selected':''} aria-pressed={selected===option.code} onClick={()=>{onChoose(option.code);onClose();}}>
          <ArtSprite asset={option.asset} size={80}/><strong>{option.label}</strong><small>{option.description}</small>
        </button>:<div key={option.code} className="destination-detail"><ArtSprite asset={option.asset} size={104}/><div><h3>{option.label}</h3><p>{option.description}</p></div></div>)}
      </div>
    </div>
  </Modal>;
}
function DestinationButton({code,onClick,choosing=false}:{code:string;onClick:()=>void;choosing?:boolean}) {
  const info=destinationDetails(code);
  return <button className="destination-button" type="button" onClick={onClick} aria-label={`${choosing?'Choose':'View'} destination: ${info?.label||code}`}>
    {info&&<ArtSprite asset={info.asset} size={28}/>}<span>{info?.label||titleCase(code)}</span><span aria-hidden="true" className="info-icon">ⓘ</span>
  </button>;
}
function StateSettings({states,mutate,busy,disabled}:MutationProps&{states:StateDefinition[]}) {
  const [draft,setDraft]=useState<StateDraft>();
  const [destination,setDestination]=useState<{code:string;choosing:boolean}>();
  const [deleteTarget,setDeleteTarget]=useState<StateDefinition>();
  const list=orderedStates(states);
  async function save(e:FormEvent) {
    e.preventDefault();
    if(!draft||!normalizedStateName(draft.name))return;
    // Select only supported editable fields, never core metadata.
    const input:StateInput={id:draft.id,name:draft.name.trim(),colour:draft.colour,chatEligible:draft.chatEligible,emailEligible:draft.emailEligible,destination:draft.destination};
    const version=draft.version;
    const result=await mutate(()=>version?api.updateState({...input,version}):api.createState(input));
    if(result)setDraft(undefined);
  }
  async function remove() {
    if(!deleteTarget)return;
    const result=await mutate(()=>api.deleteState(deleteTarget));
    if(result)setDeleteTarget(undefined);
  }
  return <section className="settings-section">
    {draft?<form className="state-editor" onSubmit={save}>
      <div className="settings-heading"><h3>{draft.version?'Edit custom state':'New custom state'}</h3><button type="button" onClick={()=>setDraft(undefined)} disabled={busy}>Cancel</button></div>
      <label>State name<input required autoComplete="off" maxLength={40} value={draft.name} onChange={e=>setDraft({...draft,name:e.target.value})} placeholder="e.g. Sleeping"/><small>Start with a letter. Use letters, numbers, spaces, underscores or hyphens.</small></label>
      <label>Colour<div className="colour-input"><input type="color" value={safeColour(draft.colour)} onChange={e=>setDraft({...draft,colour:e.target.value})}/><span>{safeColour(draft.colour).toUpperCase()}</span></div></label>
      <fieldset><legend>Receive new tickets</legend><div className="channel-toggles">
        <label><input type="checkbox" checked={draft.chatEligible} onChange={e=>setDraft({...draft,chatEligible:e.target.checked})}/> 💬 Chat</label>
        <label><input type="checkbox" checked={draft.emailEligible} onChange={e=>setDraft({...draft,emailEligible:e.target.checked})}/> ✉ Email</label>
      </div><p className="muted">Checked channels are eligible when laptop and capacity rules allow.</p></fieldset>
      <div className="destination-field"><strong>Destination</strong><DestinationButton code={draft.destination} choosing onClick={()=>setDestination({code:draft.destination,choosing:true})}/><small>Where a birb goes while in this state.</small></div>
      <div className="form-actions"><button className="primary" disabled={busy||disabled||!normalizedStateName(draft.name)}>Save state</button></div>
    </form>:<>
      <div className="settings-heading"><div><h3>Availability states</h3><p className="muted">Core states are fixed. Create custom states for different activities.</p></div><button type="button" className="primary" disabled={busy||disabled} onClick={()=>{setDeleteTarget(undefined);setDraft(freshState());}}>+ Add custom state</button></div>
      {deleteTarget&&<div className="delete-confirm" role="alert"><div><strong>Delete {titleCase(deleteTarget.name)}?</strong><p>Birbs and timeout rules using this state fall back to Offline.</p></div><div className="form-actions"><button onClick={()=>setDeleteTarget(undefined)} disabled={busy}>Cancel</button><button className="danger-button" onClick={()=>void remove()} disabled={busy||disabled}>Delete state</button></div></div>}
      <div className="state-table" role="list" aria-label="Availability states">
        {list.map((state,index)=><div className="settings-state-row" role="listitem" key={state.id}>
          {!state.core&&(index===0||list[index-1].core)&&<div className="custom-row-heading">Custom states</div>}
          <div className="settings-state-main"><div><StateBadge state={state.name} definition={state}/><small className="state-type">{state.core?'Core · immutable':'Custom'}</small></div>
            <div className="channel-flags"><span className={state.chatEligible?'eligible':''} aria-label={`Chat ${state.chatEligible?'eligible':'not eligible'}`}>💬 Chat <strong>{state.chatEligible?'✓':'–'}</strong></span><span className={state.emailEligible?'eligible':''} aria-label={`Email ${state.emailEligible?'eligible':'not eligible'}`}>✉ Email <strong>{state.emailEligible?'✓':'–'}</strong></span></div>
            <DestinationButton code={state.destination} onClick={()=>setDestination({code:state.destination,choosing:false})}/>
            {!state.core&&<div className="state-row-actions"><button aria-label={`Edit ${titleCase(state.name)}`} disabled={busy||disabled} onClick={()=>{setDeleteTarget(undefined);setDraft({...state});}}>Edit</button><button className="danger-outline" aria-label={`Delete ${titleCase(state.name)}`} disabled={busy||disabled} onClick={()=>setDeleteTarget(state)}>Delete</button></div>}
          </div>
        </div>)}
      </div>
      {!list.some(state=>!state.core)&&<p className="muted">No custom states yet. Try Sleeping, Coffee Break or Playing.</p>}
      <p className="muted">Deleting a custom state uses Offline as its fallback.</p>
    </>}
    {destination&&<DestinationDialog selected={destination.code} onClose={()=>setDestination(undefined)} onChoose={destination.choosing?code=>setDraft(d=>d?{...d,destination:code}:d):undefined}/>}
  </section>;
}
function PolicyEditor({value,states,mutate,busy,disabled}:MutationProps&{value:PolicySettings;states:StateDefinition[]}) {
  const [draft,setDraft]=useState<PolicyDraft>(()=>policyDraft(value));
  const [dirty,setDirty]=useState(false);
  // Polling never overwrites in-progress edits; newer persisted versions refresh untouched forms.
  useEffect(()=>{
    if(!dirty&&BigInt(value.version)>BigInt(draft.version))setDraft(policyDraft(value));
  },[value.version,dirty,draft.version]);
  const update=<K extends keyof PolicyDraft>(key:K,newValue:PolicyDraft[K])=>{setDraft(previous=>({...previous,[key]:newValue}));setDirty(true);};
  const input=policyInput(draft);
  const choices=orderedStates(states);
  const offline=choices.find(state=>state.name==='OFFLINE');
  async function submit(e:FormEvent) {
    e.preventDefault();if(!input)return;
    const saved=await mutate(()=>api.updatePolicies(input));
    if(saved){setDraft(policyDraft(saved));setDirty(false);}
  }
  const numberField=(key:'chatLimit'|'emailLimit'|'idleSeconds'|'disconnectSeconds',label:string,max:number,timeout=false)=><label key={key}>{label}<input type="number" required inputMode="numeric" min={0} max={max} step={1} value={draft[key]} onChange={e=>update(key,e.target.value)}/>{timeout&&/^\d+$/.test(draft[key])&&Number(draft[key])<=86400&&<small>{formatTimeout(Number(draft[key]))}</small>}</label>;
  const stateField=(key:'idleStateId'|'disconnectStateId',label:string)=><label>{label}<select value={draft[key]||offline?.id||''} onChange={e=>update(key,e.target.value)}>
    {!offline&&<option value="">Offline (fallback)</option>}
    {choices.map(state=><option key={state.id} value={state.id}>{titleCase(state.name)}{state.name==='OFFLINE'?' (fallback)':''}</option>)}
  </select></label>;
  return <form className="settings-section policy-form" onSubmit={submit}>
    <div><h3>Team capacity</h3><p className="muted">Maximum concurrent tickets per birb, by channel. New tickets wait when capacity is full.</p></div>
    <div className="settings-grid">{numberField('chatLimit','💬 Chat ticket limit',20)}{numberField('emailLimit','✉ Email ticket limit',20)}</div>
    <p className="muted">A lower limit cannot be below existing assigned or offered tickets. With no active slots, set 0 to stop new assignments for that channel.</p>
    <div className="settings-divider"/>
    <div><h3>Timeout rules</h3><p className="muted">A timeout changes a birb's availability to the selected state.</p></div>
    <div className="timeout-card"><h4>Laptop disconnected</h4><p>Close the laptop to start this timer. Open it to cancel.</p><div className="settings-grid">{numberField('disconnectSeconds','Disconnect timeout (seconds)',86400,true)}{stateField('disconnectStateId','Change state to')}</div></div>
    <div className="timeout-card"><h4>Idle at the office</h4><p>Walk away from the desk to start this timer. Return to cancel.</p><div className="settings-grid">{numberField('idleSeconds','Idle timeout (seconds)',86400,true)}{stateField('idleStateId','Change state to')}</div></div>
    <p className="muted">0 seconds disables the rule. Returning or reopening does not restore a previous availability after a timeout.</p>
    <div className="settings-divider"/>
    <div><h3>Routing and chat</h3><p>Round robin</p><p className="muted">More routing modes are planned, not enabled in this build.</p></div>
    <label className="policy-checkbox"><input type="checkbox" checked={draft.convertEnabled} onChange={e=>{
      const enabled=e.target.checked;
      setDraft(previous=>({...previous,convertEnabled:enabled,endChatMode:enabled?previous.endChatMode:'CLOSE'}));
      setDirty(true);
    }}/> Allow chat-to-email conversion</label>
    <label>When a customer ends chat<select value={draft.endChatMode} onChange={e=>update('endChatMode',e.target.value==='CONVERT'?'CONVERT':'CLOSE')}>
      <option value="CLOSE">Close ticket</option>
      <option value="CONVERT" disabled={!draft.convertEnabled}>Convert to email</option>
    </select><small>Minimising the chat window does not end the conversation.</small></label>
    {dirty&&value.version!==draft.version&&<p className="dialog-error" role="alert">Settings changed since you started editing. Reload the latest values before saving.</p>}
    <div className="form-actions"><button type="button" onClick={()=>{setDraft(policyDraft(value));setDirty(false);}} disabled={busy}>Reload values</button><button className="primary" disabled={busy||disabled||!dirty||!input||value.version!==draft.version}>Save team settings</button></div>
  </form>;
}
