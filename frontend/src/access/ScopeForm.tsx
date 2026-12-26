import type { Scope } from "../api/client";
import { roleName, SERVER_SCOPES, type Preset } from "./scopes";

interface ScopeFormProps {
  value: Scope[];
  onChange: (value: Scope[]) => void;
  presets: Preset[];
  /** What the signed-in user may give or take away. The rest stays as it is. */
  grantable: Scope[];
  /** What the person had before, to keep the permissions that cannot be changed here. */
  original: Scope[];
}

export function ScopeForm({ value, onChange, presets, grantable, original }: ScopeFormProps) {
  const role = roleName(value, presets);
  const fixed = original.filter((scope) => !grantable.includes(scope));
  const possible = (preset: Preset) => preset.scopes.every((scope) => grantable.includes(scope) || fixed.includes(scope));
  const everything = value.includes("server.admin");
  const toggle = (scope: Scope, on: boolean) => {
    const next = on ? [...value, scope] : value.filter((other) => other !== scope);
    onChange(next.length > 0 && !next.includes("server.view") ? ["server.view", ...next] : next);
  };
  return (
    <>
      <fieldset className="field">
        <legend className="field-label">Start from a role</legend>
        <div className="seg">
          {presets.map((preset) => (
            <label key={preset.name}>
              <input type="radio" name="role" checked={role === preset.name} disabled={!possible(preset)} onChange={() => onChange([...new Set([...preset.scopes, ...fixed])])} />
              {preset.name}
            </label>
          ))}
        </div>
      </fieldset>
      <fieldset>
        <legend className="field-label mb-2">They can</legend>
        <div className="scopes">
          {SERVER_SCOPES.map(([scope, label]) => {
            const covered = everything && scope !== "server.admin";
            const locked = !grantable.includes(scope);
            return (
              <label key={scope} className="switch">
                <input type="checkbox" checked={covered || value.includes(scope)} disabled={covered || locked || (scope === "server.view" && value.length > 1)} onChange={(event) => toggle(scope, event.target.checked)} />
                <span>{label}</span>
              </label>
            );
          })}
        </div>
        {SERVER_SCOPES.some(([scope]) => !grantable.includes(scope)) && <p className="hint mt-3">Grey permissions are ones you don't have yourself, so you can't change them.</p>}
        {(everything || value.includes("server.files.view")) && <p className="hint mt-3">Whoever can open files can also read passwords and webhook addresses that mods keep in their settings.</p>}
      </fieldset>
      {(everything || value.includes("server.mods.manage")) && (
        <div className="risk">
          <h3>This person could run code on your server</h3>
          <p>Mods are programs. Anyone who can add them could also read this server's password. Only allow this for people you fully trust.</p>
        </div>
      )}
    </>
  );
}
