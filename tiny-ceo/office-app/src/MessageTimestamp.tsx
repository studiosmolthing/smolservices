import {formatMessageTime} from './message-time';
import './message-time.css';

export function MessageTimestamp({createdAt}:{createdAt?:string}) {
  const label=formatMessageTime(createdAt);
  return label?<time dateTime={createdAt} className="message-time">{label}</time>:null;
}
