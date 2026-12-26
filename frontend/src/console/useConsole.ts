import { useCallback, useEffect, useRef, useState } from "react";
import { accessMayHaveChanged, useVisible } from "../app/live";
import type { FromWorker, ToWorker } from "./console.worker";
import { append, type Row } from "./lines";

/** The lines of one log. Give the component a new key to follow another one. */
export function useConsole(serverId: string, source: "server" | "steamcmd") {
  const visible = useVisible();
  const [rows, setRows] = useState<Row[]>([]);
  const [status, setStatus] = useState<"loading" | "open" | "lost">("loading");
  const last = useRef<string | null>(null);
  const following = useRef(true);

  useEffect(() => {
    if (!visible) return;
    const worker = new Worker(new URL("./console.worker.ts", import.meta.url), { type: "module" });
    worker.addEventListener("message", ({ data }: MessageEvent<FromWorker>) => {
      if (data.kind === "rows") {
        last.current = data.rows.findLast((row) => !row.key.startsWith("gap"))?.key ?? last.current;
        setRows((old) => append(old, data.rows, following.current));
      } else if (data.kind === "refused") accessMayHaveChanged();
      else setStatus(data.kind);
    });
    const url = `/api/v1/servers/${encodeURIComponent(serverId)}/console/stream?source=${source}`;
    // oxlint-disable-next-line unicorn/require-post-message-target-origin
    worker.postMessage({ url, after: last.current } satisfies ToWorker);
    return () => worker.terminate();
  }, [serverId, source, visible]);

  return { rows, status, following, clear: useCallback(() => setRows([]), []) };
}
