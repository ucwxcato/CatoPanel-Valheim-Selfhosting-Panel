import { useId, useRef, useState } from "react";
import { Button } from "./Button";

/** Text to take somewhere else. Selecting it by hand works too, where the clipboard is blocked. */
export function CopyField({ label, value, onCopied }: { label: string; value: string; onCopied?: () => void }) {
  const id = useId();
  const input = useRef<HTMLInputElement>(null);
  const [state, setState] = useState<"idle" | "copied" | "blocked">("idle");
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(value);
      setState("copied");
      onCopied?.();
    } catch {
      input.current?.select();
      setState("blocked");
    }
  };
  return (
    <div className="field w-full">
      <label className="field-label" htmlFor={id}>{label}</label>
      <div className="flex w-full flex-wrap gap-2">
        <input ref={input} id={id} className="input flex-[1_1_220px] font-mono" readOnly value={value} onFocus={(event) => event.target.select()} />
        <Button onClick={() => void copy()}>{state === "copied" ? "Copied" : "Copy"}<span className="sr-only"> {label.toLowerCase()}</span></Button>
      </div>
      {state === "blocked" && <output className="hint">Your browser blocked copying. The text is selected, so copy it yourself.</output>}
    </div>
  );
}
