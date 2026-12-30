import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import {api,type Birb,type StateDefinition} from './api';
import {titleCase,varieties} from './model';
import {orderedStates,safeColour} from './settings-model';
import {Sprite} from './Sprite';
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
