import {useEffect,useState,type FormEvent} from 'react';
import {api,type AppearanceSettings} from './api';
import {ACCENTS,appearanceRequest,fromAppearance,isAccent,normalizeAccent,type AppearancePreference,type Theme} from './appearance-model';
import {titleCase} from './model';

type Props={
  appearance?:AppearanceSettings;fallback:AppearancePreference;disabled:boolean;busy:boolean;
  mutate:<T>(action:()=>Promise<T>)=>Promise<T|undefined>;
  onPreview:(value:AppearancePreference|undefined)=>void;onRemember:(value:AppearancePreference)=>void;
};
export function AppearanceEditor({appearance,fallback,disabled,busy,mutate,onPreview,onRemember}:Props){
  const writable=!disabled&&Boolean(appearance);
  const source=writable&&appearance?fromAppearance(appearance):fallback;
  const [draft,setDraft]=useState<AppearancePreference>(source);
  const [version,setVersion]=useState(writable?appearance?.version:undefined);
  const [dirty,setDirty]=useState(false),[notice,setNotice]=useState('');
  useEffect(()=>{
    if(!dirty){
      setDraft(current=>current.theme===source.theme&&current.accentColor===source.accentColor?current:source);
      setVersion(writable?appearance?.version:undefined);
    }
  },[dirty,writable,appearance?.version,source.theme,source.accentColor]);
  // Unsaved preview must disappear when switching tabs or closing the modal.
  useEffect(()=>()=>onPreview(undefined),[onPreview]);
  const stale=writable&&version!==appearance?.version;
  const valid=isAccent(draft.accentColor);
  function change(next:AppearancePreference){
    setDraft(next);setDirty(true);setNotice('');
    if(isAccent(next.accentColor))onPreview({...next,accentColor:normalizeAccent(next.accentColor)});
  }
  function reload(){
    setDraft(source);setVersion(writable?appearance?.version:undefined);setDirty(false);setNotice('');onPreview(undefined);
  }
  async function apply(e:FormEvent){
    e.preventDefault();if(!dirty||!valid||busy||stale)return;
    const preference={...draft,accentColor:normalizeAccent(draft.accentColor)};
    if(writable){
      if(!version||!appearance)return;
      // Capture the editor's reviewed version; do not silently overwrite newer server settings.
      const saved=await mutate(()=>api.updateAppearance(appearanceRequest(preference,version)));
      if(!saved)return; // Preview remains explicitly unsaved; mutation error is displayed by the modal.
      const next=fromAppearance(saved);
      onRemember(next);setDraft(next);setVersion(saved.version);setDirty(false);setNotice('Appearance saved to your office.');
    }else{
      onRemember(preference);setDraft(preference);setDirty(false);setNotice('Appearance applied on this device only.');
    }
    onPreview(undefined);
  }
  return <form className="settings-section appearance-editor" onSubmit={apply}>
    <h3>Appearance</h3>
    <p className="muted">{writable?'Choose how your office looks. Apply to save the theme and accent to your office.':'Office settings cannot be edited right now. Choose a device-only theme; the office preference takes precedence once connected.'}</p>
    <div className="theme-options">{(['bright','light','dark'] as Theme[]).map(theme=><button type="button" key={theme} className={`theme-chip ${theme} ${draft.theme===theme?'selected':''}`} aria-pressed={draft.theme===theme} disabled={busy} onClick={()=>change({...draft,theme})}>{titleCase(theme)}</button>)}</div>
    <h3>Accent colour</h3>
    <div className="accent-options">{ACCENTS.map(accent=><button type="button" key={accent.color} className={normalizeAccent(draft.accentColor)===accent.color&&valid?'selected':''} aria-pressed={valid&&normalizeAccent(draft.accentColor)===accent.color} disabled={busy} onClick={()=>change({...draft,accentColor:accent.color})}>
      <span className="accent-swatch" style={{backgroundColor:accent.color}} aria-hidden="true"/><span>{accent.label}</span>
    </button>)}</div>
    <div className="appearance-custom"><label>Custom accent<input type="color" disabled={busy} aria-label="Choose custom accent colour" value={normalizeAccent(draft.accentColor)} onChange={e=>change({...draft,accentColor:e.target.value})}/></label>
      <label>Accent hex code<input disabled={busy} value={draft.accentColor} maxLength={7} placeholder="#526F87" inputMode="text" autoComplete="off" spellCheck={false} onChange={e=>change({...draft,accentColor:e.target.value})} aria-invalid={!valid}/></label></div>
    {!valid&&<p className="dialog-error" role="alert">Enter a 6-digit hexadecimal colour, such as #526F87.</p>}
    <div className="appearance-sample"><div><h4>Accent preview</h4><p className="muted">Button text automatically adjusts for contrast. Birb status colours stay the same.</p></div><span>Primary action</span></div>
    {dirty&&<p className="muted" aria-live="polite">Preview only · not saved yet.</p>}
    {stale&&dirty&&<p className="dialog-error" role="alert">Office appearance changed while you were editing. Reload its latest values before applying again.</p>}
    {notice&&!dirty&&<p className="appearance-notice" aria-live="polite">{notice}</p>}
    <div className="form-actions"><button type="button" disabled={busy||!dirty} onClick={reload}>{stale?'Reload office appearance':'Reset preview'}</button><button className="primary" disabled={busy||!dirty||!valid||stale}>{writable?'Apply appearance':'Use on this device'}</button></div>
  </form>;
}
