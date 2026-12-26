import { useState } from "react";
import { useNavigate } from "react-router";
import { useQueryClient } from "@tanstack/react-query";
import { api, csrf, unwrap, type Operation, type ServerDetail } from "../api/client";
import { FormProblem, useForm, useRecentSignIn, useToast } from "../app/feedback";
import { can, useMe } from "../app/session";
import { Button } from "../ui/Button";
import { Dialog } from "../ui/Dialog";
import { Switch } from "../ui/Switch";
import { TextField } from "../ui/TextField";
import { isActive, isOff } from "./words";

export type InstallMode = "update" | "repair" | "pack";
const NOT_ALLOWED = "You don't have permission.";

/** Puts the answer on screen right away. The live stream brings everything after it. */
function useAct(server: ServerDetail) {
  const client = useQueryClient();
  const path = { params: { path: { serverId: server.id }, header: csrf } };
  const show = (operation: Operation) => {
    // The stream may have been faster, and then it knows more about the same operation.
    client.setQueryData<ServerDetail>(["server", server.id], (old) => old && (old.operation?.id === operation.id ? old : { ...old, operation }));
  };
  return {
    start: async () => show(await unwrap(api.POST("/servers/{serverId}/actions/start", path))),
    stop: async () => show(await unwrap(api.POST("/servers/{serverId}/actions/stop", path))),
    restart: async () => show(await unwrap(api.POST("/servers/{serverId}/actions/restart", path))),
    kill: async () => show(await unwrap(api.POST("/servers/{serverId}/actions/kill", path))),
    install: async (mode: InstallMode) => show(await unwrap(api.POST("/servers/{serverId}/install", { ...path, body: { mode } }))),
    vanilla: async () => {
      await unwrap(api.POST("/servers/{serverId}/install/vanilla", path));
    },
  };
}

/** Start, stop, restart and kill, whichever make sense now. */
export function Lifecycle({ server }: { server: ServerDetail }) {
  const me = useMe();
  const act = useAct(server);
  const [asking, setAsking] = useState<"stop" | "restart" | "kill" | null>(null);
  const start = useForm(act.start);
  const [mayStart, mayStop] = [can(me, "server.start", server.id), can(me, "server.stop", server.id)];
  const online = server.players.count ?? 0;
  const people = online > 0 ? `${online} ${online === 1 ? "player is" : "players are"} online and will be disconnected. ` : "";
  const ask = {
    stop: { title: "Stop the server?", text: `${people}The world is saved first, which can take a while.`, word: "Stop server", run: act.stop, danger: false },
    restart: { title: "Restart the server?", text: `${people}The world is saved first, then the server starts again.`, word: "Restart server", run: act.restart, danger: false },
    kill: { title: "Kill the server?", text: "This ends it at once, without saving. Everything since the last save is lost. Only do this if stopping does not work.", word: "Kill server", run: act.kill, danger: true },
  };
  const blocked = server.state === "NOT_INSTALLED" || server.state === "INSTALLING" ? "The game is not installed yet." : server.state === "INSTALL_FAILED" ? "Repair the game files first." : server.notices.includes("PACK_MISSING") ? "BepInEx is missing." : undefined;
  return (
    <div className="head-actions">
      {isOff(server) || server.state === "INSTALLING" ? (
        <Button look="primary" busy={start.busy || isActive(server)} unavailable={mayStart ? blocked : NOT_ALLOWED} onClick={() => void start.run()}>Start server</Button>
      ) : (
        <>
          {server.state === "STOPPING" ? (
            can(me, "server.kill", server.id) && <Button look="danger" onClick={() => setAsking("kill")}>Kill server</Button>
          ) : (
            <>
              <Button busy={isActive(server)} unavailable={mayStart && mayStop ? undefined : ""} onClick={() => setAsking("restart")}>Restart server</Button>
              <Button busy={isActive(server)} unavailable={mayStop ? undefined : NOT_ALLOWED} onClick={() => setAsking("stop")}>Stop server</Button>
            </>
          )}
        </>
      )}
      <FormProblem problem={start.problem} />
      {asking && <Confirm key={asking} {...ask[asking]} onClose={() => setAsking(null)} />}
    </div>
  );
}

/** The newest BepInEx, for the page that lists the mods. */
export function UpdatePack({ server, version }: { server: ServerDetail; version: string }) {
  const me = useMe();
  const act = useAct(server);
  const [asking, setAsking] = useState(false);
  const reason = !can(me, "server.install", server.id) ? NOT_ALLOWED : isActive(server) ? "" : isOff(server) ? undefined : "Stop the server first.";
  return (
    <>
      <Button unavailable={reason} onClick={() => setAsking(true)}>Update to {version}</Button>
      {asking && <Confirm {...INSTALLS.pack} run={() => act.install("pack")} onClose={() => setAsking(false)} />}
    </>
  );
}

interface ConfirmProps {
  title: string;
  text: string;
  word: string;
  danger?: boolean;
  run: () => Promise<void>;
  onClose: () => void;
}

function Confirm({ title, text, word, danger = false, run, onClose }: ConfirmProps) {
  const form = useForm(async () => {
    await run();
    onClose();
  });
  return (
    <Dialog title={title} onClose={onClose} actions={<><Button onClick={onClose}>Cancel</Button><Button look={danger ? "danger" : "primary"} busy={form.busy} onClick={() => void form.run()}>{word}</Button></>}>
      <p>{text}</p>
      <FormProblem problem={form.problem} />
    </Dialog>
  );
}

/** The ways out of a failed install, or of mods that no longer fit. */
export function InstallFixes({ server }: { server: ServerDetail }) {
  const me = useMe();
  const act = useAct(server);
  const retry = useForm(() => act.install(server.state === "INSTALL_FAILED" ? "repair" : "pack"));
  const vanilla = useForm(act.vanilla);
  const pack = server.notices.includes("PACK_MISSING");
  const withoutMods = can(me, "server.settings.edit", server.id) && <Button busy={vanilla.busy} onClick={() => void vanilla.run()}>Run without mods</Button>;
  if (isActive(server)) return null;
  if (!pack && server.state !== "INSTALL_FAILED") {
    // After a game update the mods may be what stops the server.
    return server.notices.includes("GAME_UPDATED") && server.runner === "BEPINEX" && isOff(server) && <>{withoutMods}<FormProblem problem={vanilla.problem} /></>;
  }
  return (
    <span className="flex flex-wrap items-center gap-2">
      <Button look="primary" busy={retry.busy} unavailable={can(me, "server.install", server.id) ? undefined : NOT_ALLOWED} onClick={() => void retry.run()}>{pack ? "Try BepInEx again" : "Repair game files"}</Button>
      {pack && withoutMods}
      <FormProblem problem={retry.problem ?? vanilla.problem} />
    </span>
  );
}

/** For a server that was made without mods. */
export function InstallPack({ server }: { server: ServerDetail }) {
  const me = useMe();
  const act = useAct(server);
  const install = useForm(() => act.install("pack"));
  const reason = !can(me, "server.install", server.id) ? NOT_ALLOWED : isOff(server) || isActive(server) ? undefined : "Stop the server first.";
  return (
    <div className="grid justify-items-start gap-2">
      <p>BepInEx, which loads the mods, is not installed on this server.</p>
      <Button busy={install.busy || isActive(server)} unavailable={reason} onClick={() => void install.run()}>Install BepInEx</Button>
      {server.operation?.kind === "INSTALL" && server.operation.state === "FAILED" && <p className="field-error" role="alert">{server.operation.message}</p>}
      <FormProblem problem={install.problem} />
    </div>
  );
}

const INSTALLS: Record<InstallMode, { button: string; title: string; text: string; word: string }> = {
  update: { button: "Update Valheim", title: "Update Valheim?", text: "Gets the newest version from Steam. Players need the same version, and mods may not work until their authors update them. Your world is not changed.", word: "Update Valheim" },
  repair: { button: "Repair game files", title: "Repair the game files?", text: "Checks every file against Steam and downloads what is missing or changed. This can also bring a newer version. Your world, settings and mods stay.", word: "Repair files" },
  pack: { button: "Update BepInEx", title: "Update BepInEx?", text: "Installs the newest BepInEx pack from Thunderstore. Your mods and their settings stay.", word: "Update BepInEx" },
};

export function GameFiles({ server }: { server: ServerDetail }) {
  const me = useMe();
  const act = useAct(server);
  const [asking, setAsking] = useState<InstallMode | "delete" | null>(null);
  const mayInstall = can(me, "server.install", server.id);
  const mayDelete = can(me, "server.delete", server.id);
  if (!mayInstall && !mayDelete) return null;
  const ready = isOff(server) && !isActive(server);
  const modes: InstallMode[] = server.runner === "BEPINEX" ? ["update", "repair", "pack"] : ["update", "repair"];
  return (
    <section className="panel grid gap-3">
      <h2>Game files</h2>
      {!ready && <p className="hint">Available when the server is stopped.</p>}
      <div className="flex flex-wrap gap-2">
        {mayInstall && modes.map((mode) => <Button key={mode} unavailable={ready ? undefined : ""} onClick={() => setAsking(mode)}>{INSTALLS[mode].button}</Button>)}
        {mayDelete && <Button look="danger" unavailable={ready ? undefined : ""} onClick={() => setAsking("delete")}>Delete server</Button>}
      </div>
      {asking === "delete" && <DeleteDialog server={server} onClose={() => setAsking(null)} />}
      {asking && asking !== "delete" && <Confirm {...INSTALLS[asking]} run={() => act.install(asking)} onClose={() => setAsking(null)} />}
    </section>
  );
}

function DeleteDialog({ server, onClose }: { server: ServerDetail; onClose: () => void }) {
  const recent = useRecentSignIn();
  const client = useQueryClient();
  const navigate = useNavigate();
  const toast = useToast();
  const [confirmName, setConfirmName] = useState("");
  const [deleteFiles, setDeleteFiles] = useState(false);
  const form = useForm(async () => {
    await recent(() => unwrap(api.DELETE("/servers/{serverId}", { params: { path: { serverId: server.id }, header: csrf }, body: { confirmName, deleteFiles } })));
    await navigate("/");
    client.removeQueries({ queryKey: ["server", server.id] });
    await client.invalidateQueries({ queryKey: ["servers"] });
    toast(deleteFiles ? "Server and files deleted." : "Server deleted. Its files are still on the machine.");
  });
  return (
    <Dialog
      title={`Delete ${server.name}?`}
      onClose={onClose}
      actions={<><Button onClick={onClose}>Cancel</Button><Button look="danger" type="submit" form="delete-server" busy={form.busy} unavailable={confirmName === server.name ? undefined : ""}>Delete server</Button></>}
    >
      <form id="delete-server" className="grid gap-4" onSubmit={form.submit}>
        <p>It disappears from the panel for everyone. This cannot be undone.</p>
        <Switch checked={deleteFiles} onChange={setDeleteFiles}>Also delete its files, including the world <code>{server.world}</code></Switch>
        <TextField label={`Type "${server.name}" to confirm`} autoComplete="off" value={confirmName} onChange={(event) => setConfirmName(event.target.value)} error={form.fieldErrors["confirmName"]} />
        <FormProblem problem={form.problem} />
      </form>
    </Dialog>
  );
}
