export const varieties = [
  {species: 'cockatiel', colour: 'lutino', label: 'Butter yellow', name: 'Lulu'},
  {species: 'cockatiel', colour: 'grey', label: 'Pearl grey', name: 'Coco'},
  {species: 'cockatiel', colour: 'white', label: 'Snow white', name: 'Dudu'},
  {species: 'cockatiel', colour: 'light_grey', label: 'Light grey', name: 'Bibi'},
  {species: 'lovebird', colour: 'peach_mint', label: 'Peach & mint', name: 'Lovebird'},
  {species: 'lovebird', colour: 'sky_blue', label: 'Sky blue', name: 'Blue'},
  {species: 'lovebird', colour: 'yellow_green', label: 'Lime', name: 'Pip'},
  {species: 'myna', colour: 'brown', label: 'Cocoa brown', name: 'Myna'},
  {species: 'crow', colour: 'charcoal', label: 'Charcoal', name: 'Crow'},
  {species: 'pigeon', colour: 'classic', label: 'Classic city pigeon', name: 'Pigeon'},
] as const;
export const states = ['ONLINE', 'AWAY', 'OFFLINE'] as const;
export const titleCase = (str: string) => str.toLowerCase().replace(/_/g, ' ').replace(/\b\w/g, s => s.toUpperCase());
export function spriteKey(species: string, colour: string): string {
  const key = species.toLowerCase() + '_' + colour.toLowerCase().replace(/[- ]/g, '_');
  return varieties.some(v => `${v.species}_${v.colour}` === key) ? key : 'cockatiel_lutino';
}
/** Existing furniture/bird atlas fallback while the approved atlas loads. */
export function legacySpriteKey(species:string,colour:string):string {
  const key=spriteKey(species,colour);
  if(key==='cockatiel_light_grey')return 'cockatiel_grey';
  if(key==='pigeon_classic')return 'cockatiel_lutino';
  return key;
}
export type Tile = {x: number; y: number};
type Rect = Tile & {w: number; h: number};
export type RoomBlueprint = {
  roomId: string; displayName: string;
  grid: {width: number; height: number};
  objects: {id: string; asset: string; layer: string; rect: Rect; interaction?: {onClick?: string}}[];
  destinations?:{objectId:string;arrivalSlots:{tile:Tile}[]}[];
  collision: Rect[]; entrance: Tile | {tile: Tile};
};
const key = ({x, y}: Tile) => `${x},${y}`;
// BFS traverses walkable tiles and returns the shortest route, excluding the current tile.
export function findPath(start: Tile, end: Tile, grid: RoomBlueprint['grid'], collision: Rect[]): Tile[] | null {
  const blocked = new Set<string>();
  collision.forEach(r => {
    for (let x = r.x; x < r.x+r.w; x++) {
      for (let y = r.y; y < r.y+r.h; y++) blocked.add(key({x,y}));
    }
  });
  const inside = (p:Tile) => p.x >= 0 && p.x < grid.width && p.y >= 0 && p.y < grid.height;
  if (!inside(start) || !inside(end) || blocked.has(key(end))) return null;
  const queue: Tile[] = [start], parent = new Map<string, Tile | null>([[key(start), null]]);
  for (let i=0; i<queue.length; i++) {
    const p=queue[i];
    if (key(p) === key(end)) {
      const path: Tile[] = []; let at: Tile | null = p;
      while (at && key(at) !== key(start)) { path.push(at); at = parent.get(key(at)) ?? null; }
      return path.reverse();
    }
    for (const [dx,dy] of [[1,0],[-1,0],[0,1],[0,-1]]) {
      const q={x:p.x+dx,y:p.y+dy};
      if (inside(q) && !blocked.has(key(q)) && !parent.has(key(q))) {
        parent.set(key(q),p); queue.push(q);
      }
    }
  }
  return null;
}

export function walkable(tile:Tile,map:RoomBlueprint) {
  return tile.x>=0&&tile.y>=0&&tile.x<map.grid.width&&tile.y<map.grid.height&&
    !map.collision.some(r=>tile.x>=r.x&&tile.x<r.x+r.w&&tile.y>=r.y&&tile.y<r.y+r.h);
}
/** Reveal beside the capsule, never inside furniture or a blocked floor tile. */
export function recruitSpawn(map:RoomBlueprint,destination:Tile):Tile {
  const capsule=map.objects.find(object=>object.asset==='recruit_capsule')?.rect;
  const entrance='tile' in map.entrance?map.entrance.tile:map.entrance;
  const candidates:Tile[]=capsule?[
    {x:capsule.x+capsule.w,y:capsule.y+capsule.h-1},
    {x:capsule.x-1,y:capsule.y+capsule.h-1},
    {x:Math.floor(capsule.x+capsule.w/2),y:capsule.y-1},
    {x:Math.floor(capsule.x+capsule.w/2),y:capsule.y+capsule.h},
    entrance
  ]:[entrance];
  return candidates.find(tile=>walkable(tile,map)&&findPath(tile,destination,map.grid,map.collision)!==null)??destination;
}

// Presence is separate from the availability selected by the birb or a timeout rule.
export type Presence = {state: string; connected: boolean; atDesk: boolean};
export function presenceLabels(birb: Presence) {
  const laptop = birb.connected ? 'Laptop open' : 'Laptop closed · disconnected';
  const location = birb.atDesk ? 'At desk' : 'Away from desk · idle';
  return {laptop, location};
}
export function mapAvailabilityLabel(birb: Presence) {
  const details = [!birb.connected && 'DISCONNECTED', !birb.atDesk && 'IDLE'].filter(Boolean);
  return [birb.state.toUpperCase().replace(/_/g,' '), ...details].join(' · ');
}
