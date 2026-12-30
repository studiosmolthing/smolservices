export type Birb = {
  id: string; name: string; species: string; colour: string; state: string;
  connected: boolean; atDesk: boolean; room: string; x: number; y: number; version: string;
  chatUsed: number; emailUsed: number; chatMax: number; emailMax: number;
};
export type ChatMessage = { id: string; sender: string; body: string };
export type Ticket = {
  id: string; channel: string; chatActive: boolean; retryPaused: boolean; status: string; routingPhase: string; subject: string;
  birbId: string; offerId: string; offeredBirbId: string; version: string; messages: ChatMessage[];
};
export type Snapshot = { birbs: Birb[]; tickets: Ticket[] };
export type Channel = 'CHAT' | 'EMAIL';
export type NewTicket = {
  ticketId: string; firstMessageId: string; channel: Channel;
  customerName: string; customerEmail: string; subject: string; message: string;
};
const birbFields = 'id name species colour state connected atDesk room x y version chatUsed emailUsed chatMax emailMax';
const ticketFields = 'id channel chatActive retryPaused status routingPhase subject birbId offerId offeredBirbId version messages { id sender body }';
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
    return (await graph<{office: Snapshot}>(`query { office { birbs { ${birbFields} } tickets { ${ticketFields} } } }`, {}, signal)).office;
  },
  async recruit(birbId: string, name: string, species: string, colour: string) {
    return (await graph<{recruitBirb: Birb}>(`mutation($birbId:ID!, $name:String!, $species:String!, $colour:String!) {
      recruitBirb(birbId:$birbId, name:$name, species:$species, colour:$colour) { ${birbFields} }
    }`, {birbId, name, species, colour}, AbortSignal.timeout(15000))).recruitBirb;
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
  async close(ticket: Ticket) {
    return (await graph<{closeTicket: Ticket}>(`mutation($ticketId:ID!,$version:String!) {
      closeTicket(ticketId:$ticketId,version:$version) { ${ticketFields} }
    }`, {ticketId: ticket.id, version: ticket.version}, AbortSignal.timeout(15000))).closeTicket;
  }
};
