/** Format a persisted UTC timestamp for this device's locale. Older payloads may omit it. */
export function formatMessageTime(createdAt?:string,locale?:string,timeZone?:string):string|undefined {
  if(!createdAt||!createdAt.endsWith('Z'))return undefined;
  const instant=new Date(createdAt);
  if(!Number.isFinite(instant.getTime()))return undefined;
  return new Intl.DateTimeFormat(locale,{month:'short',day:'numeric',hour:'numeric',minute:'2-digit',timeZone}).format(instant);
}
