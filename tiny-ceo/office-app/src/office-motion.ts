import type {Tile} from './model';
export const TILE=32;
export const scenePixel=(tile:Tile)=>({x:(tile.x+.5)*TILE,y:(tile.y+.5)*TILE});
export type Rect=Tile&{w:number;h:number};
export type Destination={objectId:string;arrivalSlots:{tile:Tile}[]};
const same=(a:Tile,b:Tile)=>a.x===b.x&&a.y===b.y;
export function workstationOccupant<T extends Tile&{id:string;atDesk:boolean}>(objectId:string,destinations:Destination[],birbs:T[]):T|undefined {
  const desk=objectId.replace(/-(monitor|laptop|chair|divider)$/,'');
  const slots=destinations.find(d=>d.objectId===desk)?.arrivalSlots??[];
  return birbs.find(birb=>birb.atDesk&&slots.some(slot=>same(slot.tile,birb)));
}
/** Time-based easing keeps cosmetic effects independent from frame rate. */
export function dampedSway(elapsed:number,duration:number,maxAngle=17):number {
  if(elapsed<0||elapsed>=duration)return 0;
  const progress=elapsed/duration;
  return Math.sin(progress*4*Math.PI)*maxAngle*(1-progress)**2;
}
export function bounceOffset(progress:number,maxHeight:number) {
  const t=Math.max(0,Math.min(1,progress));
  return -Math.sin(t*Math.PI)*maxHeight;
}

export const displayBirbSize=88;
export const shortMapLabel=(value:string,max=10)=>{
  const chars=Array.from(value.trim());
  return chars.length>max?chars.slice(0,max-1).join('')+'…':chars.join('');
};
const overlaps=(a:Rect,b:Rect)=>a.x<b.x+b.w+3&&a.x+a.w+3>b.x&&a.y<b.y+b.h+3&&a.y+a.h+3>b.y;
/** Place a native text badge around its birb without covering other birbs, tags or alerts. */
export function placeMapLabel(birb:Rect,label:{w:number;h:number},bounds:{w:number;h:number},reserved:Rect[]):Rect|undefined {
  if(label.w>bounds.w||label.h>bounds.h)return undefined;
  const cx=birb.x+birb.w/2,cy=birb.y+birb.h/2,gap=6;
  const candidates=[
    [cx-label.w/2,birb.y+birb.h+gap],
    [cx-label.w/2,birb.y-label.h-gap],
    [birb.x+birb.w+gap,cy-label.h/2],
    [birb.x-label.w-gap,cy-label.h/2],
    [cx-label.w/2,birb.y+birb.h+label.h+gap*2],
    [cx-label.w/2,birb.y-label.h*2-gap*2],
  ];
  for(const [x,y] of candidates){
    const candidate={x:Math.max(0,Math.min(bounds.w-label.w,x)),y:Math.max(0,Math.min(bounds.h-label.h,y)),...label};
    if(!reserved.some(box=>overlaps(candidate,box)))return candidate;
  }
  return undefined;
}
