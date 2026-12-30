export type CeoStatus = {enabled:boolean; ceo:boolean; publicOfficeAvailable:boolean};
export type PublicBirb = {
  id:string; name:string; species:string; colour:string; state:string;
  connected:boolean; room:string; x:number; y:number;
};
export type PublicOffice = {available:boolean; birbs:PublicBirb[]};

export function googleAuthorizationUrl(value:unknown):string|null {
  if(typeof value!=='string') return null;
  try {
    const url=new URL(value);
    if(url.protocol==='https:' && url.hostname==='accounts.google.com'
      && url.pathname==='/o/oauth2/v2/auth' && !url.username && !url.password && !url.port) return url.href;
  }catch { /* Fail closed. */ }
  return null;
}
async function request<T>(path:string,method:'GET'|'POST'='GET'):Promise<T> {
  const response=await fetch('/api/v1/ceo'+path,{
    method,credentials:'same-origin',cache:'no-store',signal:AbortSignal.timeout(12000),
    ...(method==='POST'?{headers:{'Content-Type':'application/json','X-Tiny-Request':'1'},body:'{}'}:{})
  });
  if(!response.ok) throw new Error('CEO office operation unavailable. Try again.');
  return response.json() as Promise<T>;
}
export const ceoApi={
  status:()=>request<CeoStatus>('/status'),
  view:()=>request<PublicOffice>('/office'),
  start:()=>request<{authorizationUrl:string}>('/login','POST'),
  logout:()=>request<{ok:boolean}>('/logout','POST')
};
