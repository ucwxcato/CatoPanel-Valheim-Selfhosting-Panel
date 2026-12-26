import { useState } from "react";
import { api, csrf, unwrap, type ServerDetail, type SettingsPreview, type SettingsView } from "../api/client";
import { FormProblem, useForm, useToast } from "../app/feedback";
import { Button } from "../ui/Button";
import { Dialog } from "../ui/Dialog";
import { Notice } from "../ui/Notice";
import { TextField } from "../ui/TextField";
import { describe } from "./form";

interface ReviewProps {
  server: ServerDetail;
  preview: SettingsPreview;
  worlds: string[];
  onApplied: (view: SettingsView) => void;
  onClose: () => void;
}

/** The last look before the draft becomes the server's settings. */
export function Review({ server, preview, worlds, onApplied, onClose }: ReviewProps) {
  const toast = useToast();
  const [confirmName, setConfirmName] = useState("");
  const { impacts } = preview;
  const restart = impacts.includes("RESTART");
  const form = useForm(async () => {
    onApplied(await unwrap(api.POST("/servers/{serverId}/settings/apply", {
      params: { path: { serverId: server.id }, header: csrf },
      body: { revision: preview.revision, previewHash: preview.previewHash, ...(preview.confirmName && { confirmName }) },
    })));
    onClose();
    toast(restart ? "Changes applied. Restart the server to use them." : "Changes applied. They are used at the next start.");
  });
  return (
    <Dialog
      wide
      title="Review changes"
      onClose={onClose}
      actions={
        <>
          <Button onClick={onClose}>Keep editing</Button>
          <Button look="primary" type="submit" form="apply-settings" busy={form.busy} unavailable={preview.confirmName && confirmName !== server.name ? "" : undefined}>Apply changes</Button>
        </>
      }
    >
      <form id="apply-settings" className="grid gap-4" onSubmit={form.submit}>
        <table className="stack compare">
          <thead><tr><th scope="col">Setting</th><th scope="col">Now</th><th scope="col">After</th></tr></thead>
          <tbody>
            {preview.changes.map(describe).map((change) => (
              <tr key={change.label}><td>{change.label}</td><td data-label="Now" className="tone-muted">{change.before}</td><td data-label="After"><b>{change.after}</b></td></tr>
            ))}
          </tbody>
        </table>
        {preview.editedBy && <p className="hint">Last edited by {preview.editedBy}, {new Date(preview.editedAt).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" })}.</p>}
        {preview.warnings.map((warning) => <Notice key={warning} kind="warning">{warning}</Notice>)}
        {restart && <p>The server is running. It uses the new settings after a restart.</p>}
        {impacts.includes("CONNECTIVITY") && <p>Players may need new details to join.</p>}
        <details>
          <summary>The exact command</summary>
          <p className="hint">New parts are marked.</p>
          <p className="command">
            {preview.command.map((part) => (preview.previousCommand.includes(part) ? <span key={part}>{part} </span> : <ins key={part}>{part} </ins>))}
          </p>
        </details>
        {preview.confirmName && (
          <div className="risk grid gap-3">
            <h3>This changes the world</h3>
            <WorldRisk preview={preview} worlds={worlds} />
            <TextField label={`Type "${server.name}" to confirm`} autoComplete="off" value={confirmName} onChange={(event) => setConfirmName(event.target.value)} error={form.fieldErrors["confirmName"]} />
          </div>
        )}
        {/* What was reviewed can also become impossible meanwhile, for example a port. */}
        {Object.entries(form.fieldErrors).filter(([field]) => field !== "confirmName").map(([field, text]) => <p key={field} className="field-error" role="alert">{text}</p>)}
        <FormProblem problem={form.problem} />
      </form>
    </Dialog>
  );
}

function WorldRisk({ preview, worlds }: { preview: SettingsPreview; worlds: string[] }) {
  const world = preview.changes.find((change) => change.field === "world")?.after;
  const managed = preview.changes.find((change) => change.field === "worldRules")?.after;
  const rules = preview.changes.some((change) => change.field.startsWith("worldRules"));
  return (
    <>
      {world && <p>The server will load the world <b>{world}</b>. {worlds.includes(world) ? "It is already on this machine." : "It does not exist yet, so a new one is made at the next start."} The world used until now is kept.</p>}
      {rules && (managed === "unmanaged"
        ? <p>The panel stops setting rules. The world keeps the ones it has now.</p>
        : <p>Rules are saved into the world when the server starts, and replace the ones in it. CatoPanel does not make backups, so copy the world first if you may want to go back.</p>)}
      {preview.impacts.includes("WORLD_CONVERSION") && <p>This world is from before Valheim 1.0. The game converts it the first time it loads. Copy it first if you may want the old one.</p>}
    </>
  );
}
