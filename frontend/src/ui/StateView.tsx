import type { ReactNode } from "react";

interface StateViewProps {
  kind: "loading" | "empty" | "error" | "denied";
  title: string;
  children?: ReactNode;
  action?: ReactNode;
}

/** What a list or page shows when it has nothing to list. Every screen needs all four kinds. */
export function StateView({ kind, title, children, action }: StateViewProps) {
  return (
    <div className="stateview" role={kind === "error" ? "alert" : "status"} aria-busy={kind === "loading" || undefined}>
      <h3 className={kind === "error" ? "tone-ember" : undefined}>{title}</h3>
      {children && <p className="tone-muted">{children}</p>}
      {action}
    </div>
  );
}
