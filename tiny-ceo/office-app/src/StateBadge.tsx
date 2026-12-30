import {titleCase} from './model';
import {safeColour} from './settings-model';
import type {StateDefinition} from './api';
export function StateBadge({state,definition}:{state:string;definition?:StateDefinition}) {
  const core=['ONLINE','AWAY','OFFLINE'].includes(state.toUpperCase());
  return <span className={`status ${core?state.toLowerCase():'custom-status'}`} style={!core&&definition?{borderColor:safeColour(definition.colour)}:undefined}>
    {!core&&definition&&<span className="state-swatch" style={{backgroundColor:safeColour(definition.colour)}} aria-hidden="true"/>}
    {titleCase(state)}
  </span>;
}
