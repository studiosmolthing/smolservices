import {useState,type FormEvent} from 'react';
import {api,type Birb} from './api';
import {Modal} from './Dialogs';
import {Sprite} from './Sprite';
import {titleCase,varieties} from './model';
type Props={
  birb:Birb;onClose:()=>void;mutate:<T>(action:()=>Promise<T>)=>Promise<T|undefined>;
  busy:boolean;disabled:boolean;error?:string;
};
const varietyIndex=(birb:Birb)=>Math.max(0,varieties.findIndex(v=>v.species===birb.species&&v.colour===birb.colour));
export function BirbProfileDialog({birb,onClose,mutate,busy,disabled,error}:Props) {
  const [name,setName]=useState(birb.name);
  const [index,setIndex]=useState(()=>varietyIndex(birb));
  const [version,setVersion]=useState(birb.version);
  const [confirmRemove,setConfirmRemove]=useState(false);
  const variety=varieties[index];
  const changed=name.trim()!==birb.name||variety.species!==birb.species||variety.colour!==birb.colour;
  const stale=version!==birb.version;
  function reload(){setName(birb.name);setIndex(varietyIndex(birb));setVersion(birb.version);}
  async function save(event:FormEvent) {
    event.preventDefault();if(!changed||stale||!name.trim())return;
    const result=await mutate(()=>api.editBirb({...birb,version},name.trim(),variety.species,variety.colour));
    if(result)onClose();
  }
  async function remove() {
    const result=await mutate(()=>api.removeBirb(birb));
    if(result)onClose();
  }
  return <Modal title={`Manage ${birb.name}`} onClose={onClose} error={error}>
    {confirmRemove?<section className="dialog-form">
      <div className="recruit-preview"><Sprite species={birb.species} colour={birb.colour} size={92}/><div><h2>Remove {birb.name}?</h2><p>This frees their work spot.</p></div></div>
      <div className="delete-confirm">
        <p>Active tickets will be released for another eligible birb. Inactive chats wait until the customer resumes. Existing ticket and message history is kept.</p>
        <strong>This cannot be undone.</strong>
      </div>
      <div className="form-actions"><button disabled={busy} onClick={()=>setConfirmRemove(false)}>Cancel</button><button className="danger-button" disabled={busy||disabled} onClick={()=>void remove()}>Yes, remove {birb.name}</button></div>
    </section>:<form className="dialog-form" onSubmit={save}>
      <div className="recruit-preview"><Sprite species={variety.species} colour={variety.colour} size={104}/><div><span className="eyebrow">Birb profile</span><h2>{name||birb.name}</h2><p>{titleCase(variety.species)} · {variety.label}</p></div></div>
      <label>Name<input required maxLength={40} value={name} onChange={e=>setName(e.target.value)}/></label>
      <div className="variety-grid">{varieties.map((v,i)=><button key={i} type="button" className={i===index?'selected':''} aria-label={`${v.species} ${v.label}`} aria-pressed={i===index} onClick={()=>setIndex(i)}><Sprite species={v.species} colour={v.colour} size={40}/><small>{v.label}</small></button>)}</div>
      <p className="muted">Editing appearance does not change availability or assigned work.</p>
      {stale&&<p className="dialog-error" role="alert">This birb changed since you opened the profile. Reload its latest values before saving.</p>}
      <div className="form-actions"><button className="danger-outline" type="button" disabled={busy||disabled} onClick={()=>setConfirmRemove(true)}>Remove birb</button>{stale&&<button type="button" disabled={busy} onClick={reload}>Reload profile</button>}<button className="primary" disabled={busy||disabled||stale||!changed||!name.trim()}>Save profile</button></div>
    </form>}
  </Modal>;
}
