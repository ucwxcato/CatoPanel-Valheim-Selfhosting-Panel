import { useId, type ComponentProps } from "react";

interface ButtonProps extends Omit<ComponentProps<"button">, "disabled"> {
  look?: "normal" | "primary" | "danger" | "plain";
  /** Why the action is unavailable. It stays focusable, so keyboard users can find out too. */
  unavailable?: string | undefined;
}

export function Button({ look = "normal", unavailable, className = "", onClick, type = "button", children, ...rest }: ButtonProps) {
  const reasonId = useId();
  const classes = `btn ${look === "normal" ? "" : `btn-${look}`} ${className}`.trim();
  if (unavailable === undefined) {
    return (
      <button {...rest} type={type} className={classes} onClick={onClick}>
        {children}
      </button>
    );
  }
  return (
    <span className="inline-flex flex-wrap items-center gap-x-3 gap-y-1">
      <button {...rest} type="button" className={classes} aria-disabled="true" aria-describedby={reasonId}>
        {children}
      </button>
      <span id={reasonId} className="btn-reason">
        {unavailable}
      </span>
    </span>
  );
}
