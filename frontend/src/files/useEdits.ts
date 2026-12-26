import { useQueryClient } from "@tanstack/react-query";
import { useEffect, useState } from "react";

/** Edits that exist only in this browser. They outlive a look at another page, and end with signing out. */
export function useEdits<T>(...key: string[]): [T | null, (edits: T | null) => void] {
  const client = useQueryClient();
  const queryKey = ["edits", ...key];
  const [edits, setEdits] = useState<T | null>(() => client.getQueryData<T | null>(queryKey) ?? null);
  return [edits, (next) => {
    setEdits(next);
    client.setQueryDefaults(["edits"], { gcTime: Infinity });
    client.setQueryData(queryKey, next);
  }];
}

/** The browser asks before it closes or reloads the page. */
export function useLeaveWarning(unsaved: boolean): void {
  useEffect(() => {
    if (!unsaved) return;
    const ask = (event: BeforeUnloadEvent) => event.preventDefault();
    window.addEventListener("beforeunload", ask);
    return () => window.removeEventListener("beforeunload", ask);
  }, [unsaved]);
}
