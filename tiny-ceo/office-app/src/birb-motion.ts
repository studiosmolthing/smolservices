import type {Birb,StateDefinition} from './api';
export type MotionKey='right'|'left'|'front'|'idle'|'rest'|'meh'|'scritch'|'work'|'eat'|'seed'|'water'|'melt'|'sleep'|'wiggle'|'wiggleBack'|'wiggleSide'|'hop'|'ticket'|'stretch';
export type BirbAtlas = {
  species:string;colour:string;atlas:string;width:number;height:number;sha256:string;
  frames:Record<string,number>;motions:Record<MotionKey,[number,number][]>;
};
export type BirbMotionManifest={version:number;frameWidth:number;frameHeight:number;columns:number;birds:Record<string,BirbAtlas>};
let manifestRequest:Promise<BirbMotionManifest>|undefined;
export const birbArtUrl='/art/birbs/';
export const atlasUrl=(bird:BirbAtlas)=>birbArtUrl+bird.atlas+'?v='+bird.sha256.slice(0,12);
export function loadBirbManifest(){
  manifestRequest??=fetch(birbArtUrl+'manifest.json?v=12').then(async r=>{
    if(!r.ok)throw Error('Birb motion manifest unavailable');
    return await r.json() as BirbMotionManifest;
  }).catch(e=>{manifestRequest=undefined;throw e;});
  return manifestRequest;
}
export function approvedBird(manifest:BirbMotionManifest|undefined,species:string,colour:string){
  if(!manifest)return;
  return Object.entries(manifest.birds).find(([,bird])=>bird.species===species.toLowerCase()&&bird.colour===colour.toLowerCase());
}
export function motionDuration(atlas:BirbAtlas,key:MotionKey){return atlas.motions[key].reduce((sum,frame)=>sum+frame[1],0);}
export function motionPose(atlas:BirbAtlas,key:MotionKey,time:number,reduced=false){
  const timeline=atlas.motions[key];let elapsed=Math.max(0,time)%motionDuration(atlas,key);
  if(reduced)return timeline[0][0];
  for(const [pose,ms] of timeline){if(elapsed<ms)return pose;elapsed-=ms;}
  return timeline[0][0];
}
export type AttentionAnimation={seen:Set<string>;pending:boolean;started?:number};
/** New distinct ticket/message identities queue until the texture is ready and movement has finished. */
export function advanceAttention(previous:AttentionAnimation,keys:Set<string>,time:number,canStart:boolean,duration:number):AttentionAnimation{
  if(keys.size===0)return {seen:keys,pending:false};
  let pending=previous.pending||[...keys].some(key=>!previous.seen.has(key)),started=previous.started;
  if(!canStart&&started!==undefined){pending=true;started=undefined;}
  if(canStart&&pending){started=time;pending=false;}
  if(started!==undefined&&time-started>=duration)started=undefined;
  return {seen:keys,pending,started};
}
export function walkMotion(dx:number,dy:number):MotionKey|undefined {
  if(Math.abs(dx)+Math.abs(dy)<.01)return undefined;
  if(Math.abs(dy)>Math.abs(dx))return 'front';
  return dx<0?'left':'right';
}
/** Only presentation; the server remains authoritative over availability and location. */
export function stateMotion(birb:Pick<Birb,'state'|'atDesk'|'connected'>,definition?:Pick<StateDefinition,'destination'>):MotionKey {
  if(birb.atDesk)return birb.connected&&birb.state.toUpperCase()==='ONLINE'?'work':'idle';
  if(!birb.connected)return 'rest';
  switch(definition?.destination){
    case 'COFFEE': return 'water';
    case 'SOFA': return 'sleep';
    case 'FOOSBALL': case 'TABLE_TENNIS': return 'wiggleSide';
    case 'MUAY_THAI': return 'eat';
    default:return birb.state.toUpperCase()==='OFFLINE'?'rest':'idle';
  }
}
export const playfulMotions:{key:MotionKey;label:string}[]=[
  {key:'rest',label:'One-foot sleep'},{key:'meh',label:'Meh'},{key:'scritch',label:'Ask for scratch'},
  {key:'eat',label:'Fierce peck'},{key:'seed',label:'Eat seed'},{key:'water',label:'Drink water'},
  {key:'melt',label:'Melt'},{key:'sleep',label:'Sleep'},{key:'wiggle',label:'Wiggle front'},
  {key:'wiggleBack',label:'Wiggle back'},{key:'wiggleSide',label:'Wiggle side'},{key:'hop',label:'Happy hop'},
  {key:'stretch',label:'Stretch wings'}
];
/** Match the approved scratch preview’s clean bow: remove detached seed/marks, keep body. */
export function cleanBowFrame(source:CanvasImageSource,slot:number,columns:number){
  const canvas=document.createElement('canvas');canvas.width=256;canvas.height=192;
  const c=canvas.getContext('2d',{willReadFrequently:true})!;
  c.imageSmoothingEnabled=false;c.drawImage(source,(slot%columns)*128,Math.floor(slot/columns)*96,128,96,0,0,256,192);
  const img=c.getImageData(0,0,256,192),d=img.data,seen=new Uint8Array(256*192);let biggest:number[]=[];
  for(let k=0;k<seen.length;k++){
    if(seen[k]||d[k*4+3]<80)continue;
    const q=[k];seen[k]=1;
    for(let i=0;i<q.length;i++){
      const j=q[i],x=j%256,y=Math.floor(j/256);
      for(const z of [x>0?j-1:-1,x<255?j+1:-1,y>0?j-256:-1,y<191?j+256:-1]){
        if(z>=0&&!seen[z]&&d[z*4+3]>=80){seen[z]=1;q.push(z);}
      }
    }
    if(q.length>biggest.length)biggest=q;
  }
  const keep=new Uint8Array(seen.length);for(const n of biggest)keep[n]=1;
  for(let k=0;k<keep.length;k++)if(!keep[k]||Math.floor(k/256)>=153)d[k*4+3]=0;
  c.clearRect(0,0,256,192);c.putImageData(img,0,30);return canvas;
}
