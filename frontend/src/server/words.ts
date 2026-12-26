import type { Operation, ServerDetail, ServerNotice } from "../api/client";

/** What each notice from the server means for the person who reads it. */
export const NOTICES: Record<ServerNotice, { kind: "warning" | "error"; text: string }> = {
  READINESS_UNKNOWN: { kind: "warning", text: "The server has been starting for five minutes without saying that it is ready. Look at the console. It was left running." },
  STOPPED_UNEXPECTEDLY: { kind: "warning", text: "The server stopped by itself. Nobody asked for it in the panel." },
  UNSAFE_STOP: { kind: "warning", text: "The server had to be killed the last time. Changes since its last save may be lost." },
  LAUNCH_FILE_DAMAGED: { kind: "error", text: "The launch file was damaged, so the server did not start. Start it again to write a new one." },
  FILES_IN_USE: { kind: "warning", text: "The game files were being updated, so the server did not start. Start it again when that is done." },
  CROSSPLAY_LIBRARY_MISSING: { kind: "error", text: "Crossplay does not work, because the machine lacks a library it needs. Install libpulse0 and restart the server." },
  PACK_MISSING: { kind: "error", text: "BepInEx is not installed, so this server cannot start with mods." },
  GAME_UPDATED: { kind: "warning", text: "Valheim was updated since the last start. Mods may not fit the new version yet." },
  SETTING_REFUSED: { kind: "warning", text: "The game did not understand one of its settings and ignored it. Search the console for \"Could not parse\"." },
};

const STEPS: Record<string, string> = {
  downloading: "Downloading Valheim",
  "verifying install": "Checking the game files",
  "verifying update": "Checking the game files",
  validating: "Checking the game files",
  committing: "Putting the game files in place",
  preallocating: "Making room on the disk",
};

export function progressText(operation: Operation): string {
  switch (operation.phase) {
    case "PACK": return "Installing the newest BepInEx";
    case "FINISH": return "Finishing";
    case "STOPPING": return "Stopping, the world is being saved";
    case "STARTING": return "Starting";
    default: return (operation.step && STEPS[operation.step]) || (operation.kind === "INSTALL" ? "Getting Valheim from Steam" : operation.kind === "MODS" ? "Changing mods" : "Working");
  }
}

export const isActive = (server: ServerDetail) => server.operation !== undefined && server.operation.finishedAt === undefined;
/** Nothing of the game is running, so its files can change. */
export const isOff = (server: ServerDetail) => ["NOT_INSTALLED", "INSTALL_FAILED", "STOPPED", "CRASHED"].includes(server.state);

export const gigabytes = (bytes: number) => `${(bytes / 1e9).toFixed(bytes < 1e10 ? 1 : 0)} GB`;
export const percent = (value: number) => `${value.toFixed(0)}%`;

export function duration(ms: number): string {
  const minutes = Math.floor(ms / 60_000);
  if (minutes < 1) return "less than a minute";
  const parts = [[Math.floor(minutes / 1440), "day"], [Math.floor(minutes / 60) % 24, "hour"], [minutes % 60, "minute"]] as const;
  return parts.filter(([count]) => count > 0).slice(0, 2).map(([count, word]) => `${count} ${word}${count === 1 ? "" : "s"}`).join(" ");
}
