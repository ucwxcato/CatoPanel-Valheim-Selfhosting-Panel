import type { components } from "../api/schema";

export type ServerState = components["schemas"]["ServerState"];
export type Tone = "moss" | "ember" | "mead" | "frost" | "muted";

const CIRCLE = "M6 0a6 6 0 1 0 0 12A6 6 0 0 0 6 0z";
const UP = "M6 0l6 12H0z";
const DOWN = "M6 12L0 0h12z";
const SQUARE = "M1 1h10v10H1z";
const CROSS = "M2 0l4 4 4-4 2 2-4 4 4 4-2 2-4-4-4 4-2-2 4-4-4-4z";
const DIAMOND = "M6 0l6 6-6 6-6-6z";

/** Each state has its own word and shape as well as a colour. */
export const SERVER_STATES: Record<ServerState, { word: string; tone: Tone; shape: string }> = {
  NOT_INSTALLED: { word: "Not installed", tone: "muted", shape: SQUARE },
  INSTALLING: { word: "Installing", tone: "frost", shape: UP },
  INSTALL_FAILED: { word: "Install failed", tone: "ember", shape: CROSS },
  STOPPED: { word: "Stopped", tone: "muted", shape: SQUARE },
  STARTING: { word: "Starting", tone: "frost", shape: UP },
  RUNNING: { word: "Running", tone: "moss", shape: CIRCLE },
  STOPPING: { word: "Stopping, saving the world", tone: "frost", shape: DOWN },
  BACKOFF: { word: "Crashed, trying again soon", tone: "mead", shape: DIAMOND },
  CRASHED: { word: "Crashed", tone: "ember", shape: CROSS },
  UNKNOWN: { word: "Unknown", tone: "mead", shape: DIAMOND },
};
