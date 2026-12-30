/** Tab-scoped, untrusted pointer only. Never persist private messages or bearer tokens. */
export const CUSTOMER_TICKET_KEY='tiny-ceo.customer-ticket';
const UUID=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
type HintStorage=Pick<Storage,'getItem'|'setItem'|'removeItem'>;
function tabStorage():HintStorage|undefined {
  try{return window.sessionStorage;}catch{return undefined;}
}
export function readTicketHint(storage:HintStorage|undefined=tabStorage()):string|undefined {
  try{const value=storage?.getItem(CUSTOMER_TICKET_KEY);return value&&UUID.test(value)?value:undefined;}
  catch{return undefined;}
}
export function saveTicketHint(id:string,storage:HintStorage|undefined=tabStorage()):void {
  if(!UUID.test(id))return;
  try{storage?.setItem(CUSTOMER_TICKET_KEY,id);}catch{/* Storage may be disabled. */}
}
export function clearTicketHint(storage:HintStorage|undefined=tabStorage()):void {
  try{storage?.removeItem(CUSTOMER_TICKET_KEY);}catch{/* Storage may be disabled. */}
}
