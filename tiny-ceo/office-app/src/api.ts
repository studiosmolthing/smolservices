export type Birb = {
  id: string; name: string; species: string; colour: string; state: string;
  connected: boolean; atDesk: boolean; idleDueAt?:string; disconnectDueAt?:string; room: string; x: number; y: number; version: string;
  chatUsed: number; emailUsed: number; chatMax: number; emailMax: number;
};
export type BirbRemoval = {id:string;version:string};
export type ChatMessage = { id: string; sender: string; senderName:string; body: string; createdAt?: string };
export type Ticket = {
  id: string; channel: string; chatActive: boolean; retryPaused:boolean; status: string; routingPhase: string; subject: string;
  birbId: string; assigneeName:string; offerId: string; offeredBirbId: string; version: string; messages: ChatMessage[];
};
export type StateDefinition = {
  id: string; name: string; colour: string; core: boolean;
  chatEligible: boolean; emailEligible: boolean; destination: string; version: string;
};
export type StateInput = Pick<StateDefinition,'id'|'name'|'colour'|'chatEligible'|'emailEligible'|'destination'>;
export type EndChatMode = 'CLOSE' | 'CONVERT';
export type PolicySettings = {
  chatLimit: number; emailLimit: number; idleSeconds: number; disconnectSeconds: number;
  idleStateId: string; disconnectStateId: string; convertEnabled:boolean; endChatMode:EndChatMode; version: string;
};
export type AppearanceSettings = {theme:'LIGHT'|'BRIGHT'|'DARK';accentColor:string;version:string};
export type OfficeSettings = {states: StateDefinition[]; policies: PolicySettings; appearance:AppearanceSettings};
export type Snapshot = { birbs: Birb[]; tickets: Ticket[]; settings: OfficeSettings };
export type Channel = 'CHAT' | 'EMAIL';
export type NewTicket = {
  ticketId: string; firstMessageId: string; channel: Channel;
  customerName: string; customerEmail: string; subject: string; message: string;
};
const birbFields = 'id name species colour state connected atDesk idleDueAt disconnectDueAt room x y version chatUsed emailUsed chatMax emailMax';
const stateFields = 'id name colour core chatEligible emailEligible destination version';
const policyFields = 'chatLimit emailLimit idleSeconds disconnectSeconds idleStateId disconnectStateId convertEnabled endChatMode version';
const appearanceFields = 'theme accentColor version';
const settingsFields = `states { ${stateFields} } policies { ${policyFields} } appearance { ${appearanceFields} }`;
const ticketFields = 'id channel chatActive retryPaused status routingPhase subject birbId assigneeName offerId offeredBirbId version messages { id sender senderName body createdAt }';
async function post(path: string, body: unknown, signal?: AbortSignal) {
  const response = await fetch(path, {
    method: 'POST', credentials: 'same-origin', cache: 'no-store',
    headers: { 'Content-Type': 'application/json', 'X-Tiny-Request': '1' },
    body: JSON.stringify(body), signal
  });
  if (response.status === 429) throw new Error('The office is busy. Please wait a moment and try again.');
  if (!response.ok) throw new Error(`Office service unavailable (HTTP ${response.status}). Please try again.`);
  return response;
}
async function graph<T>(query: string, variables: Record<string, unknown> = {}, signal?: AbortSignal): Promise<T> {
  const response = await post('/graphql', { query, variables }, signal);
  const result = await response.json();
  if (result.errors?.length) throw new Error(result.errors[0].message || 'The office could not complete that action.');
  if (!result.data) throw new Error('The office returned no data.');
  return result.data;
}
export const api = {
  async init() { await post('/api/v1/guest-sessions', {}, AbortSignal.timeout(12000)); },
  async initCustomer() { await post('/api/v1/customer-sessions', {}, AbortSignal.timeout(12000)); },
  async snapshot(signal?: AbortSignal) {
    return (await graph<{office: Snapshot}>(`query { office { birbs { ${birbFields} } tickets { ${ticketFields} } settings { ${settingsFields} } } }`, {}, signal)).office;
  },
  async recruit(birbId: string, name: string, species: string, colour: string) {
    return (await graph<{recruitBirb: Birb}>(`mutation($birbId:ID!, $name:String!, $species:String!, $colour:String!) {
      recruitBirb(birbId:$birbId, name:$name, species:$species, colour:$colour) { ${birbFields} }
    }`, {birbId, name, species, colour}, AbortSignal.timeout(15000))).recruitBirb;
  },
  async editBirb(birb: Birb,name:string,species:string,colour:string) {
    return (await graph<{editBirb: Birb}>(`mutation($birbId:ID!,$name:String!,$species:String!,$colour:String!,$version:String!) {
      editBirb(birbId:$birbId,name:$name,species:$species,colour:$colour,version:$version) { ${birbFields} }
    }`, {birbId:birb.id,name,species,colour,version:birb.version}, AbortSignal.timeout(15000))).editBirb;
  },
  async removeBirb(birb: Birb) {
    return (await graph<{removeBirb: BirbRemoval}>(`mutation($birbId:ID!,$version:String!) {
      removeBirb(birbId:$birbId,version:$version) { id version }
    }`, {birbId:birb.id,version:birb.version}, AbortSignal.timeout(15000))).removeBirb;
  },
  async changeState(birb: Birb, state: string) {
    return (await graph<{changeBirbState: Birb}>(`mutation($birbId:ID!,$state:String!,$version:String!) {
      changeBirbState(birbId:$birbId,state:$state,version:$version) { ${birbFields} }
    }`, {birbId: birb.id, state, version: birb.version}, AbortSignal.timeout(15000))).changeBirbState;
  },
  async setLaptopConnection(birb: Birb, connected: boolean) {
    return (await graph<{setLaptopConnection: Birb}>(`mutation($birbId:ID!,$connected:Boolean!,$version:String!) {
      setLaptopConnection(birbId:$birbId,connected:$connected,version:$version) { ${birbFields} }
    }`, {birbId: birb.id, connected, version: birb.version}, AbortSignal.timeout(15000))).setLaptopConnection;
  },
  async setAtDesk(birb: Birb, atDesk: boolean) {
    return (await graph<{setAtDesk: Birb}>(`mutation($birbId:ID!,$atDesk:Boolean!,$version:String!) {
      setAtDesk(birbId:$birbId,atDesk:$atDesk,version:$version) { ${birbFields} }
    }`, {birbId: birb.id, atDesk, version: birb.version}, AbortSignal.timeout(15000))).setAtDesk;
  },
  async createState(input: StateInput) {
    const {id,...fields}=input;
    return (await graph<{createState: StateDefinition}>(`mutation($stateId:ID!,$name:String!,$colour:String!,$chatEligible:Boolean!,$emailEligible:Boolean!,$destination:String!) {
      createState(stateId:$stateId,name:$name,colour:$colour,chatEligible:$chatEligible,emailEligible:$emailEligible,destination:$destination) { ${stateFields} }
    }`, {stateId:id,...fields}, AbortSignal.timeout(15000))).createState;
  },
  async updateState(input: StateInput & {version:string}) {
    const {id,...fields}=input;
    return (await graph<{updateState: StateDefinition}>(`mutation($stateId:ID!,$name:String!,$colour:String!,$chatEligible:Boolean!,$emailEligible:Boolean!,$destination:String!,$version:String!) {
      updateState(stateId:$stateId,name:$name,colour:$colour,chatEligible:$chatEligible,emailEligible:$emailEligible,destination:$destination,version:$version) { ${stateFields} }
    }`, {stateId:id,...fields}, AbortSignal.timeout(15000))).updateState;
  },
  async deleteState(state: StateDefinition) {
    return (await graph<{deleteState: OfficeSettings}>(`mutation($stateId:ID!,$version:String!) {
      deleteState(stateId:$stateId,version:$version) { ${settingsFields} }
    }`, {stateId:state.id,version:state.version}, AbortSignal.timeout(15000))).deleteState;
  },
  async updateAppearance(input:AppearanceSettings) {
    return (await graph<{updateAppearance:AppearanceSettings}>(`mutation($theme:String!,$accentColor:String!,$version:String!) {
      updateAppearance(theme:$theme,accentColor:$accentColor,version:$version) { ${appearanceFields} }
    }`,input,AbortSignal.timeout(15000))).updateAppearance;
  },
  async updatePolicies(input: PolicySettings) {
    return (await graph<{updatePolicies: PolicySettings}>(`mutation($chatLimit:Int!,$emailLimit:Int!,$idleSeconds:Int!,$disconnectSeconds:Int!,$idleStateId:String!,$disconnectStateId:String!,$version:String!,$convertEnabled:Boolean,$endChatMode:String) {
      updatePolicies(chatLimit:$chatLimit,emailLimit:$emailLimit,idleSeconds:$idleSeconds,disconnectSeconds:$disconnectSeconds,idleStateId:$idleStateId,disconnectStateId:$disconnectStateId,version:$version,convertEnabled:$convertEnabled,endChatMode:$endChatMode) { ${policyFields} }
    }`, input, AbortSignal.timeout(15000))).updatePolicies;
  },
  async customerTicket(ticketId:string):Promise<Ticket|null> {
    return (await graph<{customerTicket:Ticket|null}>(`query($ticketId:ID!) {
      customerTicket(ticketId:$ticketId) { ${ticketFields} }
    }`,{ticketId},AbortSignal.timeout(15000))).customerTicket;
  },
  async createTicket(input: NewTicket) {
    return (await graph<{createTicket: Ticket}>(`mutation($ticketId:ID!,$firstMessageId:ID!,$channel:String!,$customerName:String!,$customerEmail:String!,$subject:String!,$message:String!) {
      createTicket(ticketId:$ticketId,firstMessageId:$firstMessageId,channel:$channel,customerName:$customerName,customerEmail:$customerEmail,subject:$subject,message:$message) { ${ticketFields} }
    }`, input, AbortSignal.timeout(15000))).createTicket;
  },
  async acceptOffer(ticket: Ticket) {
    return (await graph<{acceptOffer: Ticket}>(`mutation($ticketId:ID!,$offerId:ID!,$version:String!) {
      acceptOffer(ticketId:$ticketId,offerId:$offerId,version:$version) { ${ticketFields} }
    }`, {ticketId: ticket.id, offerId: ticket.offerId, version: ticket.version}, AbortSignal.timeout(15000))).acceptOffer;
  },
  async reply(ticket: Ticket, messageId: string, body: string) {
    return (await graph<{reply: Ticket}>(`mutation($ticketId:ID!,$messageId:ID!,$birbId:ID!,$body:String!) {
      reply(ticketId:$ticketId,messageId:$messageId,birbId:$birbId,body:$body) { ${ticketFields} }
    }`, {ticketId: ticket.id, messageId, birbId: ticket.birbId, body}, AbortSignal.timeout(15000))).reply;
  },
  async customerReply(ticket: Ticket,messageId:string,body:string) {
    return (await graph<{customerReply: Ticket}>(`mutation($ticketId:ID!,$messageId:ID!,$body:String!) {
      customerReply(ticketId:$ticketId,messageId:$messageId,body:$body) { ${ticketFields} }
    }`, {ticketId:ticket.id,messageId,body}, AbortSignal.timeout(15000))).customerReply;
  },
  async endChat(ticket: Ticket,expectedPolicyVersion:string) {
    return (await graph<{endChat: Ticket}>(`mutation($ticketId:ID!,$version:String!,$expectedPolicyVersion:String!) {
      endChat(ticketId:$ticketId,version:$version,expectedPolicyVersion:$expectedPolicyVersion) { ${ticketFields} }
    }`, {ticketId:ticket.id,version:ticket.version,expectedPolicyVersion}, AbortSignal.timeout(15000))).endChat;
  },
  async convertTicket(ticket: Ticket) {
    return (await graph<{convertTicket: Ticket}>(`mutation($ticketId:ID!,$version:String!) {
      convertTicket(ticketId:$ticketId,version:$version) { ${ticketFields} }
    }`, {ticketId:ticket.id,version:ticket.version}, AbortSignal.timeout(15000))).convertTicket;
  },
  async changeTicketStatus(ticket: Ticket,status:'OPEN'|'PENDING') {
    return (await graph<{changeTicketStatus: Ticket}>(`mutation($ticketId:ID!,$status:String!,$version:String!) {
      changeTicketStatus(ticketId:$ticketId,status:$status,version:$version) { ${ticketFields} }
    }`, {ticketId:ticket.id,status,version:ticket.version}, AbortSignal.timeout(15000))).changeTicketStatus;
  },
  async close(ticket: Ticket) {
    return (await graph<{closeTicket: Ticket}>(`mutation($ticketId:ID!,$version:String!) {
      closeTicket(ticketId:$ticketId,version:$version) { ${ticketFields} }
    }`, {ticketId: ticket.id, version: ticket.version}, AbortSignal.timeout(15000))).closeTicket;
  }
};
