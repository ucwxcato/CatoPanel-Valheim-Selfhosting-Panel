import { useEffect, useState, useSyncExternalStore } from "react";
import { openStream } from "./stream";
import { queryClient } from "./session";

const onVisibility = (changed: () => void) => {
  document.addEventListener("visibilitychange", changed);
  return () => document.removeEventListener("visibilitychange", changed);
};

/**
 * Without HTTP/2 a browser allows six connections to one site, over all its tabs. A few forgotten tabs with
 * streams would block the panel, so tabs in the background have none.
 */
export const useVisible = () => useSyncExternalStore(onVisibility, () => document.visibilityState === "visible");

/** A refused stream: signed out, access removed or server deleted. The normal requests find out which. */
export const accessMayHaveChanged = () => void Promise.all(["me", "server"].map((key) => queryClient.invalidateQueries({ queryKey: [key] })));

type Handlers = Record<string, (data: unknown) => void>;

/** Follows a stream while the page is visible. Returns false while the connection is lost. Keep [handlers] stable. */
export function useEvents(url: string, handlers: Handlers): boolean {
  const visible = useVisible();
  const [connected, setConnected] = useState(true);
  useEffect(() => {
    if (!visible) return;
    return openStream(() => url, Object.keys(handlers), {
      onEvent: (name, data) => handlers[name]?.(data),
      onOpen: () => setConnected(true),
      onLost: () => setConnected(false),
      onRefused: accessMayHaveChanged,
    });
  }, [url, handlers, visible]);
  return connected;
}
