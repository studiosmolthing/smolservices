import {useEffect,useRef,useState} from 'react';
import Phaser from 'phaser';
import type {Birb,StateDefinition} from './api';
import {foregroundFor,safeColour} from './settings-model';
import {findPath,recruitSpawn,legacySpriteKey,mapAvailabilityLabel,titleCase,type RoomBlueprint,type Tile} from './model';
import {TILE,scenePixel as pixel,workstationOccupant,dampedSway,bounceOffset,displayBirbSize,shortMapLabel,placeMapLabel,type Rect} from './office-motion';

import {approvedBird,birbArtUrl,atlasUrl,cleanBowFrame,advanceAttention,motionDuration,motionPose,playfulMotions,stateMotion,walkMotion,type MotionKey,type BirbMotionManifest,type AttentionAnimation} from './birb-motion';
const WIDTH=40*TILE,HEIGHT=30*TILE;
type Visual={
  group:Phaser.GameObjects.Container;sprite:Phaser.GameObjects.Image;
  label:HTMLElement;name:HTMLElement;status:HTMLElement;presence:HTMLElement;marker:HTMLElement;
  destination:Tile;walk?:Phaser.Tweens.TweenChain;revealUntil:number;
  previousX:number;previousY:number;motion:MotionKey;motionStarted:number;manual?:{key:MotionKey;started:number};attention:AttentionAnimation;sleepFx:Phaser.GameObjects.Graphics;
};
type Prop={
  id:string;asset:string;art:Phaser.GameObjects.Image;scale:number;depth:number;
  moving?:Phaser.GameObjects.Image;started:number;
};
type Props={
  room:string;immersive?:boolean;interactionBlocked?:boolean;birbs:Birb[];availableStates:StateDefinition[];alertIds:Set<string>;attentionKeys?:Map<string,Set<string>>;dark:boolean;
  recruitmentId?:string;onRecruitmentPresented:(id:string)=>void;onBirb:(id:string)=>void;onRecruit:()=>void;readOnly?:boolean;
};
const statusColors:Record<string,string>={ONLINE:'#B9F7BB',AWAY:'#FFE397',OFFLINE:'#E3E8ED'};
const propNotices:Record<string,string>={coffee_machine:'Coffee is brewing! ☕',plant_pot:'A little leaf wiggle.',boxing_bag:'Boxing bag sway! 🥊',foosball:'Foosball rally!',table_tennis:'Ping-pong rally! 🏓',water_cooler:'Fresh water bubbles.',sofa_blue:'Time for a tiny break.',sofa_cream:'Time for a tiny break.'};
const confettiColors=[0xfab330,0x459ce6,0x65c090,0xef7e8c,0xa27dd5];
class OfficeScene extends Phaser.Scene {
  private blueprint!:RoomBlueprint;
  private visuals=new Map<string,Visual>();
  private atlasFrames=new Map<string,string>();
  private manifest?:BirbMotionManifest;
  private requested=new Set<string>();
  private props:Prop[]=[];
  private celebrated=new Set<string>();
  private celebrations:{x:number;y:number;started:number}[]=[];
  private effects!:Phaser.GameObjects.Graphics;
  private ready=false;
  private readonly motion=window.matchMedia('(prefers-reduced-motion: reduce)');
  constructor(private readonly options:()=>Props,private readonly notify:(message:string)=>void,private readonly onReady:()=>void,private readonly labelLayer:HTMLElement){super('office');}
  preload(){
    for(let i=0;i<4;i++)this.load.atlas(`sprites-${i}`,`/art/sprites-${i}.webp`,`/art/sprites-${i}.json`);
    this.load.atlas('motion-art','/art/motion.webp','/art/motion.json');
    this.load.json('birb-motion-manifest',birbArtUrl+'manifest.json?v=12');
    this.load.json('room',`/art/${this.options().room}.room.json`);
  }
  create(){
    this.blueprint=this.cache.json.get('room') as RoomBlueprint;
    this.manifest=this.cache.json.get('birb-motion-manifest') as BirbMotionManifest|undefined;
    for(let i=0;i<4;i++){
      const atlas=`sprites-${i}`;
      this.textures.get(atlas).getFrameNames().forEach(frame=>this.atlasFrames.set(frame,atlas));
    }
    this.drawFloor();
    const layers:Record<string,number>={architecture:1,ground_decor:2,furniture:3,seat:4,overlay:5};
    const walls=this.add.graphics().setDepth(1);
    for(const object of this.blueprint.objects){
      const {x,y,w,h}=object.rect,atlas=this.atlasFrames.get(object.asset);
      if(!atlas)continue;
      if(object.asset==='wall'){
        walls.fillStyle(0x30455d).fillRect(x*TILE,y*TILE,w*TILE,h*TILE);
        walls.lineStyle(4,0x7388a2).strokeRect(x*TILE+2,y*TILE+2,w*TILE-4,h*TILE-4);
        continue;
      }
      const baseX=(x+w/2)*TILE,baseY=(y+h)*TILE,depth=layers[object.layer]??3;
      const layered=object.asset==='boxing_bag'?'boxing-bag-stand':object.asset==='table_tennis'?'table-tennis-without-ball':undefined;
      const art=this.add.image(baseX,baseY,layered?'motion-art':atlas,layered??object.asset).setOrigin(.5,1);
      const boost=object.asset==='boxing_bag'?1.25:object.asset==='plant_pot'?1.2:1;
      const scale=Math.min(w*TILE/art.width,Math.max(h*TILE,w*TILE*.84)/art.height)*boost;
      art.setScale(scale).setDepth(depth);
      const prop:Prop={id:object.id,asset:object.asset,art,scale,depth,started:-Infinity};
      if(object.asset==='boxing_bag'){
        // The supplied stand remains fixed; the transparent bag layer pivots at the hinge.
        prop.moving=this.add.image(baseX+(.681-.5)*art.displayWidth,baseY-(1-.113)*art.displayHeight,'motion-art','boxing-bag-moving')
          .setOrigin(.681,.113).setScale(scale).setDepth(depth+.1);
      }
      if(!this.options().readOnly && (object.interaction?.onClick||['monitor','laptop'].includes(object.asset))){
        this.hitTarget(art,object.asset==='recruit_capsule'?96:64);
        this.tap(art,()=>this.activate(prop));
        this.props.push(prop);
      }
    }
    this.effects=this.add.graphics().setDepth(9);
    this.ready=true;this.onReady();
  }
  private drawFloor(){
    const ground=this.add.graphics().setDepth(-2);
    for(let x=0;x<this.blueprint.grid.width;x++)for(let y=0;y<this.blueprint.grid.height;y++){
      ground.fillStyle((x+y)%2?0xcbd1da:0xc6cdd7).fillRect(x*TILE,y*TILE,TILE,TILE);
    }
    ground.lineStyle(1,0x9eabba,.75);
    for(let x=0;x<=WIDTH;x+=TILE)ground.lineBetween(x,0,x,HEIGHT);
    for(let y=0;y<=HEIGHT;y+=TILE)ground.lineBetween(0,y,WIDTH,y);
    // Ground-only decorative zones respect the existing collision/slot blueprint.
    const pads=this.add.graphics().setDepth(-1);
    const pad=(rect:Rect,fill:number,border:number)=>{
      const x=Math.max(1,rect.x)*TILE+3,y=Math.max(1,rect.y)*TILE+3;
      const w=(Math.min(39,rect.x+rect.w)*TILE-x)-3,h=(Math.min(29,rect.y+rect.h)*TILE-y)-3;
      if(w<=0||h<=0)return;
      pads.fillStyle(fill,.62).fillRect(x,y,w,h).lineStyle(3,border,.65).strokeRect(x,y,w,h);
      pads.lineStyle(1,0xffffff,.34).strokeRect(x+7,y+7,w-14,h-14);
    };
    const desks=this.blueprint.objects.filter(o=>o.asset==='seated_desk').map(o=>o.rect);
    if(desks.length){
      const x=Math.min(...desks.map(r=>r.x))-1,y=Math.min(...desks.map(r=>r.y))-1;
      const right=Math.max(...desks.map(r=>r.x+r.w))+1,bottom=Math.max(...desks.map(r=>r.y+r.h))+2;
      pad({x,y,w:right-x,h:bottom-y},0xaebfd0,0x8fa5b9);
    }
    for(const object of this.blueprint.objects){
      const {asset,rect:r}=object;
      if(['cafe_counter','foosball','table_tennis'].includes(asset))pad({x:r.x-1,y:r.y-1,w:r.w+2,h:r.h+2},0xe7cfaa,0xb69c78);
      if(asset==='recruit_capsule')pad({x:r.x-1,y:r.y-1,w:r.w+2,h:r.h+2},0xe4dec6,0xc5b887);
    }
  }
  private hitTarget(image:Phaser.GameObjects.Image,minimum:number){
    const w=Math.max(image.width,minimum/image.scaleX),h=Math.max(image.height,minimum/image.scaleY);
    const rect=new Phaser.Geom.Rectangle((image.width-w)/2,(image.height-h)/2,w,h);
    // setInteractive does not replace an existing hit area in Phaser 3.90.
    if(image.input){image.input.hitArea=rect;image.input.hitAreaCallback=Phaser.Geom.Rectangle.Contains;}
    else image.setInteractive({hitArea:rect,hitAreaCallback:Phaser.Geom.Rectangle.Contains,useHandCursor:true});
  }
  private interactionAllowed(){
    // Native dialogs must not leak document-level pointer events into Phaser.
    // The React flag also covers the interval before the dialog enters the top layer.
    const props=this.options();
    return !props.readOnly&&!props.interactionBlocked&&!document.querySelector('dialog[open]');
  }
  private tap(image:Phaser.GameObjects.Image,handler:()=>void){
    image.on('pointerup',(pointer:Phaser.Input.Pointer)=>{
      const target=pointer.event?.target;
      if(this.interactionAllowed()&&(!target||target===this.game.canvas)&&pointer.getDistance()<15)handler();
    });
  }
  /** Keyboard/touch alternatives activate the same cosmetic props as the canvas. */
  activateAsset(asset:string){
    const prop=this.props.find(p=>p.asset===asset);if(prop)this.activate(prop);
  }
  private activate(prop:Prop){
    if(!this.interactionAllowed())return;
    if(prop.asset==='recruit_capsule'){this.options().onRecruit();return;}
    if(['seated_desk','standing_desk','monitor','laptop'].includes(prop.asset)){
      const current=this.options();
      const occupant=workstationOccupant(prop.id,this.blueprint.destinations??[],current.birbs.filter(b=>roomKey(b.room)===current.room));
      if(occupant)current.onBirb(occupant.id);else this.notify('This workstation is free.');
    }else this.notify(propNotices[prop.asset]??'A tiny office moment.');
    prop.started=this.time.now;
  }
  update(time:number){
    if(!this.ready||document.hidden)return;
    const props=this.options();
    // A new room prop can arrive just before React destroys the old scene.
    if(props.room!==this.blueprint.roomId)return;
    const reduced=this.motion.matches;
    this.cameras.main.setBackgroundColor(props.dark?'#172a38':'#c4c9d4');
    const visible=props.birbs.filter(b=>roomKey(b.room)===props.room),ids=new Set(visible.map(b=>b.id));
    for(const [id,visual] of this.visuals)if(!ids.has(id)){
      visual.walk?.stop();this.tweens.killTweensOf(visual.sprite);visual.group.destroy(true);visual.label.remove();visual.marker.remove();this.visuals.delete(id);
    }
    for(const birb of visible){
      this.syncBirb(birb,time,reduced);
      this.animateBirb(birb,this.visuals.get(birb.id)!,time,reduced);
    }
    this.layoutLabels(visible);
    this.animateProps(time,reduced);
  }
  private layoutSignature='';
  private layoutLabels(birbs:Birb[]){
    const w=this.labelLayer.clientWidth,h=this.labelLayer.clientHeight;
    if(!w||!h)return;
    const sx=w/WIDTH,sy=h/HEIGHT,props=this.options();
    const entries=birbs.map(b=>({birb:b,visual:this.visuals.get(b.id)!}));
    const signature=JSON.stringify([w,h,props.readOnly,entries.map(({birb,visual:v})=>[birb.id,birb.connected,birb.atDesk,birb.x,birb.y,props.alertIds.has(birb.id),v.group.x,v.group.y,v.sprite.y,v.sprite.displayWidth,v.sprite.displayHeight,v.name.textContent,v.status.textContent])]);
    if(signature===this.layoutSignature)return;
    this.layoutSignature=signature;
    const bounds=(v:Visual):Rect=>{
      const packed=v.sprite.texture.key.startsWith('birb-motion-');
      const width=v.sprite.displayWidth*(packed ? .7 : 1),height=v.sprite.displayHeight*(packed ? .84 : 1);
      return {x:(v.group.x-width/2)*sx,y:(v.group.y+v.sprite.y-height*.55)*sy,w:width*sx,h:height*sy};
    };
    const reserved=entries.map(({visual})=>bounds(visual));
    // Ticket indicators follow the exact occupied monitor, otherwise the birb.
    for(const {birb,visual} of entries){
      const marker=visual.marker;
      marker.hidden=props.readOnly===true||!props.alertIds.has(birb.id);
      if(marker.hidden)continue;
      const workstation=this.props.find(p=>['monitor','laptop'].includes(p.asset)&&
        workstationOccupant(p.id,this.blueprint.destinations??[],birbs)?.id===birb.id);
      marker.dataset.location=workstation?'workstation':'birb';
      const box=bounds(visual),targetX=workstation?workstation.art.x*sx:box.x+box.w/2;
      const targetY=workstation?(workstation.art.y-workstation.art.displayHeight)*sy:box.y;
      const mw=marker.offsetWidth,mh=marker.offsetHeight;
      const x=Math.max(0,Math.min(w-mw,targetX-mw/2)),y=Math.max(0,targetY-mh-3);
      marker.style.left=`${x}px`;marker.style.top=`${y}px`;
      reserved.push({x,y,w:mw,h:mh});
    }
    for(const {visual} of entries){
      const label=visual.label;label.hidden=false;
      const position=placeMapLabel(bounds(visual),{w:label.offsetWidth,h:label.offsetHeight},{w,h},reserved);
      if(!position){label.hidden=true;continue;}
      label.style.left=`${position.x}px`;label.style.top=`${position.y}px`;reserved.push(position);
    }
  }
  private animateProps(time:number,reduced:boolean){
    this.effects.clear();
    for(const prop of this.props){
      const elapsed=time-prop.started,art=prop.art;
      if(prop.asset==='plant_pot')art.setAngle(reduced?0:Math.sin(time/900+art.x)*1.5+dampedSway(elapsed,900,8));
      else if(prop.moving)prop.moving.setAngle(reduced?0:dampedSway(elapsed,1300));
      else if(prop.asset==='recruit_capsule'){
        const texture=!reduced&&elapsed>=0&&elapsed<750?'recruit_capsule_open':'recruit_capsule';
        if(art.frame.name!==texture)art.setTexture(this.atlasFrames.get(texture)!,texture).setScale(prop.scale);
      }else if(!['foosball','table_tennis','coffee_machine','water_cooler'].includes(prop.asset)){
        art.setScale(prop.scale*(reduced?1:1+Math.sin(Math.PI*Math.max(0,1-elapsed/500))*.045));
      }
      if(prop.asset==='table_tennis'||prop.asset==='foosball'){
        // The original table-tennis layer has no ball; a neutral pixel remains visible at rest.
        const playing=!reduced&&elapsed>=0&&elapsed<950;
        if(prop.asset==='table_tennis'||playing){
          const progress=playing?elapsed/950:0,x=art.x+(playing?Math.sin(progress*Math.PI*3)*art.displayWidth*.27:art.displayWidth*.08);
          const y=art.y-art.displayHeight*.57+(playing?bounceOffset((progress*3)%1,art.displayHeight*.18):0);
          this.effects.fillStyle(0x34495e,.7).fillRect(x-3,y-3,6,6).fillStyle(0xfff4d8).fillRect(x-2,y-2,4,4);
        }
      }
      if(reduced)continue;
      if(prop.asset==='coffee_machine'||(prop.asset==='water_cooler'&&elapsed>=0&&elapsed<1000)){
        for(let i=0;i<5;i++){
          const phase=((time+i*170)%850)/850,x=art.x+Math.sin(time/230+i)*5;
          const y=art.y-art.displayHeight*.83-phase*30;
          this.effects.fillStyle(prop.asset==='coffee_machine'?0xfff8e7:0xc2ecff,(1-phase)*.75).fillRect(x,y,4,4);
        }
      }
    }
    if(reduced){this.celebrations=[];return;}
    this.celebrations=this.celebrations.filter(c=>time-c.started<1200);
    for(const c of this.celebrations){
      const t=(time-c.started)/1200;
      for(let i=0;i<36;i++){
        const angle=i*2.39996,spread=35+(i%7)*12;
        const x=c.x+Math.cos(angle)*spread*t,y=c.y-60*t+Math.sin(angle)*spread*t+95*t*t;
        this.effects.fillStyle(confettiColors[i%confettiColors.length],1-t).fillRect(x,y,4+(i%2)*2,4);
      }
    }
  }
  private reveal(birb:Birb,visual:Visual,end:Tile,time:number,reduced:boolean){
    this.celebrated.add(birb.id);
    this.options().onRecruitmentPresented(birb.id);
    this.notify(`Welcome, ${birb.name}! Heading to the assigned work spot.`);
    if(reduced)return;
    visual.walk?.stop();
    const spawn=recruitSpawn(this.blueprint,end),position=pixel(spawn);
    visual.destination=spawn;visual.group.setPosition(position.x,position.y);
    visual.revealUntil=time+570;
    const sprite=visual.sprite;
    // Drawn hop poses and a translated landing, never stretch the bird.
    sprite.setY(-24);
    this.tweens.add({targets:sprite,y:0,duration:540,ease:'Bounce.easeOut'});
    const capsule=this.props.find(p=>p.asset==='recruit_capsule');
    if(capsule)capsule.started=time;
    this.celebrations.push({x:capsule?.art.x??position.x,y:capsule?capsule.art.y-capsule.art.displayHeight*.65:position.y,started:time});
  }
  private syncBirb(birb:Birb,time:number,reduced:boolean){
    const key=legacySpriteKey(birb.species,birb.colour),state=birb.state.toUpperCase();
    const end:Tile={x:Math.max(0,Math.min(39,birb.x)),y:Math.max(0,Math.min(29,birb.y))};
    let visual=this.visuals.get(birb.id);
    if(!visual){
      const position=pixel(end),sprite=this.add.image(0,0,this.atlasFrames.get(key)!,key).setOrigin(.5,.55);
      sprite.setScale(Math.min(1,displayBirbSize/Math.max(sprite.width,sprite.height)));
      const readOnly=this.options().readOnly;
      const label=document.createElement(readOnly?'div':'button');
      const name=document.createElement('strong'),status=document.createElement('span'),presence=document.createElement('small');
      label.className='map-birb-label';name.className='map-birb-name';status.className='map-state';presence.className='map-presence';label.append(name,status,presence);
      const marker=document.createElement('button');marker.className='map-ticket-alert';marker.type='button';marker.textContent='!';marker.hidden=true;
      if(label instanceof HTMLButtonElement)label.type='button';
      if(!readOnly){
        const openInbox=()=>{if(this.interactionAllowed())this.options().onBirb(birb.id);};
        label.addEventListener('click',openInbox);
        marker.addEventListener('click',openInbox);
        this.hitTarget(sprite,96);this.tap(sprite,()=>this.options().onBirb(birb.id));
      }
      this.labelLayer.append(label,marker);
      const sleepFx=this.add.graphics();
      const group=this.add.container(position.x,position.y,[sprite,sleepFx]).setSize(96,96).setDepth(10);
      visual={group,sprite,name,status,presence,label,marker,destination:end,revealUntil:0,previousX:position.x,previousY:position.y,motion:'idle',motionStarted:time,attention:{seen:new Set(),pending:false},sleepFx};this.visuals.set(birb.id,visual);
    }
    // Use the old approved fallback until the selected variant’s atlas is ready.
    const approved=approvedBird(this.manifest,birb.species,birb.colour);
    const atlasKey=approved?'birb-motion-'+approved[0]:undefined;
    if(atlasKey&&!this.textures.exists(atlasKey)&&!this.requested.has(atlasKey)){
      this.requested.add(atlasKey);
      this.load.spritesheet(atlasKey,atlasUrl(approved![1]),{frameWidth:this.manifest!.frameWidth,frameHeight:this.manifest!.frameHeight});
      if(!this.load.isLoading())this.load.start();
    }
    if((!atlasKey||!this.textures.exists(atlasKey))&&visual.sprite.frame.name!==key){
      visual.sprite.setTexture(this.atlasFrames.get(key)!,key);
      visual.sprite.setScale(Math.min(1,displayBirbSize/Math.max(visual.sprite.width,visual.sprite.height)));
      if(!this.options().readOnly)this.hitTarget(visual.sprite,96);
    }
    const label=visual.label,shortName=shortMapLabel(birb.name),shortState=shortMapLabel(titleCase(birb.state),12);
    if(visual.name.textContent!==shortName)visual.name.textContent=shortName;
    if(visual.status.textContent!==shortState)visual.status.textContent=shortState;
    const presence=[!birb.connected&&'Disconnected',!birb.atDesk&&'Idle'].filter(Boolean).join(' · ');
    if(visual.presence.textContent!==presence)visual.presence.textContent=presence;
    visual.presence.hidden=!presence;
    const definition=this.options().availableStates.find(s=>s.name===birb.state),custom=definition&&!definition.core?safeColour(definition.colour):undefined;
    visual.status.style.backgroundColor=custom??'#30455d';
    visual.status.style.color=custom?foregroundFor(custom):statusColors[state]??'#E3E8ED';
    const title=`${birb.name} · ${mapAvailabilityLabel(birb)}`;
    if(label.title!==title){
      label.title=title;
      label.setAttribute('aria-label',this.options().readOnly?title:`Open ${birb.name} inbox · ${mapAvailabilityLabel(birb)}`);
      visual.marker.setAttribute('aria-label',`Open ${birb.name} inbox: ticket needs attention`);
    }
    // Only an explicit successful recruit response requests this one-time reveal.
    if(!this.options().readOnly&&this.options().recruitmentId===birb.id&&!this.celebrated.has(birb.id))this.reveal(birb,visual,end,time,reduced);
    if(reduced){
      visual.walk?.stop();visual.walk=undefined;this.tweens.killTweensOf(visual.sprite);
      visual.sprite.setY(0);
      const p=pixel(end);visual.group.setPosition(p.x,p.y);visual.destination=end;visual.revealUntil=0;return;
    }
    if(visual.revealUntil>time)return;
    if(visual.revealUntil){visual.revealUntil=0;visual.sprite.setY(0);}
    if(visual.destination.x===end.x&&visual.destination.y===end.y)return;
    visual.walk?.stop();
    const start={x:Math.round((visual.group.x-TILE/2)/TILE),y:Math.round((visual.group.y-TILE/2)/TILE)};
    const path=findPath(start,end,this.blueprint.grid,this.blueprint.collision);
    visual.destination=end;
    if(!path?.length){const p=pixel(end);visual.group.setPosition(p.x,p.y);return;}
    visual.walk=this.tweens.chain({targets:visual.group,tweens:path.map(p=>({...pixel(p),duration:72,ease:'Linear'}))});
  }
  hasApprovedMotion(birb:Birb){return !!approvedBird(this.manifest,birb.species,birb.colour);}
  /** Cosmetic actions never update the backend, presence, or ticket assignments. */
  playBirbMotion(id:string,key:MotionKey){
    if(!this.interactionAllowed()||!playfulMotions.some(m=>m.key===key))return;
    const visual=this.visuals.get(id);
    if(visual){visual.manual={key,started:this.time.now};visual.motionStarted=this.time.now;}
  }
  private animateBirb(birb:Birb,v:Visual,time:number,reduced:boolean){
    const match=approvedBird(this.manifest,birb.species,birb.colour);
    const attention=this.options().readOnly?new Set<string>():this.options().attentionKeys?.get(birb.id)??new Set<string>();
    const dx=v.group.x-v.previousX,dy=v.group.y-v.previousY;
    v.previousX=v.group.x;v.previousY=v.group.y;
    const currentWalk=walkMotion(dx,dy);
    const loaded=match&&this.textures.exists('birb-motion-'+match[0]);
    v.attention=advanceAttention(v.attention,attention,time,Boolean(loaded)&&v.revealUntil<=time&&(!currentWalk||reduced),match?motionDuration(match[1],'ticket'):1320);
    if(!match||!loaded){delete v.label.dataset.motion;delete v.label.dataset.variant;delete v.label.dataset.pose;v.sleepFx.clear();return;}
    const [name,atlas]=match,base='birb-motion-'+name;
    let key=stateMotion(birb,this.options().availableStates.find(s=>s.name===birb.state));
    if(v.manual&&time-v.manual.started>=motionDuration(atlas,v.manual.key))v.manual=undefined;
    if(v.revealUntil>time)key='hop';
    else if(!reduced&&currentWalk){v.manual=undefined;key=currentWalk;}
    else if(v.attention.started!==undefined)key='ticket';
    else if(v.manual)key=v.manual.key;
    if(v.motion!==key){v.motion=key;v.motionStarted=time;}
    const elapsed=v.attention.started!==undefined&&key==='ticket'?time-v.attention.started:v.manual?.key===key?time-v.manual.started:time-v.motionStarted;
    const pose=motionPose(atlas,key,elapsed,reduced);
    if(v.label.dataset.motion!==key)v.label.dataset.motion=key;
    if(v.label.dataset.variant!==name)v.label.dataset.variant=name;
    if(v.label.dataset.pose!==String(pose))v.label.dataset.pose=String(pose);
    let texture=base,frame:string|number=atlas.frames[String(pose)];
    // Same clean bow used in the design preview; generated once per loaded cockatiel.
    if(key==='scritch'&&pose===49&&atlas.species==='cockatiel'){
      texture=base+'-bow';
      if(!this.textures.exists(texture)){
        const source=this.textures.get(base).getSourceImage();
        if(source instanceof HTMLImageElement||source instanceof HTMLCanvasElement)
          this.textures.addCanvas(texture,cleanBowFrame(source,atlas.frames['49'],this.manifest!.columns));
      }
      if(this.textures.exists(texture))frame='__BASE';else texture=base;
    }
    if(v.sprite.texture.key!==texture||String(v.sprite.frame.name)!==String(frame)){
      const changed=v.sprite.texture.key!==texture;
      v.sprite.setTexture(texture,frame).setDisplaySize(this.manifest!.frameWidth,this.manifest!.frameHeight);
      if(changed&&!this.options().readOnly)this.hitTarget(v.sprite,96);
    }
    // Approved side wiggle: one-pixel movement of the whole frame, no warping.
    v.sprite.setX(!reduced&&atlas.species==='cockatiel'&&key==='wiggleSide'?(pose===24?-1:1):0);
    if(v.revealUntil<=time)v.sprite.setY(!reduced&&key==='hop'&&[44,55,82].includes(pose)?-10:0);
    v.sleepFx.clear();
    if(key==='sleep'){
      const z=['11111','00010','00100','01000','11111'],rise=reduced?0:Math.floor((elapsed/1250)%2)*2;
      v.sleepFx.fillStyle(this.options().dark?0xc4dfef:0x416a8b);
      for(const [x,y,size] of [[34,-40,1],[43,-51,2]])for(let j=0;j<5;j++)for(let k=0;k<5;k++)
        if(z[j][k]==='1')v.sleepFx.fillRect(x+k*size,y+j*size-rise,size,size);
    }
  }
}
export function roomKey(room:string):string{
  const text=room.toLowerCase();return text.includes('annex')?'annex':text.includes('studio')?'studio':'hq';
}
const activities=[['coffee_machine','☕ Coffee'],['plant_pot','🌿 Plant'],['boxing_bag','🥊 Boxing'],['foosball','⚽ Foosball'],['table_tennis','🏓 Ping-pong']];
export function OfficeMap(props:Props){
  const element=useRef<HTMLDivElement>(null),labels=useRef<HTMLDivElement>(null),viewport=useRef<HTMLDivElement>(null);
  const latest=useRef(props),sceneRef=useRef<OfficeScene|null>(null),gameRef=useRef<Phaser.Game|null>(null);
  const [ready,setReady]=useState(false),[notice,setNotice]=useState('');
  const [playId,setPlayId]=useState(''),[playKey,setPlayKey]=useState<MotionKey>('scritch');
  const candidates=props.birbs.filter(b=>roomKey(b.room)===props.room&&sceneRef.current?.hasApprovedMotion(b));
  const playable=candidates.find(b=>b.id===playId)?.id??candidates[0]?.id;
  const [detail,setDetail]=useState(()=>window.matchMedia('(max-width: 650px)').matches);
  latest.current=props;
  useEffect(()=>{
    const parent=element.current,layer=labels.current;
    if(!parent||!layer)return;
    let active=true;setReady(false);
    const scene=new OfficeScene(()=>latest.current,text=>{if(active)setNotice(text);},()=>{if(active)setReady(true);},layer);
    sceneRef.current=scene;
    const game=new Phaser.Game({type:Phaser.AUTO,parent,width:WIDTH,height:HEIGHT,backgroundColor:'#c4c9d4',pixelArt:true,roundPixels:true,scene,
      scale:{mode:Phaser.Scale.FIT,autoCenter:Phaser.Scale.CENTER_BOTH},input:{touch:{capture:false}},audio:{noAudio:true}});
    gameRef.current=game;
    const refreshBounds=()=>{if(active&&game.isBooted&&game.canvas)game.scale.updateBounds();};
    const resize=new ResizeObserver(()=>{if(active&&game.isBooted){game.scale.refresh();refreshBounds();}});
    resize.observe(parent);
    document.addEventListener('scroll',refreshBounds,{capture:true,passive:true});
    parent.addEventListener('mousedown',refreshBounds,{capture:true,passive:true});
    parent.addEventListener('touchstart',refreshBounds,{capture:true,passive:true});
    return()=>{
      active=false;resize.disconnect();
      document.removeEventListener('scroll',refreshBounds,true);
      parent.removeEventListener('mousedown',refreshBounds,true);
      parent.removeEventListener('touchstart',refreshBounds,true);
      sceneRef.current=null;gameRef.current=null;game.destroy(true);layer.replaceChildren();
    };
  },[props.room,props.readOnly]);
  // Fit the map to the actual visible game area; the canvas and label layer
  // continue to share the same 4:3 bounds. Detail mode can pan in both axes.
  useEffect(()=>{
    const el=viewport.current;if(!el||!props.immersive)return;
    const fit=()=>{if(el.clientWidth&&el.clientHeight)el.style.setProperty('--fit-map-width',`${Math.min(el.clientWidth,Math.floor(el.clientHeight*4/3))}px`);};
    fit();const resize=new ResizeObserver(fit);resize.observe(el);
    return()=>{resize.disconnect();el.style.removeProperty('--fit-map-width');};
  },[props.immersive]);
  useEffect(()=>{
    const el=viewport.current;if(!el)return;
    const frame=requestAnimationFrame(()=>{
      const game=gameRef.current;if(game?.isBooted)game.scale.refresh();
      el.scrollLeft=detail?Math.max(0,(el.scrollWidth-el.clientWidth)/2):0;
      el.scrollTop=detail&&props.immersive?Math.max(0,(el.scrollHeight-el.clientHeight)/2):0;
    });
    return()=>cancelAnimationFrame(frame);
  },[detail,props.room,props.immersive]);
  return <>
    <div className="map-view-controls"><button type="button" aria-pressed={!detail} onClick={()=>setDetail(false)}>Fit office</button><button type="button" aria-pressed={detail} onClick={()=>setDetail(true)}>Detail view</button>{detail&&<small>Swipe to explore the office</small>}</div>
    <div className={`office-map-viewport${detail?'':' fit'}`} ref={viewport}>
      <div className={`office-canvas ${detail?'detail':''}`} ref={element} aria-label={props.readOnly?"Read-only CEO office map":"Interactive birb office map. Tap a birb or occupied workstation for its inbox; tap furnishings for little animations. Keyboard alternatives below."}>
        <div className="office-label-layer" ref={labels}/>
      </div>
    </div>
    {!props.readOnly&&<details className="map-activities"><summary>Play with the office</summary><div>{activities.map(([asset,label])=><button key={asset} disabled={!ready} onClick={()=>sceneRef.current?.activateAsset(asset)}>{label}</button>)}</div>
      {playable&&<div className="birb-play-controls"><label>Birb <select aria-label="Choose birb" value={playable} onChange={e=>setPlayId(e.target.value)}>{candidates.map(b=><option key={b.id} value={b.id}>{b.name}</option>)}</select></label>
      <label>Motion <select aria-label="Choose birb motion" value={playKey} onChange={e=>setPlayKey(e.target.value as MotionKey)}>{playfulMotions.map(m=><option key={m.key} value={m.key}>{m.label}</option>)}</select></label>
      <button type="button" disabled={!ready} onClick={()=>sceneRef.current?.playBirbMotion(playable,playKey)}>Play motion</button></div>}
    </details>}
    <div className="office-live" aria-live="polite" data-testid="office-notice">{notice}</div>
  </>;
}
