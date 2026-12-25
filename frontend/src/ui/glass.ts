const KEY = "catopanel.solid";

export function isGlassOn(): boolean {
  return !document.documentElement.classList.contains("solid");
}

export function setGlass(on: boolean): void {
  document.documentElement.classList.toggle("solid", !on);
  try {
    if (on) localStorage.removeItem(KEY);
    else localStorage.setItem(KEY, "1");
  } catch {
    // Storage can be blocked. The choice then lasts until the page is reloaded.
  }
}

export function restoreGlass(): void {
  try {
    if (localStorage.getItem(KEY)) setGlass(false);
  } catch {
    // Glass is the default.
  }
}
