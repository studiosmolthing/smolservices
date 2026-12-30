import {test} from 'node:test';
import assert from 'node:assert/strict';
import {ACCENTS,THEME_COLORS,appearancePalette,appearanceRequest,contrastRatio,displayedAppearance,fromAppearance,isAccent,normalizeAccent,readLocalAppearance,writeLocalAppearance,type AppearancePreference,type AppearanceStore} from '../src/appearance-model.ts';
import type {AppearanceSettings} from '../src/api.ts';
const local:AppearancePreference={theme:'bright',accentColor:'#A9C5DB'};
const server:AppearanceSettings={theme:'DARK',accentColor:'#526F87',version:'12'};

test('server theme and accent map to UI theme; only a validated hex is used',()=>{
  assert.deepEqual(fromAppearance(server),{theme:'dark',accentColor:'#526F87'});
  assert.deepEqual(appearanceRequest({theme:'bright',accentColor:'#a9c5db'},'12'),{theme:'BRIGHT',accentColor:'#A9C5DB',version:'12'});
  assert(!isAccent('red;position:fixed'));assert(!isAccent('#FFF'));assert.equal(normalizeAccent('invalid'),'#526F87');
});
test('preview is transient; ready office wins, disconnected office uses local fallback',()=>{
  const preview:AppearancePreference={theme:'light',accentColor:'#986878'};
  assert.deepEqual(displayedAppearance(undefined,server,local,true),fromAppearance(server));
  assert.deepEqual(displayedAppearance(undefined,server,local,false),local);
  assert.deepEqual(displayedAppearance(preview,server,local,true),preview);
  assert.deepEqual(displayedAppearance(undefined,server,local,true),fromAppearance(server));
});
test('local appearance migrates old device theme and tolerates blocked or invalid storage',()=>{
  const values=new Map([['tiny-ceo-theme','dark']]);
  const storage:AppearanceStore={getItem:key=>values.get(key)??null,setItem:(key,value)=>{values.set(key,value);}};
  assert.deepEqual(readLocalAppearance(storage),{theme:'dark',accentColor:'#526F87'});
  writeLocalAppearance(storage,local);
  assert.deepEqual(readLocalAppearance(storage),local);
  storage.setItem('tiny-ceo-appearance-v1','{"theme":"invalid","accentColor":"url(bad)"}');
  assert.deepEqual(readLocalAppearance(storage),{theme:'light',accentColor:'#526F87'});
  const blocked:AppearanceStore={getItem:()=>{throw Error('blocked');},setItem:()=>{throw Error('blocked');}};
  assert.doesNotThrow(()=>writeLocalAppearance(blocked,local));
  assert.deepEqual(readLocalAppearance(blocked),{theme:'light',accentColor:'#526F87'});
});
test('accent text, hover, selection and outline retain contrast across every theme and light/dark extremes',()=>{
  const colors=[...ACCENTS.map(a=>a.color),'#000000','#FFFFFF','#FFFF00','#08080B','#798A8C','#F0D0DD'];
  for(const theme of ['bright','light','dark'] as const)for(const accentColor of colors){
    const p=appearancePalette({theme,accentColor}),t=THEME_COLORS[theme],context=`${theme} ${accentColor}`;
    assert(contrastRatio(p.primary,p.primaryForeground)>=4.5,`primary ${context}`);
    assert(contrastRatio(p.hover,p.hoverForeground)>=4.5,`hover ${context}`);
    assert(contrastRatio(p.selection,t.text)>=4.5,`selection ${context}`);
    assert(contrastRatio(p.outline,t.surface)>=3,`outline on surface ${context}`);
    assert(contrastRatio(p.outline,t.panel)>=3,`outline on panel ${context}`);
  }
});
