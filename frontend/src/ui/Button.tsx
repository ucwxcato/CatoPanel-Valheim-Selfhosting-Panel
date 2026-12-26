import { useId, type ComponentProps } from "react";

interface ButtonProps extends Omit<ComponentProps<"button">, "disabled"> {
  look?: "normal" | "primary" | "danger" | "plain";
  /** Why the action is unavailable, or empty when text nearby says so. It stays focusable, so keyboard users can find out too. */
  unavailable?: string | undefined;
  /** A request is running. It keeps its focus and ignores more clicks. */
  busy?: boolean;
}

export function Button({ look = "normal", unavailable, busy = false, className = "", onClick, type = "button", children, ...rest }: ButtonProps) {
  const reasonId = useId();
  const classes = `btn ${look === "normal" ? "" : `btn-${look}`} ${className}`.trim();
  if (unavailable === undefined) {
    return (
      <button {...rest} type={type} className={classes} onClick={busy ? undefined : onClick} aria-busy={busy || undefined}>
        {children}
      </button>
    );
  }
  return (
    <span className="inline-flex flex-wrap items-center gap-x-3 gap-y-1">
      <button {...rest} type="button" className={classes} aria-disabled="true" aria-describedby={unavailable ? reasonId : undefined}>
        {children}
      </button>
      {unavailable && <span id={reasonId} className="btn-reason">{unavailable}</span>}
    </span>
  );
}
