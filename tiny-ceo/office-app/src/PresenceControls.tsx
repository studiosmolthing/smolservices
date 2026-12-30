import {api,type Birb} from './api';
import {presenceLabels} from './model';
type Mutate = <T>(action:()=>Promise<T>)=>Promise<T|undefined>;

export function PresenceControls({birb,mutate,busy,disabled}:{birb:Birb;mutate:Mutate;busy:boolean;disabled:boolean}) {
  const {laptop,location}=presenceLabels(birb);
  const laptopAction=birb.connected?'Close laptop':'Open laptop';
  const locationAction=birb.atDesk?'Walk away':'Return to desk';
  return <div className="presence-controls" role="group" aria-label={`${birb.name} virtual presence`}>
    <div className="presence-item">
      <small className={birb.connected?'':'presence-warning'}>{laptop}</small>
      <button type="button" disabled={busy||disabled} aria-label={`${laptopAction} for ${birb.name}`}
        onClick={()=>void mutate(()=>api.setLaptopConnection(birb,!birb.connected))}>
        <span aria-hidden="true">▣</span> {laptopAction}
      </button>
    </div>
    <div className="presence-item">
      <small className={birb.atDesk?'':'presence-warning'}>{location}</small>
      <button type="button" disabled={busy||disabled} aria-label={`${locationAction} for ${birb.name}`}
        onClick={()=>void mutate(()=>api.setAtDesk(birb,!birb.atDesk))}>
        <span aria-hidden="true">⌂</span> {locationAction}
      </button>
    </div>
  </div>;
}
