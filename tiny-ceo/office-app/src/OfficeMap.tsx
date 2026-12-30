import { useEffect, useRef } from 'react';
import Phaser from 'phaser';
import type { Birb, StateDefinition } from './api';
import {foregroundFor,safeColour} from './settings-model';
import { findPath, spriteKey, mapAvailabilityLabel, type RoomBlueprint, type Tile } from './model';

const TILE = 32;
const WIDTH = 40 * TILE, HEIGHT = 30 * TILE;
const pixel = (tile: Tile) => ({ x: tile.x*TILE + TILE/2, y: tile.y*TILE + TILE/2 });
type Visual = {
  group: Phaser.GameObjects.Container; sprite: Phaser.GameObjects.Image;
  status: Phaser.GameObjects.Text; name: Phaser.GameObjects.Text;
  marker: Phaser.GameObjects.Text; destination: Tile; walk?: Phaser.Tweens.TweenChain;
};
type Props = {
  room: string; birbs: Birb[]; availableStates:StateDefinition[]; alertIds: Set<string>; dark: boolean;
  onBirb: (id:string) => void; onRecruit: () => void;
};
const statusColors: Record<string, string> = {ONLINE:'#B9F7BB', AWAY:'#FFE397', OFFLINE:'#E3E8ED'};
class OfficeScene extends Phaser.Scene {
  private blueprint!: RoomBlueprint;
  private visuals = new Map<string, Visual>();
  private atlasFrames = new Map<string,string>();
  private ready = false;
  constructor(private readonly options: () => Props) { super('office'); }
  preload() {
    for(let i=0; i<4; i++) this.load.atlas(`sprites-${i}`, `/art/sprites-${i}.webp`, `/art/sprites-${i}.json`);
    this.load.json('room', `/art/${this.options().room}.room.json`);
  }
  create() {
    this.blueprint = this.cache.json.get('room') as RoomBlueprint;
    for(let i=0; i<4; i++) {
      const atlas = `sprites-${i}`;
      this.textures.get(atlas).getFrameNames().forEach(frame => this.atlasFrames.set(frame,atlas));
    }
    const ground = this.add.graphics();
    ground.fillStyle(0xc4c9d4,1).fillRect(0,0,WIDTH,HEIGHT);
    ground.lineStyle(1,0xa5adbf,.8);
    for(let x=0;x<=WIDTH;x+=TILE) ground.lineBetween(x,0,x,HEIGHT);
    for(let y=0;y<=HEIGHT;y+=TILE) ground.lineBetween(0,y,WIDTH,y);
    ground.setDepth(-2);
    const layers: Record<string, number> = {architecture:1, ground_decor:2, furniture:3, seat:4, overlay:5};
    const walls = this.add.graphics().setDepth(1);
    for(const object of this.blueprint.objects) {
      const {x,y,w,h} = object.rect;
      const atlas=this.atlasFrames.get(object.asset);
      if(!atlas) continue;
      // Wall strips follow the blueprint. Furniture uses anchored, transparent artwork.
      if(object.asset==='wall') {
        walls.fillStyle(0x30455d).fillRect(x*TILE,y*TILE,w*TILE,h*TILE);
        walls.lineStyle(4,0x7388a2).strokeRect(x*TILE+2,y*TILE+2,w*TILE-4,h*TILE-4);
        continue;
      }
      const baseX=(x+w/2)*TILE, baseY=(y+h)*TILE;
      const art=this.add.image(baseX,baseY,atlas,object.asset).setOrigin(.5,1);
      const ratio=Math.min(w*TILE/art.width, Math.max(h*TILE, w*TILE*.84)/art.height);
      art.setScale(ratio).setDepth(layers[object.layer] ?? 3);
      if(object.interaction?.onClick) {
        art.setInteractive({useHandCursor:true});
        art.on('pointerdown',()=>{
          if(object.asset==='recruit_capsule') this.options().onRecruit();
          if(!this.tweens.isTweening(art)) this.tweens.add({targets:art,angle:object.asset==='boxing_bag'?10:3,duration:170,yoyo:true,repeat:2,ease:'Sine.easeInOut'});
        });
      }
    }
    this.ready = true;
  }
  update() {
    if(!this.ready) return;
    const props=this.options();
    this.cameras.main.setBackgroundColor(props.dark ? '#172a38' : '#c4c9d4');
    const visible=props.birbs.filter(b=>roomKey(b.room)===props.room);
    const ids=new Set(visible.map(b=>b.id));
    for(const [id,visual] of this.visuals) {
      if(!ids.has(id)) { visual.walk?.stop(); visual.group.destroy(true); this.visuals.delete(id); }
    }
    for(const birb of visible) this.syncBirb(birb,props.alertIds.has(birb.id));
  }
  private syncBirb(birb:Birb, hasAlert:boolean) {
    const key=spriteKey(birb.species,birb.colour);
    const state=birb.state.toUpperCase();
    const end:Tile={x:Math.max(0,Math.min(39,birb.x)),y:Math.max(0,Math.min(29,birb.y))};
    let visual=this.visuals.get(birb.id);
    if(!visual) {
      const entry='tile' in this.blueprint.entrance ? this.blueprint.entrance.tile : this.blueprint.entrance;
      const position=pixel(entry);
      const sprite=this.add.image(0,0,this.atlasFrames.get(key)!,key).setOrigin(.5,.7);
      sprite.setScale(Math.min(1,52/Math.max(sprite.width,sprite.height)));
      const name=this.add.text(0,-45,birb.name,{fontFamily:'system-ui',fontSize:'17px',color:'#fff',fontStyle:'bold',backgroundColor:'#30455d',padding:{x:5,y:3}}).setOrigin(.5);
      const status=this.add.text(0,-23,'',{fontFamily:'system-ui',fontSize:'13px',color:'#fff',backgroundColor:'#30455d',padding:{x:4,y:2}}).setOrigin(.5);
      const marker=this.add.text(27,-45,'!',{fontFamily:'system-ui',fontSize:'23px',color:'#fff',fontStyle:'bold',backgroundColor:'#B86F11',padding:{x:5,y:0}}).setOrigin(.5);
      const group=this.add.container(position.x,position.y,[sprite,name,status,marker]).setSize(58,72).setDepth(10);
      sprite.setInteractive({useHandCursor:true}).on('pointerdown',()=>this.options().onBirb(birb.id));
      name.setInteractive({useHandCursor:true}).on('pointerdown',()=>this.options().onBirb(birb.id));
      visual={group,sprite,name,status,marker,destination:entry};this.visuals.set(birb.id,visual);
    }
    if(visual.sprite.frame.name!==key){
      visual.sprite.setTexture(this.atlasFrames.get(key)!,key);
      visual.sprite.setScale(Math.min(1,52/Math.max(visual.sprite.width,visual.sprite.height)));
    }
    visual.name.setText(birb.name);
    const definition=this.options().availableStates.find(s=>s.name===birb.state);
    const customColour=definition&&!definition.core?safeColour(definition.colour):undefined;
    visual.status.setText(mapAvailabilityLabel(birb))
      .setBackgroundColor(customColour??'#30455d')
      .setColor(customColour?foregroundFor(customColour):statusColors[state]??'#E3E8ED');
    visual.marker.setVisible(hasAlert);
    if(visual.destination.x===end.x && visual.destination.y===end.y) return;
    visual.walk?.stop();
    const start={x:Math.round((visual.group.x-TILE/2)/TILE),y:Math.round((visual.group.y-TILE/2)/TILE)};
    const path=findPath(start,end,this.blueprint.grid,this.blueprint.collision);
    visual.destination=end;
    // If the backend reports a reserved tile unreachable through this art template,
    // display the actual position instead of pretending the bird walked through furniture.
    if(!path?.length) { const p=pixel(end);visual.group.setPosition(p.x,p.y);return; }
    visual.walk=this.tweens.chain({
      targets:visual.group,
      tweens:path.map(p=>({ ...pixel(p),duration:72,ease:'Linear' }))
    });
  }
}
export function roomKey(room:string):string {
  const text=room.toLowerCase();
  return text.includes('annex') ? 'annex' : text.includes('studio') ? 'studio' : 'hq';
}
export function OfficeMap(props:Props) {
  const element=useRef<HTMLDivElement>(null), latest=useRef(props);
  latest.current=props;
  useEffect(()=>{
    if(!element.current) return;
    const game=new Phaser.Game({
      type: Phaser.AUTO, parent:element.current, width:WIDTH,height:HEIGHT,
      backgroundColor:'#c4c9d4',pixelArt:true,roundPixels:true,
      scene:new OfficeScene(()=>latest.current),
      scale:{mode:Phaser.Scale.FIT,autoCenter:Phaser.Scale.CENTER_BOTH},
      audio:{noAudio:true}
    });
    return ()=>game.destroy(true);
  },[props.room]);
  return <div className="office-canvas" ref={element} aria-label="Interactive birb office map. Use the roster to choose a birb with the keyboard."/>;
}
