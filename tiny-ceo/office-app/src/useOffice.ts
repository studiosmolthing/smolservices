import {useCallback,useEffect,useRef,useState} from 'react';
import {api,type Snapshot} from './api';
const errorText=(error:unknown)=>error instanceof Error ? error.message : 'Something went wrong. Please try again.';
export function useOffice() {
  const [snapshot,setSnapshot]=useState<Snapshot>();
  const [connection,setConnection]=useState<'connecting'|'ready'|'offline'>('connecting');
  const [error,setError]=useState('');
  const [busy,setBusy]=useState(false);
  const [attempt,setAttempt]=useState(0);
  const generation=useRef(0), inFlight=useRef(false), mounted=useRef(true);
  const refresh=useCallback(async()=>{
    const current=++generation.current;
    try {
      const result=await api.snapshot(AbortSignal.timeout(8000));
      if(mounted.current && current===generation.current){setSnapshot(result);setConnection('ready');}
    }catch(error){
      if(mounted.current && current===generation.current){setConnection('offline');setError(errorText(error));}
    }
  },[]);
  useEffect(()=>{
    mounted.current=true;
    let cancelled=false,timer:ReturnType<typeof setTimeout>|undefined;
    const tick=async()=>{
      if(cancelled)return;
      if(!inFlight.current) await refresh();
      if(!cancelled) timer=setTimeout(tick,1000);
    };
    async function start(){
      setConnection('connecting');setError('');
      try {
        await api.init();
        if(!cancelled) await tick();
      }catch(error){
        if(!cancelled){setConnection('offline');setError(errorText(error));}
      }
    }
    void start();
    return ()=>{cancelled=true;mounted.current=false;generation.current++;if(timer)clearTimeout(timer);};
  },[attempt,refresh]);
  const mutate=useCallback(async<T,>(action:()=>Promise<T>):Promise<T|undefined>=>{
    if(inFlight.current)return;
    inFlight.current=true;generation.current++;setBusy(true);setError('');
    try {
      const result=await action();
      await refresh();
      return result;
    }catch(error){
      setError(errorText(error));await refresh();return undefined;
    }finally{inFlight.current=false;setBusy(false);}
  },[refresh]);
  return {snapshot,connection,error,busy,mutate,reconnect:()=>setAttempt(p=>p+1),clearError:()=>setError('')};
}
