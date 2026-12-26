/// <reference lib="webworker" />
import type { ConsoleLines } from "../api/client";
import { openStream } from "../app/stream";
import { toRow, type Row } from "./lines";

export type FromWorker = { kind: "rows"; rows: Row[] } | { kind: "open" | "lost" | "refused" };
export interface ToWorker {
  url: string;
  /** The last line the page has. */
  after: string | null;
}

// Its own thread, so a mod that floods the log cannot make the page's buttons slow.
let waiting: Row[] = [];
let last: string | null = null;
let gaps = 0;
// The rule is about windows. A worker has no target origin.
// oxlint-disable-next-line unicorn/require-post-message-target-origin
const post = (message: FromWorker) => self.postMessage(message);

setInterval(() => {
  if (waiting.length === 0) return;
  post({ kind: "rows", rows: waiting });
  waiting = [];
}, 100);

self.addEventListener("message", (event: MessageEvent<ToWorker>) => {
  const { url, after } = event.data;
  last = after;
  openStream(() => (last === null ? url : `${url}&after=${encodeURIComponent(last)}`), ["lines", "gap"], {
    onEvent: (name, data) => {
      if (name === "gap") {
        waiting.push({ key: `gap-${Date.now()}-${++gaps}`, at: Date.now(), source: "panel", level: "WARNING", spans: [{ text: "Some lines are missing here." }], text: "Some lines are missing here." });
        return;
      }
      const { lines } = data as ConsoleLines;
      waiting.push(...lines.map(toRow));
      last = lines.at(-1)?.cursor ?? last;
    },
    onOpen: () => post({ kind: "open" }),
    onLost: () => post({ kind: "lost" }),
    onRefused: () => post({ kind: "refused" }),
  });
});
