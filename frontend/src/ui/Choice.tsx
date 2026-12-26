import { useId } from "react";

interface ChoiceProps<T extends string> {
  label: string;
  /** For when the label is already visible next to it. */
  labelHidden?: boolean;
  value: T;
  options: readonly (readonly [T, string])[];
  onChange: (value: T) => void;
  /** Fills the chosen part, for a value that someone set on purpose. */
  strong?: boolean;
  error?: string | undefined;
}

/** One of a few, all visible. */
export function Choice<T extends string>({ label, labelHidden = false, value, options, onChange, strong = false, error }: ChoiceProps<T>) {
  const id = useId();
  return (
    <fieldset className="field" aria-describedby={error && `${id}-error`}>
      <legend className={labelHidden ? "sr-only" : "field-label mb-1"}>{label}</legend>
      <div className={strong ? "seg seg-strong" : "seg"}>
        {options.map(([option, text]) => (
          <label key={option}>
            <input type="radio" name={id} checked={option === value} onChange={() => onChange(option)} />
            {text}
          </label>
        ))}
      </div>
      {error && <p id={`${id}-error`} className="field-error" role="alert">{error}</p>}
    </fieldset>
  );
}
