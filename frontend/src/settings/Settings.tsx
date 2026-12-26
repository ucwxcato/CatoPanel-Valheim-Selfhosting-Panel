import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState, type FormEvent, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { api, csrf, toProblem, unwrap, type ServerDetail, type SettingsPreview, type SettingsView } from "../api/client";
import { FormProblem, useForm, useRecentSignIn, useToast } from "../app/feedback";
import { can, useMe } from "../app/session";
import { InstallPack } from "../server/actions";
import { Button } from "../ui/Button";
import { Choice } from "../ui/Choice";
import { CopyField } from "../ui/CopyField";
import { Notice } from "../ui/Notice";
import { StateView } from "../ui/StateView";
import { Switch } from "../ui/Switch";
import { TextField } from "../ui/TextField";
import { changedFields, KEYS, MODIFIERS, PRESETS, toForm, toSettings, VALUES, type Form } from "./form";
import { Review } from "./Review";

/** [dock] is where the bar with the buttons goes: right above the console, whatever its height. */
export function Settings({ server, dock }: { server: ServerDetail; dock: HTMLElement | null }) {
  const client = useQueryClient();
  const settings = useQuery({ queryKey: ["server", server.id, "settings"], queryFn: () => unwrap(api.GET("/servers/{serverId}/settings", { params: { path: { serverId: server.id } } })) });
  // Another person may have saved or applied something, or an install has ended.
  const news = `${server.draft} ${server.restartRequired} ${server.name} ${server.operation?.finishedAt}`;
  const seen = useRef(news);
  useEffect(() => {
    if (seen.current === news) return;
    seen.current = news;
    void client.invalidateQueries({ queryKey: ["server", server.id, "settings"] });
  }, [client, server.id, news]);
  if (settings.data) return <SettingsForm server={server} view={settings.data} dock={dock} />;
  return (
    <section className="panel">
      {settings.isError
        ? <StateView kind="error" title="The settings did not load" action={<Button onClick={() => void settings.refetch()}>Try again</Button>}>{toProblem(settings.error).title}</StateView>
        : <StateView kind="loading" title="Loading the settings" />}
    </section>
  );
}

/** Changes that exist only in this browser, and the revision they were made on. */
interface Edits {
  revision: number;
  form: Form;
}

/** Kept outside the page, so that a look at another tab does not lose them. Signing out clears them. */
function useEdits(serverId: string): [Edits | null, (edits: Edits | null) => void] {
  const client = useQueryClient();
  const key = ["settings-edits", serverId];
  const [edits, setEdits] = useState<Edits | null>(() => client.getQueryData<Edits | null>(key) ?? null);
  return [edits, (next) => {
    setEdits(next);
    client.setQueryDefaults(["settings-edits"], { gcTime: Infinity });
    client.setQueryData(key, next);
  }];
}

function SettingsForm({ server, view, dock }: { server: ServerDetail; view: SettingsView; dock: HTMLElement | null }) {
  const me = useMe();
  const client = useQueryClient();
  const toast = useToast();
  const mayEdit = can(me, "server.settings.edit", server.id);
  const [edits, setEdits] = useEdits(server.id);
  const [preview, setPreview] = useState<SettingsPreview | null>(null);
  const element = useRef<HTMLFormElement>(null);
  const form = edits?.form ?? toForm(view.draft);
  const settings = toSettings(form);
  const unsaved = edits !== null && changedFields(view.draft, settings).length > 0;
  const changes = new Set(changedFields(view.applied, settings));
  if (view.passwordChanged) changes.add("password");
  const set = (change: Partial<Form>) => setEdits({ revision: edits?.revision ?? view.revision, form: { ...form, ...change } });

  const path = { serverId: server.id };
  const show = (next: SettingsView) => {
    client.setQueryData(["server", server.id, "settings"], next);
    setEdits(null);
  };
  const save = async (): Promise<SettingsView> => {
    if (!edits) return view;
    const next = await unwrap(api.PUT("/servers/{serverId}/settings/draft", { params: { path, header: { ...csrf, "If-Match": String(edits.revision) } }, body: settings }));
    show(next);
    return next;
  };
  const action = useRef<"save" | "review" | "discard">("review");
  const sending = useForm(async () => {
    if (action.current === "discard") {
      if (view.hasDraft) show(await unwrap(api.DELETE("/servers/{serverId}/settings/draft", { params: { path, header: { ...csrf, "If-Match": String(view.revision) } } })));
      setEdits(null);
      toast("Changes discarded.");
      return;
    }
    const saved = await save();
    if (!saved.hasDraft) toast("These are the settings that already apply.");
    else if (action.current === "save") toast("Draft saved. Nothing changes on the server until it is applied.");
    else setPreview(await unwrap(api.POST("/servers/{serverId}/settings/preview", { params: { path, header: csrf }, body: { revision: saved.revision } })));
  });
  const run = (what: typeof action.current) => {
    action.current = what;
    void sending.run();
  };
  const submit = (event: FormEvent) => {
    event.preventDefault();
    run((event.nativeEvent as SubmitEvent).submitter?.dataset["action"] === "save" ? "save" : "review");
  };

  useEffect(() => {
    if (!unsaved) return;
    const ask = (event: BeforeUnloadEvent) => event.preventDefault();
    window.addEventListener("beforeunload", ask);
    return () => window.removeEventListener("beforeunload", ask);
  }, [unsaved]);
  const errors = sending.fieldErrors;
  // The marked field may be far from the button that was pressed.
  useEffect(() => {
    if (sending.problem?.fieldErrors) element.current?.querySelector<HTMLElement>("[aria-invalid=true]")?.focus();
  }, [sending.problem]);

  const text = (name: "name" | "world" | "port" | "backups" | "saveMinutes" | "shortHours" | "longHours") => ({ value: form[name], onChange: (event: { target: { value: string } }) => set({ [name]: event.target.value }), required: true });
  const next = Number(form.port) + 1;
  return (
    <>
      {!mayEdit && <p className="tone-muted">You can see these settings but not change them.</p>}
      {/* The form is off for those who may not edit, and this must work for them too. */}
      {!mayEdit && <Reveal server={server} view={view} />}
      <form id="settings" ref={element} onSubmit={submit}>
        <fieldset disabled={!mayEdit} className="grid gap-[18px]">
          <Group title="Identity">
            <TextField label="Server name" hint="Players see this in the server list." maxLength={64} {...text("name")} error={errors["name"]} />
            <TextField label="World" hint={view.worlds.length > 0 ? "Pick a world that is already here, or type a new name to make one." : "A new world is made at the first start."} maxLength={32} list="worlds" autoComplete="off" {...text("world")} error={errors["world"]} />
            <datalist id="worlds">{view.worlds.map((world) => <option key={world} value={world}>{world}</option>)}</datalist>
            {mayEdit && (
              <TextField
                label="New password for players"
                hint={view.passwordChanged ? "The draft already has a new one. Leave this empty to keep it." : "Leave this empty to keep the current one. At least 5 characters."}
                autoComplete="off" spellCheck={false} maxLength={64} value={form.password} onChange={(event) => set({ password: event.target.value })} error={errors["password"]}
              />
            )}
            {mayEdit && <Reveal server={server} view={view} />}
          </Group>
          <Group title="Joining">
            <TextField label="Port" hint={`The game uses ${form.port || "this one"} and ${next > 1 ? next : "the next one"}. Open both for UDP in your firewall.`} type="number" min={1024} max={65534} {...text("port")} error={errors["port"]} />
            <Switch checked={form.public} onChange={(value) => set({ public: value })}>Show in the server list<span className="hint block">When off, players need the address.</span></Switch>
            <Switch checked={form.crossplay} onChange={(crossplay) => set({ crossplay })}>Crossplay<span className="hint block">Lets Xbox, PlayStation and Switch players join with a code. They can't install mods.</span></Switch>
            {errors["instanceId"] && <p className="field-error" role="alert">{errors["instanceId"]}</p>}
          </Group>
          <Group title="Saving" text="These backups are made by the game itself.">
            <TextField label="Save the world every (minutes)" type="number" min={1} max={1440} step="any" {...text("saveMinutes")} error={errors["saveIntervalSeconds"]} />
            <TextField label="Backups to keep" hint="The oldest one is replaced. 0 turns them off." type="number" min={0} max={100} {...text("backups")} error={errors["backups"]} />
            <TextField label="First backup after (hours)" type="number" min={0.02} max={720} step="any" {...text("shortHours")} error={errors["backupShortSeconds"]} />
            <TextField label="Later backups every (hours)" type="number" min={0.02} max={720} step="any" {...text("longHours")} error={errors["backupLongSeconds"]} />
          </Group>
          <WorldRules form={form} set={set} />
          <Group title="Mods" text="Starting without mods keeps them installed. It's a quick way to find out if a mod causes trouble.">
            <Choice label="Mods" labelHidden value={form.runner} options={[["BEPINEX", "Start with mods"], ["VANILLA", "Start without mods"]]} onChange={(runner) => set({ runner })} error={errors["runner"]} />
            {view.bepInEx === "NOT_INSTALLED" && <InstallPack server={server} />}
            {view.bepInEx === "UNRECOGNISED" && <Notice kind="warning">The installed BepInEx pack starts in a way CatoPanel does not know, so this server can only start without mods.</Notice>}
          </Group>
        </fieldset>
      </form>
      {mayEdit && dock && (view.hasDraft || changes.size > 0) && createPortal(
        <section className="savebar" aria-label="Changes">
          <div>
            <b>{changes.size === 1 ? "1 change" : `${changes.size} changes`} not applied</b>
            {!unsaved && view.editedBy && view.editedBy !== me.username && <span className="hint"> Draft by {view.editedBy}</span>}
            {sending.problem && (sending.problem.fieldErrors
              ? <p className="field-error">Check the marked fields.</p>
              : <FormProblem problem={sending.problem} />)}
          </div>
          {sending.problem?.code === "STALE"
            ? <Button look="primary" onClick={() => { setEdits(null); sending.setProblem(null); void client.invalidateQueries({ queryKey: ["server", server.id, "settings"] }); }}>Drop mine and load theirs</Button>
            : (
              <>
                <Button onClick={() => run("discard")} busy={sending.busy}>Discard</Button>
                {unsaved && <Button type="submit" form="settings" data-action="save" busy={sending.busy}>Save for later</Button>}
                <Button look="primary" type="submit" form="settings" data-action="review" busy={sending.busy}>Review changes</Button>
              </>
            )}
        </section>,
        dock,
      )}
      {preview && <Review server={server} preview={preview} worlds={view.worlds} onApplied={show} onClose={() => setPreview(null)} />}
    </>
  );
}

function Group({ title, text, children }: { title: string; text?: string; children: ReactNode }) {
  return (
    <section className="panel settings-group">
      <div><h2>{title}</h2>{text && <p className="hint">{text}</p>}</div>
      <div className="grid gap-4">{children}</div>
    </section>
  );
}

function Reveal({ server, view }: { server: ServerDetail; view: SettingsView }) {
  const me = useMe();
  const [shown, setShown] = useState<{ revision: number; password: string; draftPassword?: string } | null>(null);
  const recent = useRecentSignIn();
  const reveal = useForm(async () => {
    const passwords = await recent(() => unwrap(api.POST("/servers/{serverId}/settings/reveal-password", { params: { path: { serverId: server.id }, header: csrf } })));
    setShown({ revision: view.revision, ...passwords });
  });
  if (!can(me, "server.secrets.view", server.id)) return null;
  // After a change it may be another one.
  if (shown?.revision !== view.revision) {
    return <div><Button busy={reveal.busy} onClick={() => void reveal.run()}>Show the current password</Button><FormProblem problem={reveal.problem} /></div>;
  }
  return (
    <div className="grid w-full max-w-[420px] gap-3">
      <CopyField label="Current password" value={shown.password} />
      {shown.draftPassword && <CopyField label="New password, not applied yet" value={shown.draftPassword} />}
      <div><Button onClick={() => setShown(null)}>Hide the password</Button></div>
    </div>
  );
}

function WorldRules({ form, set }: { form: Form; set: (change: Partial<Form>) => void }) {
  const modify = (name: string, value: string) => {
    const { [name]: _, ...others } = form.modifiers;
    set({ modifiers: value ? { ...others, [name]: value } : others });
  };
  const key = (name: string, on: boolean) => set({ keys: on ? [...form.keys, name] : form.keys.filter((other) => other !== name) });
  const keys = (official: boolean) => Object.entries(KEYS).filter(([, it]) => it.official === official).map(([name, { label }]) => (
    <Switch key={name} checked={form.keys.includes(name)} onChange={(on) => key(name, on)}>{label}</Switch>
  ));
  // Normal changes nothing, so there "from the preset" would be a riddle.
  const preset = form.preset === "normal" ? "Default" : "From preset";
  return (
    <Group title="World rules" text="Saved into the world each time the server starts.">
      <Choice label="Who sets the rules" labelHidden value={form.managed ? "here" : "world"} options={[["here", "Set here"], ["world", "Leave the world alone"]]} onChange={(value) => set({ managed: value === "here" })} />
      {!form.managed ? <p className="tone-muted">The world keeps whatever rules it already has.</p> : (
        <>
          <div className="field">
            <label className="field-label" htmlFor="preset">Preset</label>
            <select id="preset" className="input" aria-describedby="preset-hint" value={form.preset} onChange={(event) => set({ preset: event.target.value as Form["preset"] })}>
              {Object.entries(PRESETS).map(([name, { label }]) => <option key={name} value={name}>{label}</option>)}
            </select>
            <p id="preset-hint" className="hint">{PRESETS[form.preset].text}</p>
          </div>
          <div className="grid gap-3">
            <h3 className="field-label">Change parts of the preset</h3>
            {Object.entries(MODIFIERS).map(([name, { label, values }]) => {
              const value = form.modifiers[name] ?? "";
              return (
                <div key={name} className="modifier">
                  <span aria-hidden="true">{label}</span>
                  <Choice label={label} labelHidden strong={value !== ""} value={value} options={[["", preset], ...values.map((it) => [it, VALUES[it] ?? it] as const)]} onChange={(next) => modify(name, next)} />
                </div>
              );
            })}
          </div>
          <div className="grid gap-2.5">
            <h3 className="field-label">Add to the preset</h3>
            {keys(true)}
          </div>
          <div className="grid gap-2.5">
            <h3 className="field-label">Not in the game's manual</h3>
            <p className="hint">The game's own Immersive preset uses these two.</p>
            {keys(false)}
          </div>
        </>
      )}
    </Group>
  );
}
