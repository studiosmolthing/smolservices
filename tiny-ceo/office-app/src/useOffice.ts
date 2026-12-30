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
    let socket:WebSocket|undefined, reconnectTimer:ReturnType<typeof setTimeout>|undefined;
    let retryMs=1000, invalidationPending=false;
    const active=()=>!cancelled&&shouldPoll(document.hidden,navigator.onLine);
    function clearTimer(){if(timer!==undefined){clearTimeout(timer);timer=undefined;}}
    function schedule(delay:number){
      clearTimer();
      if(active())timer=setTimeout(()=>void tick(),delay);
    }
    const canConnect=()=>active()&&initialized&&failures===0;
    const fallbackDelay=()=>failures===0&&socket&&socket.readyState===WebSocket.OPEN?5000:pollDelay(failures);
    function stopSocket(){
      if(reconnectTimer!==undefined){clearTimeout(reconnectTimer);reconnectTimer=undefined;}
      const previous=socket;socket=undefined;
      previous?.close();
    }
    function invalidate(){
      if(!canConnect()||inFlight.current)return;
      if(polling){wakePending=true;return;}
      if(invalidationPending)return;
      invalidationPending=true;
      schedule(150);
    }
    function retrySocket(){
      if(!canConnect()||reconnectTimer!==undefined)return;
      reconnectTimer=setTimeout(()=>{
        reconnectTimer=undefined;connectSocket();
      },retryMs);
      retryMs=Math.min(60000,retryMs*2);
    }
    function connectSocket(){
      if(!canConnect()||socket||reconnectTimer!==undefined||typeof WebSocket==='undefined')return;
      try {
        const url=new URL('/events',window.location.href);
        url.protocol=url.protocol==='https:'?'wss:':'ws:';
        const next=new WebSocket(url);
        socket=next;
        next.onopen=()=>{
          if(socket!==next||!canConnect()){next.close();return;}
          retryMs=1000;invalidate();
        };
        next.onmessage=event=>{
          if(socket===next&&event.data==='{"type":"office_changed"}')invalidate();
        };
        next.onclose=()=>{
          if(socket!==next)return;
          socket=undefined;
          if(canConnect()){
            if(!polling&&!invalidationPending&&timer!==undefined)schedule(pollDelay(0));
            retrySocket();
          }
        };
        next.onerror=()=>next.close();
      }catch{retrySocket();}
    }
    async function tick(){
      timer=undefined;invalidationPending=false;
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
          connectSocket();
          if(networkIssue){setError('');networkIssue=false;}
        }else{failures=Math.min(failures+1,3);networkIssue=true;}
      }catch(error){
        if(!cancelled){
          failures=Math.min(failures+1,3);networkIssue=true;
          setConnection('offline');setError(errorText(error));
        }
      }finally{
        polling=false;
        if(failures>0)stopSocket();
        if(active()){
          const delay=wakePending&&failures===0?0:fallbackDelay();
          wakePending=false;
          schedule(delay);
        }
      }
    }
    const pause=()=>{
      clearTimer();invalidationPending=false;stopSocket();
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
      cancelled=true;mounted.current=false;generation.current++;clearTimer();stopSocket();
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
