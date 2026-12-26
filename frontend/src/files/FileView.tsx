import { useQuery, useQueryClient } from "@tanstack/react-query";
import { lazy, Suspense, useState } from "react";
import { api, csrf, ProblemError, toProblem, unwrap, type FileContent, type ServerDetail } from "../api/client";
import { FormProblem, useForm, useToast } from "../app/feedback";
import { Button } from "../ui/Button";
import { Choice } from "../ui/Choice";
import { Dialog } from "../ui/Dialog";
import { Notice } from "../ui/Notice";
import { StateView } from "../ui/StateView";
import { ConfigForm } from "./ConfigForm";
import { Conflict, Diff } from "./Conflict";
import { nameOf, sizeText } from "./helpers";
import { useEdits, useLeaveWarning } from "./useEdits";

// Large, and most visits never open a file.
const Editor = lazy(() => import("./Editor"));

export const downloadUrl = (serverId: string, path: string) => `/api/v1/servers/${serverId}/files/download?path=${encodeURIComponent(path)}`;

export function FileView({ server, path }: { server: ServerDetail; path: string }) {
  const file = useQuery({
    queryKey: ["server", server.id, "file", path],
    queryFn: () => unwrap(api.GET("/servers/{serverId}/files/content", { params: { path: { serverId: server.id }, query: { path } } })),
    // A new text under someone's hands would be worse than an old one. Saving finds out.
    refetchOnWindowFocus: false,
  });
  const isConfig = path.startsWith("game/BepInEx/config/") && path.endsWith(".cfg");
  const [asText, setAsText] = useState(false);
  if (!file.data) {
    const problem = file.isError ? toProblem(file.error) : null;
    if (problem?.status === 404) return <StateView kind="empty" title="This file is not there any more" />;
    if (problem) return <StateView kind="error" title="The file did not open" action={<Button onClick={() => void file.refetch()}>Try again</Button>}>{problem.title}</StateView>;
    return <StateView kind="loading" title="Opening the file" />;
  }
  const { text, noText, size, changeBlocked } = file.data;
  if (text === undefined) {
    return (
      <StateView kind="empty" title={noText === "TOO_LARGE" ? "This file is too large to open here" : "This is not a text file"} action={<a className="btn" href={downloadUrl(server.id, path)}>Download, {sizeText(size)}</a>}>
        You can download it instead.
      </StateView>
    );
  }
  const running = server.state !== "STOPPED" && server.state !== "CRASHED";
  return (
    <>
      {changeBlocked && <p className="tone-muted">{changeBlocked}</p>}
      {isConfig && !changeBlocked && running && (
        <Notice kind="warning">The server is running. It uses changes after a restart, and a mod may write its own settings over them when it stops. Stop the server first to be sure.</Notice>
      )}
      {isConfig && <Choice label="Show as" labelHidden value={asText ? "text" : "form"} options={[["form", "Settings"], ["text", "Text"]]} onChange={(value) => setAsText(value === "text")} />}
      {isConfig && !asText
        ? <ConfigForm serverId={server.id} path={path} />
        : <TextView key={path} serverId={server.id} path={path} file={file.data} text={text} />}
    </>
  );
}

interface TextEdits {
  hash: string;
  base: string;
  text: string;
}

function TextView({ serverId, path, file, text }: { serverId: string; path: string; file: FileContent; text: string }) {
  const client = useQueryClient();
  const toast = useToast();
  const [edits, setEdits] = useEdits<TextEdits>("file", serverId, path);
  const [theirs, setTheirs] = useState<FileContent | null>(null);
  const [history, setHistory] = useState(false);
  const readOnly = file.changeBlocked !== undefined;
  const now = edits?.text ?? text;
  const unsaved = edits !== null && edits.text !== edits.base;
  useLeaveWarning(unsaved);
  const where = { params: { path: { serverId }, query: { path } } };
  const show = (next: FileContent) => {
    client.setQueryData(["server", serverId, "file", path], next);
    void client.invalidateQueries({ queryKey: ["server", serverId, "folder"] });
    void client.invalidateQueries({ queryKey: ["server", serverId, "config", path] });
    void client.invalidateQueries({ queryKey: ["server", serverId, "versions", path] });
    setEdits(null);
    setTheirs(null);
  };
  const change = (next: string) => {
    const from = edits ?? { hash: file.hash, base: text, text };
    setEdits(next === from.base ? null : { ...from, text: next });
  };
  const write = async (hash: string) => {
    show(await unwrap(api.PUT("/servers/{serverId}/files/content", { params: { path: { serverId }, query: { path }, header: { ...csrf, "If-Match": hash } }, body: { text: now } })));
    toast(`Saved ${nameOf(path)}.`);
  };
  const saving = useForm(async () => {
    if (!unsaved) return;
    try {
      await write(edits.hash);
    } catch (error) {
      if (!(error instanceof ProblemError) || error.problem.code !== "CHANGED_ON_DISK") throw error;
      setTheirs(await unwrap(api.GET("/servers/{serverId}/files/content", where)));
    }
  });
  const overwriting = useForm(async () => {
    if (theirs) await write(theirs.hash);
  });
  return (
    <>
      <Suspense fallback={<StateView kind="loading" title="Opening the editor" />}>
        <Editor label={`Contents of ${nameOf(path)}`} name={path} text={now} readOnly={readOnly} onChange={change} onSave={() => void saving.run()} />
      </Suspense>
      <div className="flex flex-wrap items-center gap-2">
        <output className="mr-auto">{readOnly ? "" : unsaved ? "Not saved yet" : "No unsaved changes"}</output>
        <Button onClick={() => setHistory(true)}>Earlier versions</Button>
        {unsaved && <Button onClick={() => setEdits(null)}>Undo my changes</Button>}
        {!readOnly && <Button look="primary" busy={saving.busy} unavailable={unsaved ? undefined : ""} onClick={() => void saving.run()}>Save file</Button>}
      </div>
      <FormProblem problem={saving.problem ?? overwriting.problem} />
      {theirs && edits && (theirs.text === undefined
        ? <Notice kind="error">This file is not text any more, so your changes cannot be saved here.</Notice>
        : (
          <Conflict
            name={nameOf(path)} base={edits.base} mine={edits.text} theirs={theirs.text} busy={overwriting.busy}
            onMine={() => void overwriting.run()} onTheirs={() => show(theirs)} onClose={() => setTheirs(null)}
          />
        ))}
      {history && <Versions serverId={serverId} path={path} current={now} onUse={readOnly ? undefined : change} onClose={() => setHistory(false)} />}
    </>
  );
}

interface VersionsProps {
  serverId: string;
  path: string;
  current: string;
  onUse: ((text: string) => void) | undefined;
  onClose: () => void;
}

function Versions({ serverId, path, current, onUse, onClose }: VersionsProps) {
  const [chosen, setChosen] = useState<string | null>(null);
  const list = useQuery({ queryKey: ["server", serverId, "versions", path], queryFn: () => unwrap(api.GET("/servers/{serverId}/files/versions", { params: { path: { serverId }, query: { path } } })) });
  const versions = list.data?.versions ?? [];
  const selected = chosen ?? versions[0]?.id ?? null;
  const version = useQuery({
    queryKey: ["server", serverId, "version", selected], enabled: selected !== null, staleTime: Infinity,
    queryFn: () => unwrap(api.GET("/servers/{serverId}/files/versions/{versionId}", { params: { path: { serverId, versionId: selected ?? "" } } })),
  });
  const use = () => {
    if (version.data) onUse?.(version.data.text);
    onClose();
  };
  return (
    <Dialog
      wide
      title="Earlier versions"
      onClose={onClose}
      actions={<><Button onClick={onClose}>Close</Button>{onUse && version.data && <Button look="primary" onClick={use}>Put this one in the editor</Button>}</>}
    >
      <div className="grid gap-4">
        {list.isError && <StateView kind="error" title="They did not load">{toProblem(list.error).title}</StateView>}
        {list.isPending && <StateView kind="loading" title="Loading earlier versions" />}
        {list.data && versions.length === 0 && <StateView kind="empty" title="None yet">The panel keeps the last 10 texts that were replaced here. It does not see what mods write themselves.</StateView>}
        {versions.length > 0 && (
          <div className="field">
            <label className="field-label" htmlFor="version">Replaced on</label>
            <select id="version" className="input" value={selected ?? ""} onChange={(event) => setChosen(event.target.value)}>
              {versions.map((it) => <option key={it.id} value={it.id}>{new Date(it.replacedAt).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" })}{it.replacedBy ? ` by ${it.replacedBy}` : ""}</option>)}
            </select>
          </div>
        )}
        {version.data && <><h3>What going back would change</h3><Diff from={current} to={version.data.text} /></>}
      </div>
    </Dialog>
  );
}
