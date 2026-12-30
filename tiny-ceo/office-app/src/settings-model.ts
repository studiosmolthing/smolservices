import type {PolicySettings,StateDefinition,EndChatMode} from './api';

const CORE_RANK=['ONLINE','AWAY','OFFLINE'];
/** Keep the three immutable core states first; retain the backend's custom-state order. */
export function orderedStates(states:StateDefinition[]):StateDefinition[] {
  return [...states].sort((a,b)=>{
    const rank=(s:StateDefinition)=>s.core ? Math.max(0,CORE_RANK.indexOf(s.name.toUpperCase())) : CORE_RANK.length;
    return rank(a)-rank(b);
  });
}
export function normalizedStateName(input:string):string|undefined {
  const name=input.trim().toUpperCase().replace(/[ _-]+/g,'_');
  return /^[A-Z][A-Z0-9_]{0,39}$/.test(name)?name:undefined;
}
export const safeColour = (value:string) => /^#[0-9a-f]{6}$/i.test(value) ? value : '#526F87';
export function foregroundFor(colour:string) {
  const hex=safeColour(colour);
  const srgb=[1,3,5].map(i=>parseInt(hex.slice(i,i+2),16)/255).map(c=>c<=.04045?c/12.92:((c+.055)/1.055)**2.4);
  // Choose the higher contrast foreground, assuming a solid sRGB swatch.
  const luminance=.2126*srgb[0]+.7152*srgb[1]+.0722*srgb[2];
  return luminance>.179 ? '#000000' : '#FFFFFF';
}
export const destinations = [
  {code:'DESK',label:'Desk',asset:'seated_desk',description:'Assigned workstation, seated or standing.'},
  {code:'COFFEE',label:'Coffee bar',asset:'coffee_machine',description:'A little coffee break next to the cafe.'},
  {code:'SOFA',label:'Sofa',asset:'sofa_blue',description:'Rest and recharge in the lounge.'},
  {code:'FOOSBALL',label:'Foosball',asset:'foosball',description:'A game with other birbs at the foosball table.'},
  {code:'MUAY_THAI',label:'Muay Thai',asset:'boxing_bag',description:'Practice with the boxing bag in the gym.'},
  {code:'TABLE_TENNIS',label:'Table tennis',asset:'table_tennis',description:'A quick match at the ping-pong table.'}
] as const;
export function destinationDetails(code:string) {
  return destinations.find(option=>option.code===code);
}

export type PolicyDraft = {
  chatLimit:string;emailLimit:string;idleSeconds:string;disconnectSeconds:string;
  idleStateId:string;disconnectStateId:string;convertEnabled:boolean;endChatMode:EndChatMode;version:string;
};
export function policyDraft(value:PolicySettings):PolicyDraft {
  return {...value,chatLimit:String(value.chatLimit),emailLimit:String(value.emailLimit),
    idleSeconds:String(value.idleSeconds),disconnectSeconds:String(value.disconnectSeconds)};
}
export function policyInput(draft:PolicyDraft):PolicySettings|undefined {
  const values=[draft.chatLimit,draft.emailLimit,draft.idleSeconds,draft.disconnectSeconds];
  if(values.some(v=>!/^\d+$/.test(v)))return;
  const [chatLimit,emailLimit,idleSeconds,disconnectSeconds]=values.map(Number);
  if(chatLimit>20||emailLimit>20||idleSeconds>86400||disconnectSeconds>86400)return;
  if(!['CLOSE','CONVERT'].includes(draft.endChatMode)||(!draft.convertEnabled&&draft.endChatMode==='CONVERT'))return;
  return {...draft,chatLimit,emailLimit,idleSeconds,disconnectSeconds};
}
export function formatTimeout(seconds:number):string {
  if(seconds===0)return 'Disabled';
  const parts=[Math.floor(seconds/3600),Math.floor(seconds%3600/60),seconds%60];
  return parts.map((n,i)=>n>0?`${n} ${['h','min','s'][i]}`:'').filter(Boolean).join(' ');
}

/** Server deadlines are optional; only show a countdown when a real deadline exists. */
export function timeoutCountdown(deadline?:string,now=Date.now()):string|undefined {
  if(!deadline)return;
  const milliseconds=Date.parse(deadline)-now;
  if(!Number.isFinite(milliseconds))return;
  if(milliseconds<=0)return 'Timeout due';
  return `Rule in ${formatTimeout(Math.ceil(milliseconds/1000))}`;
}
