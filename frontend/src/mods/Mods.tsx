import { keepPreviousData, useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { api, csrf, toProblem, unwrap, type ClientLabel, type Mod, type ModPlan, type Mods as ModList, type ServerDetail } from "../api/client";
import { FormProblem, useForm, useToast } from "../app/feedback";
import { can, useMe } from "../app/session";
import { InstallPack, UpdatePack } from "../server/actions";
import { isActive, isOff } from "../server/words";
import { Button } from "../ui/Button";
import { Dialog } from "../ui/Dialog";
import { Notice } from "../ui/Notice";
import { StateView } from "../ui/StateView";
import { Switch } from "../ui/Switch";
import { TextField } from "../ui/TextField";
import { AddMod, planMod, ReviewPlan } from "./AddMod";
import { LABELS, SOURCES, names } from "./words";

const PACK = "denikson-BepInExPack_Valheim";

export function Mods({ server }: { server: ServerDetail }) {
  const me = useMe();
  const client = useQueryClient();
  const toast = useToast();
  const { id, operation } = server;
  const path = { params: { path: { serverId: id }, header: csrf } };
  const mods = useQuery({ queryKey: ["server", id, "mods"], queryFn: () => unwrap(api.GET("/servers/{serverId}/mods", { params: { path: { serverId: id } } })) });
  // A mod that was just added has not been looked up yet.
  const keys = mods.data ? [mods.data.pack ? PACK : "", ...mods.data.mods.map((mod) => mod.key).toSorted()].join(" ") : "";
  const newest = useQuery({
    queryKey: ["server", id, "mods-newest", keys], enabled: keys.trim() !== "", staleTime: 600_000, placeholderData: keepPreviousData,
    queryFn: () => unwrap(api.GET("/servers/{serverId}/mods/newest", { params: { path: { serverId: id } } })),
  });
  // Others can change mods too, and a start looks at the disk.
  const moment = `${server.packVersion} ${operation?.id} ${operation?.finishedAt}`;
  const seen = useRef(moment);
  useEffect(() => {
    if (seen.current === moment) return;
    seen.current = moment;
    void client.invalidateQueries({ queryKey: ["server", id, "mods"] });
  }, [client, id, moment]);

  const [adding, setAdding] = useState(false);
  const [plan, setPlan] = useState<ModPlan | null>(null);
  const check = useForm(async () => {
    const checked = await unwrap(api.POST("/servers/{serverId}/mods/reconcile", path));
    client.setQueryData(["server", id, "mods"], checked);
    const changed = checked.mods.reduce((sum, mod) => sum + (mod.changedFiles ?? 0), 0);
    toast(changed === 0 ? "Every file is as it was installed." : `${changed} ${changed === 1 ? "file is" : "files are"} not as installed.`);
  });

  if (!mods.data) {
    return (
      <section className="panel">
        {mods.isError
          ? <StateView kind="error" title="The mods did not load" action={<Button onClick={() => void mods.refetch()}>Try again</Button>}>{toProblem(mods.error).title}</StateView>
          : <StateView kind="loading" title="Loading the mods" />}
      </section>
    );
  }
  const { pack, mods: all, untracked } = mods.data;
  const mayManage = can(me, "server.mods.manage", id);
  const on = all.filter((mod) => mod.enabled).length;
  const newer = newest.data?.versions ?? {};
  const newPack = newer[PACK];
  return (
    <section className="panel grid gap-4" aria-label="Mods">
      <div className="flex flex-wrap items-center gap-2">
        <p className="mr-auto">{all.length === 0 ? "" : `${on} on, ${all.length - on} off. `}Mods from Thunderstore or Hexium, or your own zip files.</p>
        {mayManage && all.length > 0 && <Button busy={check.busy} onClick={() => void check.run()}>Check files</Button>}
        {mayManage && <Button look="primary" unavailable={isActive(server) ? "" : undefined} onClick={() => setAdding(true)}>Add a mod</Button>}
      </div>
      {!mayManage && <p className="tone-muted">You can see the mods but not change them.</p>}
      {!pack && <InstallPack server={server} />}
      {pack && server.runner === "VANILLA" && (
        <Notice kind="warning">This server is set to run without mods, so none of these are loaded.{can(me, "server.settings.edit", id) && <> <Link className="underline" to={`/servers/${id}/settings`}>Change that in Settings</Link></>}</Notice>
      )}
      <FormProblem problem={check.problem} />
      {(pack || all.length > 0) && (
        <table className="stack">
          <thead><tr><th scope="col">Mod</th><th scope="col">Version</th><th scope="col">Who needs it</th><th scope="col">State</th><th scope="col"><span className="sr-only">Actions</span></th></tr></thead>
          <tbody>
            {pack && (
              <tr>
                <td data-label="Mod"><span className="font-bold">BepInEx<span className="hint block font-normal">Loads all the other mods</span></span></td>
                <td data-label="Version">{pack.version}</td>
                <td data-label="Who needs it">{LABELS.SERVER}</td>
                <td data-label="State">{server.runner === "VANILLA" ? "Off" : "On"}</td>
                <td>
                  <span className="flex flex-wrap gap-2 min-[761px]:justify-end">
                    {newPack && newPack !== pack.version && <UpdatePack server={server} version={newPack} />}
                    {mayManage && server.runner === "VANILLA" && <RemovePack server={server} packId={pack.id} />}
                  </span>
                </td>
              </tr>
            )}
            {all.map((mod) => <ModRow key={mod.id} server={server} mod={mod} mayManage={mayManage} newest={newer[mod.key]} onPlan={setPlan} />)}
          </tbody>
        </table>
      )}
      {pack && all.length === 0 && <StateView kind="empty" title="No mods yet">BepInEx is ready. Add a mod by its link on Thunderstore or Hexium, or from a zip file.</StateView>}
      {untracked.length > 0 && (
        <div className="grid gap-1">
          <h3>Added by hand</h3>
          <p className="tone-muted">The game loads these too, but the panel did not install them, so it can't update or turn them off.{can(me, "server.files.view", id) && <> <Link className="underline" to={`/servers/${id}/files?in=game/BepInEx/plugins`}>Open the folder in Files</Link></>}</p>
          <ul>{untracked.map((file) => <li key={file} className="break-all"><code>{file}</code></li>)}</ul>
        </div>
      )}
      {newest.data?.problem && <p className="tone-muted">Newer versions could not be looked up. {newest.data.problem}</p>}
      {all.length > 0 && <p className="hint">Who needs it comes from the labels its author chose on Thunderstore or Hexium. Unknown means that the author didn't say.</p>}
      {adding && <AddMod serverId={id} onClose={() => setAdding(false)} onPlan={(next) => { setAdding(false); setPlan(next); }} />}
      {plan && <ReviewPlan serverId={id} plan={plan} onClose={() => setPlan(null)} />}
    </section>
  );
}

function ModRow({ server, mod, mayManage, newest, onPlan }: { server: ServerDetail; mod: Mod; mayManage: boolean; newest: string | undefined; onPlan: (plan: ModPlan) => void }) {
  const client = useQueryClient();
  const toast = useToast();
  const [asking, setAsking] = useState<"off" | "label" | "remove" | null>(null);
  const update = useForm(async () => onPlan(await planMod(server.id, mod.key)));
  const turn = useForm(async () => {
    client.setQueryData(["server", server.id, "mods"], await unwrap(api.PUT("/servers/{serverId}/mods/{modId}/enabled", { params: { path: { serverId: server.id, modId: mod.id }, header: csrf }, body: { enabled: !mod.enabled } })));
    toast(`${mod.name} is ${mod.enabled ? "off" : "on"}.`);
    setAsking(null);
  });
  const blocked = isActive(server) ? "" : undefined;
  const close = () => setAsking(null);
  return (
    <tr>
      <td data-label="Mod">
        <span>
          <strong className="break-all">{mod.name}</strong>
          <span className="hint block">{mod.author ? `By ${mod.author}, ${SOURCES[mod.source]}` : "From a zip file"}</span>
          {mod.enabled && mod.neededBy.length > 0 && <span className="hint block">{names(mod.neededBy)} {mod.neededBy.length === 1 ? "needs" : "need"} this</span>}
          {mod.problems.map((problem) => <span key={problem} className="hint tone-mead block">{problem}</span>)}
          {!!mod.changedFiles && <span className="hint tone-mead block">{mod.changedFiles} {mod.changedFiles === 1 ? "file is" : "files are"} not as installed.</span>}
          <FormProblem problem={update.problem ?? (asking ? null : turn.problem)} />
        </span>
      </td>
      <td data-label="Version">{mod.version ?? "Unknown"}</td>
      <td data-label="Who needs it">
        <span>
          {mayManage ? <button type="button" className="file-name" aria-label={`Who needs ${mod.name}: ${LABELS[mod.label]}`} onClick={() => setAsking("label")}>{LABELS[mod.label]}</button> : LABELS[mod.label]}
          {mod.labelOverride && <span className="hint block">Set by hand{mod.labelNote && `: ${mod.labelNote}`}</span>}
        </span>
      </td>
      <td data-label="State">
        {mayManage
          ? (
            <label className="switch">
              <input
                type="checkbox" aria-label={`${mod.name} on`} checked={mod.enabled} disabled={turn.busy || blocked !== undefined}
                onChange={() => (mod.enabled && mod.neededBy.length > 0 ? setAsking("off") : void turn.run())}
              />
              <span>{mod.enabled ? "On" : "Off"}</span>
            </label>
          )
          : mod.enabled ? "On" : "Off"}
      </td>
      <td>
        {mayManage && (
          <span className="flex flex-wrap gap-2 min-[761px]:justify-end">
            {newest && newest !== mod.version && <Button aria-label={`Update ${mod.name} to ${newest}`} busy={update.busy} unavailable={blocked} onClick={() => void update.run()}>Update to {newest}</Button>}
            <Button aria-label={`Remove ${mod.name}`} unavailable={blocked} onClick={() => setAsking("remove")}>Remove</Button>
          </span>
        )}
        {asking === "off" && (
          <Dialog title={`Turn ${mod.name} off?`} onClose={close} actions={<><Button onClick={close}>Cancel</Button><Button look="primary" busy={turn.busy} onClick={() => void turn.run()}>Turn off</Button></>}>
            <p>{names(mod.neededBy)} {mod.neededBy.length === 1 ? "needs" : "need"} it and will probably not work without it.</p>
            <FormProblem problem={turn.problem} />
          </Dialog>
        )}
        {asking === "label" && <LabelDialog serverId={server.id} mod={mod} onClose={close} />}
        {asking === "remove" && <RemoveDialog serverId={server.id} mod={mod} onClose={close} />}
      </td>
    </tr>
  );
}

function RemoveDialog({ serverId, mod, onClose }: { serverId: string; mod: Mod; onClose: () => void }) {
  const client = useQueryClient();
  const toast = useToast();
  const [configs, setConfigs] = useState(false);
  const form = useForm(async () => {
    const mods = await unwrap(api.DELETE("/servers/{serverId}/mods/{modId}", { params: { path: { serverId, modId: mod.id }, query: { configs }, header: csrf } }));
    client.setQueryData<ModList>(["server", serverId, "mods"], mods);
    toast(mods.note ?? `${mod.name} removed.`);
    onClose();
  });
  return (
    <Dialog title={`Remove ${mod.name}?`} onClose={onClose} actions={<><Button onClick={onClose}>Cancel</Button><Button look="danger" busy={form.busy} onClick={() => void form.run()}>Remove mod</Button></>}>
      <div className="grid gap-4">
        {mod.enabled && mod.neededBy.length > 0 && <Notice kind="warning">{names(mod.neededBy)} {mod.neededBy.length === 1 ? "needs" : "need"} it and will probably not work without it.</Notice>}
        <p>Things that a mod added to the world, such as items and buildings, can disappear when you play without it. Its settings are kept, in case you add it again.</p>
        {mod.configFiles > 0 && <Switch checked={configs} onChange={setConfigs}>Also remove the {mod.configFiles === 1 ? "settings file" : `${mod.configFiles} settings files`} that came with it</Switch>}
        <FormProblem problem={form.problem} />
      </div>
    </Dialog>
  );
}

function LabelDialog({ serverId, mod, onClose }: { serverId: string; mod: Mod; onClose: () => void }) {
  const client = useQueryClient();
  const [label, setLabel] = useState<ClientLabel | "">(mod.labelOverride ?? "");
  const [note, setNote] = useState(mod.labelNote ?? "");
  const form = useForm(async () => {
    client.setQueryData<ModList>(["server", serverId, "mods"], await unwrap(api.PUT("/servers/{serverId}/mods/{modId}/label", { params: { path: { serverId, modId: mod.id }, header: csrf }, body: label ? { label, note } : {} })));
    onClose();
  });
  return (
    <Dialog title={`Who needs ${mod.name}?`} onClose={onClose} actions={<><Button onClick={onClose}>Cancel</Button><Button look="primary" type="submit" form="mod-label" busy={form.busy}>Save</Button></>}>
      <form id="mod-label" className="grid gap-4" onSubmit={form.submit}>
        <p>This is only information for you. It changes nothing about the mod.</p>
        <fieldset className="grid gap-1">
          <legend className="sr-only">Who needs it</legend>
          {([["", "As its author says"], ...Object.entries(LABELS)] as [ClientLabel | "", string][]).map(([value, text]) => (
            <label key={value} className="switch"><input type="radio" name="mod-label" checked={label === value} onChange={() => setLabel(value)} /><span>{text}</span></label>
          ))}
        </fieldset>
        {label && <TextField label="Note (optional)" maxLength={200} value={note} onChange={(event) => setNote(event.target.value)} error={form.fieldErrors["labelNote"]} />}
        <FormProblem problem={form.problem} />
      </form>
    </Dialog>
  );
}

function RemovePack({ server, packId }: { server: ServerDetail; packId: string }) {
  const client = useQueryClient();
  const toast = useToast();
  const [open, setOpen] = useState(false);
  const form = useForm(async () => {
    client.setQueryData<ModList>(["server", server.id, "mods"], await unwrap(api.DELETE("/servers/{serverId}/mods/{modId}", { params: { path: { serverId: server.id, modId: packId }, header: csrf } })));
    toast("BepInEx removed.");
    setOpen(false);
  });
  const close = () => setOpen(false);
  return (
    <>
      <Button aria-label="Remove BepInEx" unavailable={isActive(server) ? "" : isOff(server) ? undefined : "Stop the server first."} onClick={() => setOpen(true)}>Remove</Button>
      {open && (
        <Dialog title="Remove BepInEx?" onClose={close} actions={<><Button onClick={close}>Cancel</Button><Button look="danger" busy={form.busy} onClick={() => void form.run()}>Remove BepInEx</Button></>}>
          <p>Mods can't be loaded without it. Your mods and all settings stay on the server, and you can install it again.</p>
          <FormProblem problem={form.problem} />
        </Dialog>
      )}
    </>
  );
}
