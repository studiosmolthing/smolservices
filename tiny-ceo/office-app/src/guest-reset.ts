export type GuestResetResult={kind:'reload'}|{kind:'rejected';message:string};

// Never retry an ambiguous response: the server may have committed the reset.
export async function resetGuestOffice():Promise<GuestResetResult>{
  let response:Response;
  try {
    response=await fetch('/api/v1/guest-sessions/reset',{
      method:'POST',credentials:'same-origin',cache:'no-store',
      headers:{'Content-Type':'application/json','X-Tiny-Request':'1'},
      body:JSON.stringify({confirm:true}),signal:AbortSignal.timeout(15000)
    });
  }catch{return {kind:'reload'};}
  if(response.ok||response.status===401||response.status>=500)return {kind:'reload'};
  if(response.status===429)return {kind:'rejected',message:'Reset limit reached or the office is busy. A public account can reset its office only once.'};
  if(response.status===403)return {kind:'rejected',message:'Only a public demo office can be reset. Your CEO office is protected.'};
  if(response.status===409)return {kind:'reload'};
  return {kind:'rejected',message:'The reset request was rejected. Your office was not reset.'};
}
