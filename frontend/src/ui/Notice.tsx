import type { ReactNode } from "react";

interface NoticeProps {
  kind: "warning" | "error" | "tip";
  children: ReactNode;
  action?: ReactNode;
}

const KINDS = {
  warning: { word: "Warning", tone: "tone-mead", look: "" },
  error: { word: "Error", tone: "tone-ember", look: "notice-bad" },
  tip: { word: "Tip", tone: "tone-frost", look: "notice-tip" },
};

export function Notice({ kind, children, action }: NoticeProps) {
  const { word, tone, look } = KINDS[kind];
  return (
    <div className={`notice ${look}`} role={kind === "error" ? "alert" : kind === "warning" ? "status" : undefined}>
      <div>
        <strong className={tone}>{word}: </strong>
        {children}
      </div>
      {action}
    </div>
  );
}
