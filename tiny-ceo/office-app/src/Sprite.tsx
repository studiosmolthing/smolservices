import { useEffect, useState } from 'react';
import { legacySpriteKey } from './model';
import {approvedBird,loadBirbManifest,birbArtUrl,type BirbMotionManifest} from './birb-motion';
type Frame = {x:number;y:number;w:number;h:number;atlas:number};
let pending: Promise<Record<string,Frame>> | undefined;
function loadFrames() {
  pending ??= Promise.all([0,1,2,3].map(async atlas => {
    const response=await fetch(`/art/sprites-${atlas}.json`);
    if(!response.ok) throw Error('Sprite metadata unavailable');
    const data=await response.json();
    return Object.fromEntries(Object.entries(data.frames).map(([key,value])=>[key,{...(value as {frame:Frame}).frame,atlas}]));
  })).then(groups=>Object.assign({},...groups)).catch(error=>{pending=undefined;throw error;});
  return pending;
}
export function Sprite({species,colour,size=48}:{species:string;colour:string;size?:number}) {
  const [manifest,setManifest]=useState<BirbMotionManifest>();
  const [failed,setFailed]=useState('');
  useEffect(()=>{let active=true;loadBirbManifest().then(m=>{if(active)setManifest(m);}).catch(()=>{});return()=>{active=false;};},[]);
  const approved=approvedBird(manifest,species,colour);
  if(!approved||!manifest||failed===approved[1].atlas)return <ArtSprite asset={legacySpriteKey(species,colour)} size={size} fallback="🐤"/>;
  const [name,bird]=approved,slot=Object.keys(manifest.birds).indexOf(name),scale=size/manifest.frameHeight;
  // Fit the fixed transparent cell to the portrait; no frame deformation.
  const w=manifest.frameWidth*scale;
  return <span aria-hidden="true" className="sprite" style={{width:size,height:size,overflow:'hidden',position:'relative'}}>
    <span style={{display:'block',position:'absolute',left:(size-w)/2,top:0,width:w,height:size,overflow:'hidden'}}>
      <img alt="" onError={()=>setFailed(bird.atlas)} src={birbArtUrl+'portraits.webp?v=12'} style={{position:'absolute',width:Object.keys(manifest.birds).length*manifest.frameWidth*scale,height:size,maxWidth:'none',left:-slot*manifest.frameWidth*scale,top:0,imageRendering:'pixelated'}}/>
    </span>
  </span>;
}
export function ArtSprite({asset:key,size=48,fallback='▧'}:{asset:string;size?:number;fallback?:string}) {
  const [frame,setFrame]=useState<Frame>();
  useEffect(()=>{
    let active=true;
    loadFrames().then(frames=>{if(active)setFrame(frames[key]);}).catch(()=>{});
    return ()=>{active=false;};
  },[key]);
  if(!frame) return <span aria-hidden="true" className="sprite-placeholder" style={{width:size,height:size}}>{fallback}</span>;
  const scale=size/Math.max(frame.w,frame.h);
  return <span aria-hidden="true" className="sprite" style={{
    width:size,height:size,
    backgroundImage:`url(/art/sprites-${frame.atlas}.webp)`,
    backgroundSize:`${648*scale}px ${324*scale}px`,
    // The gradient-free atlas crop is centered in a fixed frame container.
    backgroundPosition:`-${frame.x*scale}px -${frame.y*scale}px`,
    clipPath:`inset(0 ${Math.max(0,size-frame.w*scale)}px ${Math.max(0,size-frame.h*scale)}px 0)`
  }}/>;
}
