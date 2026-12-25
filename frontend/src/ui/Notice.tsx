import type { ReactNode } from "react";

interface NoticeProps {
  kind: "warning" | "error";
  children: ReactNode;
  action?: ReactNode;
}

export function Notice({ kind, children, action }: NoticeProps) {
  return (
    <div className={`notice ${kind === "error" ? "notice-bad" : ""}`} role={kind === "error" ? "alert" : "status"}>
      <div>
        <strong className={kind === "error" ? "tone-ember" : "tone-mead"}>{kind === "error" ? "Error: " : "Warning: "}</strong>
        {children}
      </div>
      {action}
    </div>
  );
}
