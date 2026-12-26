import { useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState } from "react";
import { api, csrf, unwrap, uploadMod, type ModPlan } from "../api/client";
import { FormProblem, useForm, useToast } from "../app/feedback";
import { sizeText } from "../files/helpers";
import { Button } from "../ui/Button";
import { Dialog } from "../ui/Dialog";
import { Notice } from "../ui/Notice";
import { Switch } from "../ui/Switch";
import { TextField } from "../ui/TextField";
import { LABELS, SOURCES, stepText } from "./words";

export const planMod = (serverId: string, name: string) =>
  unwrap(api.POST("/servers/{serverId}/mods/plan", { params: { path: { serverId }, header: csrf }, body: { package: name } }));

/** Asks which mod. Nothing is installed from here. */
export function AddMod({ serverId, onPlan, onClose }: { serverId: string; onPlan: (plan: ModPlan) => void; onClose: () => void }) {
  const [typed, setTyped] = useState("");
  const [progress, setProgress] = useState<number | null>(null);
  const picker = useRef<HTMLInputElement>(null);
  const stop = useRef<AbortController | null>(null);
  // Closing the dialog must also end an upload.
  useEffect(() => () => stop.current?.abort(), []);
  const check = useForm(async () => onPlan(await planMod(serverId, typed)));
  const [file, setFile] = useState<File | null>(null);
  const send = useForm(async () => {
    if (!file) return;
    stop.current = new AbortController();
    setProgress(0);
    try {
      onPlan(await uploadMod(serverId, file, setProgress, stop.current.signal));
    } finally {
      setProgress(null);
    }
  });
  const busy = check.busy || send.busy;
  return (
    <Dialog title="Add a mod" onClose={onClose} actions={<><Button onClick={onClose}>Cancel</Button>{file
      ? <Button look="primary" busy={busy} onClick={() => void send.run()}>Check file</Button>
      : <Button look="primary" type="submit" form="add-mod" busy={busy}>Check mod</Button>}</>}>
      <div className="grid gap-4">
        {file ? (
          <div className="flex flex-wrap items-center justify-between gap-3">
            <span className="break-all">{file.name} <span className="tone-muted">{sizeText(file.size)}</span></span>
            <Button busy={busy} onClick={() => { setFile(null); send.setProblem(null); }}>Choose something else</Button>
          </div>
        ) : (
          <>
            <form id="add-mod" onSubmit={check.submit}>
              <TextField label="Link or name" placeholder="Author-ModName" hint="A link from Thunderstore or Hexium, or Author-ModName." autoComplete="off" spellCheck={false} required value={typed} onChange={(event) => setTyped(event.target.value)} error={check.fieldErrors["package"]} />
            </form>
            <div className="flex flex-wrap items-center gap-3">
              <span className="tone-muted">Or use a file from your computer.</span>
              <Button busy={busy} onClick={() => picker.current?.click()}>Choose a zip file</Button>
            </div>
          </>
        )}
        <input ref={picker} type="file" accept=".zip" hidden aria-label="Mod file" onChange={(event) => { setFile(event.target.files?.[0] ?? null); check.setProblem(null); event.target.value = ""; }} />
        <FormProblem problem={check.problem ?? send.problem} />
        {send.fieldErrors["file"] && <p className="field-error" role="alert">{send.fieldErrors["file"]}</p>}
        {progress !== null && progress < 1 && <progress className="progress" value={progress} aria-label="Upload" />}
        {busy && (progress === null || progress === 1) && <output className="tone-muted">Getting the files and looking into them. Large mods can take a minute.</output>}
      </div>
    </Dialog>
  );
}

const FIRST_FILES = 200;

function FileList({ title, files }: { title: string; files: string[] }) {
  if (files.length === 0) return null;
  return (
    <>
      <h4 className="mt-2 font-medium">{title}</h4>
      <ul className="hint">{files.slice(0, FIRST_FILES).map((file) => <li key={file} className="break-all">{file}</li>)}</ul>
      {files.length > FIRST_FILES && <p className="hint">and {files.length - FIRST_FILES} more</p>}
    </>
  );
}

/** Everything that is about to happen. Only this dialog can install. */
export function ReviewPlan({ serverId, plan, onClose }: { serverId: string; plan: ModPlan; onClose: () => void }) {
  const client = useQueryClient();
  const toast = useToast();
  const [dependencies, setDependencies] = useState(true);
  const wanted = plan.steps.find((step) => step.neededBy === undefined);
  const others = plan.steps.length - 1;
  const steps = dependencies ? plan.steps : plan.steps.filter((step) => step === wanted);
  const update = wanted?.kind === "UPDATE";
  const install = useForm(async () => {
    const mods = await unwrap(api.POST("/servers/{serverId}/mods/install", { params: { path: { serverId }, header: csrf }, body: { planId: plan.id, hash: plan.hash, dependencies } }));
    client.setQueryData(["server", serverId, "mods"], mods);
    toast(mods.note ?? `${wanted?.name} ${update ? "updated" : "added"}.`);
    onClose();
  });
  const cancel = () => {
    // It would go by itself after 15 minutes, so a failure does not matter.
    api.DELETE("/servers/{serverId}/mods/plan/{planId}", { params: { path: { serverId, planId: plan.id }, header: csrf } }).catch(() => undefined);
    onClose();
  };
  const word = update ? "Update mod" : "Add mod";
  return (
    <Dialog wide title={update ? `Update ${wanted?.name}?` : `Add ${wanted?.name}?`} onClose={cancel} actions={<><Button onClick={cancel}>Cancel</Button><Button look="primary" busy={install.busy} onClick={() => void install.run()}>{word}</Button></>}>
      <div className="grid gap-4">
        <ul className="grid gap-3" aria-label="Changes">
          {steps.map((step) => (
            <li key={step.key}>
              <strong>{stepText(step)}</strong>
              {step.kind !== "ENABLE" && (
                <>
                  <p className="tone-muted">{[step.author && `By ${step.author}`, step.source && SOURCES[step.source], sizeText(step.bytes), `who needs it: ${LABELS[step.label].toLowerCase()}`].filter(Boolean).join(", ")}</p>
                  <details>
                    <summary>{step.files.length} {step.files.length === 1 ? "file" : "files"}{step.skipped.length > 0 && `, ${step.skipped.length} not installed`}</summary>
                    <FileList title="Installed" files={step.files} />
                    <FileList title="In the archive, but not installed" files={step.skipped} />
                  </details>
                </>
              )}
            </li>
          ))}
        </ul>
        {others > 0 && <Switch checked={dependencies} onChange={setDependencies}>Also add what it needs<span className="hint block">Without {others === 1 ? "it" : "them"}, the mod will probably not work.</span></Switch>}
        {plan.warnings.map((warning) => <Notice key={warning} kind="warning">{warning}</Notice>)}
        <div className="risk"><h3>Mods run code on your server</h3><p>They can read and change its files, as the game itself can. Only add mods you trust.</p></div>
        <FormProblem problem={install.problem} />
      </div>
    </Dialog>
  );
}
