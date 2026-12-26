import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useId, useState } from "react";
import { api, csrf, toProblem, unwrap, type ConfigFile } from "../api/client";
import { FormProblem, useForm, useToast } from "../app/feedback";
import { Button } from "../ui/Button";
import { StateView } from "../ui/StateView";
import { Switch } from "../ui/Switch";
import { TextField } from "../ui/TextField";
import { entryId, nameOf, realChanges, toggleOption } from "./helpers";
import { useEdits, useLeaveWarning } from "./useEdits";

type Entry = ConfigFile["entries"][number];

export function ConfigForm({ serverId, path }: { serverId: string; path: string }) {
  const client = useQueryClient();
  const toast = useToast();
  const where = { path: { serverId }, query: { path } };
  const config = useQuery({
    queryKey: ["server", serverId, "config", path], refetchOnWindowFocus: false,
    queryFn: () => unwrap(api.GET("/servers/{serverId}/configs", { params: where })),
  });
  const [edits, setEdits] = useEdits<Record<string, string>>("config", serverId, path);
  const [find, setFind] = useState("");
  const entries = config.data?.entries ?? [];
  const changes = realChanges(entries, edits ?? {});
  useLeaveWarning(changes.length > 0);
  const saving = useForm(async () => {
    if (!config.data || changes.length === 0) return;
    const next = await unwrap(api.PUT("/servers/{serverId}/configs", { params: { ...where, header: { ...csrf, "If-Match": config.data.hash } }, body: { changes } }));
    client.setQueryData(["server", serverId, "config", path], next);
    void client.invalidateQueries({ queryKey: ["server", serverId, "file", path] });
    setEdits(null);
    toast(`Saved ${nameOf(path)}.`);
  });
  if (!config.data) {
    if (config.isError) return <StateView kind="error" title="The settings did not load" action={<Button onClick={() => void config.refetch()}>Try again</Button>}>{toProblem(config.error).title}</StateView>;
    return <StateView kind="loading" title="Loading the settings" />;
  }
  if (entries.length === 0) return <StateView kind="empty" title="There are no settings in this file">You can still look at it as text.</StateView>;
  const wanted = find.trim().toLowerCase();
  const shown = entries.filter((entry) => `${entry.section} ${entry.key} ${entry.description}`.toLowerCase().includes(wanted));
  const sections = [...new Set(shown.map((entry) => entry.section))];
  const readOnly = config.data.changeBlocked !== undefined;
  return (
    <form onSubmit={saving.submit} className="grid gap-5">
      {entries.length > 8 && <TextField label="Find a setting" type="search" value={find} onChange={(event) => setFind(event.target.value)} />}
      {shown.length === 0 && <p className="tone-muted">No setting matches that.</p>}
      <fieldset disabled={readOnly} className="grid gap-6">
        {sections.map((section) => (
          <section key={section} className="grid gap-4" aria-label={section || "General"}>
            <h3 className="config-section">{section || "General"}</h3>
            {shown.filter((entry) => entry.section === section).map((entry) => {
              const id = entryId(entry);
              return <Field key={id} entry={entry} value={edits?.[id] ?? entry.value} error={saving.fieldErrors[id]} onChange={(value) => setEdits({ ...edits, [id]: value })} />;
            })}
          </section>
        ))}
      </fieldset>
      {!readOnly && (
        <div className="flex flex-wrap items-center gap-2">
          <output className="mr-auto">{changes.length === 0 ? "No unsaved changes" : changes.length === 1 ? "1 change not saved yet" : `${changes.length} changes not saved yet`}</output>
          {changes.length > 0 && <Button onClick={() => setEdits(null)}>Undo my changes</Button>}
          <Button type="submit" look="primary" busy={saving.busy} unavailable={changes.length > 0 ? undefined : ""}>Save settings</Button>
        </div>
      )}
      {saving.problem?.code === "CHANGED_ON_DISK"
        ? (
          <div className="notice notice-bad" role="alert">
            <div>This file was changed after you opened it. Load it again: your {changes.length === 1 ? "change stays" : "changes stay"} in the form, and you can check {changes.length === 1 ? "it" : "them"} before saving.</div>
            <Button onClick={() => { saving.setProblem(null); void config.refetch(); }}>Load it again</Button>
          </div>
        )
        : <FormProblem problem={saving.problem} />}
    </form>
  );
}

function Field({ entry, value, error, onChange }: { entry: Entry; value: string; error: string | undefined; onChange: (value: string) => void }) {
  const id = useId();
  const range = entry.min !== undefined && entry.max !== undefined ? `From ${entry.min} to ${entry.max}.` : "";
  const normal = entry.default === undefined ? "" : `Normally ${entry.default === "" ? "empty" : entry.default}.`;
  const hint = [entry.description, range, normal].filter(Boolean).join(" ");
  if (entry.type === "Boolean") {
    return <Switch checked={value.toLowerCase() === "true"} onChange={(on) => onChange(String(on))}>{entry.key}{hint && <span className="hint block">{hint}</span>}</Switch>;
  }
  if (entry.options.length > 0 && entry.several) {
    const chosen = value.split(",").map((part) => part.trim());
    return (
      <fieldset className="field" aria-describedby={hint ? `${id}-hint` : undefined}>
        <legend className="field-label mb-1">{entry.key}</legend>
        <div className="flex flex-wrap gap-x-5 gap-y-2">
          {entry.options.map((option) => <Switch key={option} checked={chosen.includes(option)} onChange={(on) => onChange(toggleOption(value, option, on, entry.options))}>{option}</Switch>)}
        </div>
        {hint && <p id={`${id}-hint`} className="hint">{hint}</p>}
        {error && <p className="field-error" role="alert">{error}</p>}
      </fieldset>
    );
  }
  if (entry.options.length > 0) {
    // A value the list does not have must not be changed by only looking at it.
    const options = entry.options.includes(value) ? entry.options : [value, ...entry.options];
    return (
      <div className="field">
        <label className="field-label" htmlFor={id}>{entry.key}</label>
        <select id={id} className="input" value={value} aria-describedby={hint ? `${id}-hint` : undefined} onChange={(event) => onChange(event.target.value)}>
          {options.map((option) => <option key={option} value={option}>{option}</option>)}
        </select>
        {hint && <p id={`${id}-hint`} className="hint">{hint}</p>}
        {error && <p className="field-error" role="alert">{error}</p>}
      </div>
    );
  }
  return <TextField label={entry.key} {...(hint && { hint })} autoComplete="off" spellCheck={false} value={value} onChange={(event) => onChange(event.target.value)} error={error} />;
}
