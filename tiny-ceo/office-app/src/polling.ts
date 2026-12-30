/** Only poll the backend when someone can see the office and a connection is available. */
export const shouldPoll = (hidden:boolean, online:boolean) => !hidden && online;
export function pollDelay(failures:number):number {
  if (failures <= 0) return 1000;
  // Respect the ingress 10s retry window; avoid bursts while a service recovers.
  return Math.min(30_000, 10_000 * 2 ** Math.min(failures - 1, 2));
}
