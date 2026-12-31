/** Leaves the app for another address. Kept apart because a test browser cannot follow it. */
export function openAddress(address: string) {
  window.location.assign(address);
}
