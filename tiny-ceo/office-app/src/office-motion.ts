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
