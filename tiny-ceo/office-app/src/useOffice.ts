import {useCallback,useEffect,useRef,useState} from 'react';
import {api,type Snapshot} from './api';
import {pollDelay,shouldPoll} from './polling';
const errorText=(error:unknown)=>error instanceof Error ? error.message : 'Something went wrong. Please try again.';
export function useOffice() {
  const [snapshot,setSnapshot]=useState<Snapshot>();
  const [connection,setConnection]=useState<'connecting'|'ready'|'offline'>('connecting');
  const [error,setError]=useState('');
  const [busy,setBusy]=useState(false);
  const [attempt,setAttempt]=useState(0);
  const generation=useRef(0), inFlight=useRef(false), mounted=useRef(true);
  const refresh=useCallback(async():Promise<boolean>=>{
    const current=++generation.current;
    try {
      const result=await api.snapshot(AbortSignal.timeout(8000));
      if(mounted.current && current===generation.current){setSnapshot(result);setConnection('ready');}
      return true;
    }catch(error){
      if(mounted.current && current===generation.current){setConnection('offline');setError(errorText(error));}
      return false;
    }
  },[]);
  useEffect(()=>{
    mounted.current=true;
    let cancelled=false,timer:ReturnType<typeof setTimeout>|undefined;
    let initialized=false,polling=false,wakePending=false,networkIssue=false,failures=0;
    const active=()=>!cancelled&&shouldPoll(document.hidden,navigator.onLine);
    function clearTimer(){if(timer!==undefined){clearTimeout(timer);timer=undefined;}}
    function schedule(delay:number){
      clearTimer();
      if(active())timer=setTimeout(()=>void tick(),delay);
    }
    async function tick(){
      timer=undefined;
      if(!active())return;
      if(polling){wakePending=true;return;}
      if(inFlight.current){schedule(1000);return;}
      polling=true;
      try {
        if(!initialized){
          setConnection('connecting');
          await api.init();
          if(cancelled)return;
          initialized=true;
          if(!active())return;
        }
        if(await refresh()){
          failures=0;
          if(networkIssue){setError('');networkIssue=false;}
        }else{failures=Math.min(failures+1,3);networkIssue=true;}
      }catch(error){
        if(!cancelled){
          failures=Math.min(failures+1,3);networkIssue=true;
          setConnection('offline');setError(errorText(error));
        }
      }finally{
        polling=false;
        if(active()){
          const delay=wakePending&&failures===0?0:pollDelay(failures);
          wakePending=false;
          schedule(delay);
        }
      }
    }
    const pause=()=>{
      clearTimer();
      if(!navigator.onLine){
        networkIssue=true;generation.current++;
        setConnection('offline');
        setError('No network connection. The office will reconnect when you are online.');
      }
    };
    const wake=()=>{
      if(!active()){pause();return;}
      // Visibility/online changes do not bypass an existing failure backoff.
      if(polling){wakePending=true;return;}
      if(timer===undefined)schedule(failures===0?0:pollDelay(failures));
    };
    const visibility=()=>document.hidden?pause():wake();
    document.addEventListener('visibilitychange',visibility);
    window.addEventListener('online',wake);
    window.addEventListener('offline',pause);
    setConnection(navigator.onLine?'connecting':'offline');setError('');
    wake();
    return ()=>{
      cancelled=true;mounted.current=false;generation.current++;clearTimer();
      document.removeEventListener('visibilitychange',visibility);
      window.removeEventListener('online',wake);
      window.removeEventListener('offline',pause);
    };
  },[attempt,refresh]);
  const mutate=useCallback(async<T,>(action:()=>Promise<T>):Promise<T|undefined>=>{
    if(inFlight.current||!navigator.onLine)return;
    inFlight.current=true;generation.current++;setBusy(true);setError('');
    try {
      const result=await action();
      if(shouldPoll(document.hidden,navigator.onLine))await refresh();
      return result;
    }catch(error){
      setError(errorText(error));
      if(shouldPoll(document.hidden,navigator.onLine))await refresh();
      return undefined;
    }finally{inFlight.current=false;setBusy(false);}
  },[refresh]);
  return {snapshot,connection,error,busy,mutate,reconnect:()=>setAttempt(p=>p+1),clearError:()=>setError('')};
}
