import type {AppearanceSettings} from './api';
export type Theme='bright'|'light'|'dark';
export type AppearancePreference={theme:Theme;accentColor:string};
export type AppearanceStore=Pick<Storage,'getItem'|'setItem'>;
export const DEFAULT_APPEARANCE:AppearancePreference={theme:'light',accentColor:'#526F87'};
export const ACCENTS=[
  {label:'Grey blue',color:'#526F87'},
  {label:'Mint',color:'#427A6B'},
  {label:'Lavender',color:'#746A91'},
  {label:'Rose',color:'#986878'},
  {label:'Pastel blue',color:'#A9C5DB'},
  {label:'Pastel peach',color:'#E5BCA5'}
] as const;
const STORAGE_KEY='tiny-ceo-appearance-v1';
export const isAccent=(value:string)=>/^#[0-9A-Fa-f]{6}$/.test(value);
export function normalizeTheme(value:unknown):Theme {
  if(typeof value!=='string')return 'light';
  const theme=value.toLowerCase();return theme==='bright'||theme==='dark'?theme:'light';
}
export function normalizeAccent(value:unknown):string {
  return typeof value==='string'&&isAccent(value)?value.toUpperCase():DEFAULT_APPEARANCE.accentColor;
}
export function fromAppearance(server:AppearanceSettings):AppearancePreference {
  return {theme:normalizeTheme(server.theme),accentColor:normalizeAccent(server.accentColor)};
}
export function displayedAppearance(preview:AppearancePreference|undefined,server:AppearanceSettings|undefined,fallback:AppearancePreference,useServer:boolean):AppearancePreference {
  return preview??(useServer&&server?fromAppearance(server):fallback);
}
export function appearanceRequest(preference:AppearancePreference,version:string):AppearanceSettings {
  return {theme:preference.theme.toUpperCase() as AppearanceSettings['theme'],accentColor:normalizeAccent(preference.accentColor),version};
}
export function readLocalAppearance(storage?:AppearanceStore):AppearancePreference {
  try {
    const stored=storage?.getItem(STORAGE_KEY);
    if(stored){
      const value=JSON.parse(stored);
      return {theme:normalizeTheme(value?.theme),accentColor:normalizeAccent(value?.accentColor)};
    }
    // Preserve the theme selected before office-wide appearance was implemented.
    return {theme:normalizeTheme(storage?.getItem('tiny-ceo-theme')),accentColor:DEFAULT_APPEARANCE.accentColor};
  }catch{return {...DEFAULT_APPEARANCE};}
}
export function writeLocalAppearance(storage:AppearanceStore|undefined,preference:AppearancePreference):void {
  try{storage?.setItem(STORAGE_KEY,JSON.stringify(preference));}catch{/* Browser may block storage; current session still works. */}
}
const rgb=(color:string)=>[1,3,5].map(i=>parseInt(color.slice(i,i+2),16));
export function mixColor(base:string,accent:string,weight:number):string {
  const a=rgb(base),b=rgb(accent);
  return '#'+a.map((v,i)=>Math.round(v*(1-weight)+b[i]*weight).toString(16).padStart(2,'0')).join('').toUpperCase();
}
const luminance=(color:string)=>{
  const [r,g,b]=rgb(color).map(c=>c/255).map(c=>c<=.04045?c/12.92:((c+.055)/1.055)**2.4);
  return .2126*r+.7152*g+.0722*b;
};
export function contrastRatio(first:string,second:string):number {
  const a=luminance(first),b=luminance(second);
  return (Math.max(a,b)+.05)/(Math.min(a,b)+.05);
}
const textOn=(color:string)=>contrastRatio(color,'#000000')>=contrastRatio(color,'#FFFFFF')?'#000000':'#FFFFFF';
export const THEME_COLORS={
  bright:{surface:'#FFFFFF',panel:'#F6F8FA',text:'#172A3C',head:'#344E63'},
  light:{surface:'#F4F6F8',panel:'#FAF9F5',text:'#203649',head:'#34495E'},
  dark:{surface:'#172A38',panel:'#263A49',text:'#E7EEF4',head:'#1A2D3C'}
} as const;
/** Keep arbitrary accent colors legible and meaningful without recoloring semantic states. */
export function appearancePalette(preference:AppearancePreference) {
  const {surface,panel,text}=THEME_COLORS[preference.theme],primary=normalizeAccent(preference.accentColor);
  const hover=mixColor(primary,luminance(primary)<.03?'#FFFFFF':'#000000',.16);
  const target=preference.theme==='dark'?'#FFFFFF':'#000000';
  let outline=primary;
  for(let step=0;step<=10;step++){
    outline=mixColor(primary,target,step/10);
    if(Math.min(contrastRatio(outline,surface),contrastRatio(outline,panel))>=3)break;
  }
  let selection:string=surface;
  for(let percent=preference.theme==='dark'?28:20;percent>=0;percent-=2){
    selection=mixColor(surface,primary,percent/100);
    if(contrastRatio(selection,text)>=4.5)break;
  }
  return {primary,hover,selection,outline,primaryForeground:textOn(primary),hoverForeground:textOn(hover)};
}
