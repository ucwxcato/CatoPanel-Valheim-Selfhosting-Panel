import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState, type DragEvent } from "react";
import { Link, useSearchParams } from "react-router";
import { api, csrf, ProblemError, toProblem, unwrap, upload, type FileEntry, type ServerDetail } from "../api/client";
import { FormProblem, useForm, useToast } from "../app/feedback";
import { can, useMe } from "../app/session";
import { Button } from "../ui/Button";
import { Dialog } from "../ui/Dialog";
import { StateView } from "../ui/StateView";
import { TextField } from "../ui/TextField";
import { inFolder, nameOf, nameProblem, parentOf, sizeText } from "./helpers";
import { downloadUrl, FileView } from "./FileView";
import { SftpDialog } from "./Sftp";

/** Rendering thousands of rows is slow, and nobody reads them. */
const FIRST_ROWS = 300;

export function Files({ server }: { server: ServerDetail }) {
  const [params] = useSearchParams();
  const open = params.get("open");
  const folder = open ? parentOf(open) : (params.get("in") ?? "");
  const parts = folder ? folder.split("/") : [];
  const me = useMe();
  const [connecting, setConnecting] = useState(false);
  const client = useQueryClient();
  // What may be changed depends on whether the server runs, and mods write their settings when it stops. It counts as stopped only once the action has finished.
  const { id, state, operation } = server;
  const moment = `${state} ${operation?.id} ${operation?.finishedAt}`;
  const seen = useRef(moment);
  useEffect(() => {
    if (seen.current === moment) return;
    seen.current = moment;
    for (const what of ["folder", "file", "config"]) void client.invalidateQueries({ queryKey: ["server", id, what] });
  }, [client, id, moment]);
  return (
    <section className="panel grid gap-4" aria-label="Files">
      <div className="flex flex-wrap items-center gap-2">
        <nav className="crumbs mr-auto" aria-label="Folder">
          <Link to="?">{server.name}</Link>
          {parts.map((part, index) => {
            const path = parts.slice(0, index + 1).join("/");
            return <span key={path}>/ <Link to={`?in=${encodeURIComponent(path)}`}>{part}</Link></span>;
          })}
          {open && <span>/ <b>{nameOf(open)}</b></span>}
        </nav>
        {can(me, "server.sftp", id) && <Button onClick={() => setConnecting(true)}>Connect with SFTP</Button>}
      </div>
      {connecting && <SftpDialog server={server} onClose={() => setConnecting(false)} />}
      {open ? <FileView key={open} server={server} path={open} /> : <Folder key={folder} server={server} path={folder} />}
    </section>
  );
}

type Naming = { kind: "folder" | "file" } | { kind: "rename" | "extract"; entry: FileEntry };
type Asking = Naming | { kind: "delete"; entry: FileEntry };

interface Sending {
  name: string;
  part: number;
  left: number;
  stop: () => void;
}

function Folder({ server, path }: { server: ServerDetail; path: string }) {
  const me = useMe();
  const client = useQueryClient();
  const toast = useToast();
  const [asking, setAsking] = useState<Asking | null>(null);
  const [all, setAll] = useState(false);
  const [sending, setSending] = useState<Sending | null>(null);
  const [failures, setFailures] = useState<string[]>([]);
  const [taken, setTaken] = useState<File[]>([]);
  const [over, setOver] = useState(false);
  const picker = useRef<HTMLInputElement>(null);
  const folder = useQuery({
    queryKey: ["server", server.id, "folder", path],
    queryFn: () => unwrap(api.GET("/servers/{serverId}/files", { params: { path: { serverId: server.id }, query: { path } } })),
  });
  const refresh = () => client.invalidateQueries({ queryKey: ["server", server.id, "folder"] });

  const send = async (files: File[], replace = false) => {
    setFailures([]);
    setTaken([]);
    const [problems, exists, done]: [string[], File[], string[]] = [[], [], []];
    let stopped = false;
    for (const [index, file] of files.entries()) {
      if (stopped) break;
      const abort = new AbortController();
      const stop = () => { stopped = true; abort.abort(); };
      const show = (part: number) => setSending({ name: file.name, part, left: files.length - index - 1, stop });
      show(0);
      try {
        await upload(server.id, inFolder(path, file.name), file, replace, show, abort.signal);
        done.push(file.name);
      } catch (error) {
        if (abort.signal.aborted) break;
        if (error instanceof ProblemError && error.problem.code === "EXISTS") exists.push(file);
        else problems.push(`${file.name}: ${toProblem(error).title}`);
      }
    }
    setSending(null);
    setFailures(problems);
    setTaken(exists);
    if (done.length > 0) toast(done.length === 1 ? `Uploaded ${done[0]}.` : `Uploaded ${done.length} files.`);
    await refresh();
  };
  const drop = (event: DragEvent) => {
    event.preventDefault();
    setOver(false);
    if (mayAdd && !sending) void send([...event.dataTransfer.files]);
  };

  if (!folder.data) {
    const problem = folder.isError ? toProblem(folder.error) : null;
    if (problem?.status === 404) return <StateView kind="empty" title="This folder is not there">It appears once something is saved in it, or it was deleted.</StateView>;
    if (problem?.status === 403) return <StateView kind="denied" title="You can't open this folder">{problem.title}</StateView>;
    if (problem) return <StateView kind="error" title="The folder did not load" action={<Button onClick={() => void folder.refetch()}>Try again</Button>}>{problem.title}</StateView>;
    return <StateView kind="loading" title="Loading the folder" />;
  }
  const { addBlocked, freeBytes } = folder.data;
  const edit = can(me, "server.files.edit", server.id);
  const mayAdd = edit && addBlocked === undefined;
  const entries = folder.data.entries.toSorted((a, b) => Number(b.kind === "FOLDER") - Number(a.kind === "FOLDER") || a.name.localeCompare(b.name, undefined, { numeric: true }));
  const rows = all ? entries : entries.slice(0, FIRST_ROWS);
  return (
    <div className={over && mayAdd ? "grid gap-4 dropping" : "grid gap-4"} onDragOver={(event) => { event.preventDefault(); setOver(true); }} onDragLeave={() => setOver(false)} onDrop={drop}>
      {mayAdd && (
        <div className="flex flex-wrap items-center gap-2">
          <span className="hint mr-auto">{sizeText(freeBytes)} free on this machine. You can also drop files here.</span>
          <Button onClick={() => setAsking({ kind: "folder" })}>New folder</Button>
          <Button onClick={() => setAsking({ kind: "file" })}>New file</Button>
          <Button look="primary" busy={sending !== null} onClick={() => picker.current?.click()}>Upload files</Button>
          <input
            ref={picker} type="file" multiple hidden aria-label="Files to upload"
            onChange={(event) => {
              const files = [...(event.target.files ?? [])];
              event.target.value = "";
              if (files.length > 0) void send(files);
            }}
          />
        </div>
      )}
      {!edit && <p className="tone-muted">You can open files but not change them.</p>}
      {edit && path !== "" && addBlocked && <p className="tone-muted">{addBlocked}</p>}
      {sending && (
        <div className="notice notice-tip" aria-live="polite">
          <div>
            <label htmlFor="sending">Uploading {sending.name}{sending.left > 0 && `, then ${sending.left} more`}</label>
            <progress id="sending" className="progress" max={1} value={sending.part} />
          </div>
          <Button onClick={sending.stop}>Cancel</Button>
        </div>
      )}
      {taken.length > 0 && (
        <div className="notice" aria-live="polite">
          <div>{taken.length === 1 ? `${taken[0]?.name} is already here.` : `${taken.length} of these files are already here: ${taken.slice(0, 5).map((file) => file.name).join(", ")}${taken.length > 5 ? " and more" : ""}.`} Replacing cannot be undone, except for small text files.</div>
          <Button onClick={() => setTaken([])}>Leave as it is</Button>
          <Button look="danger" onClick={() => void send(taken, true)}>{taken.length === 1 ? "Replace it" : "Replace them"}</Button>
        </div>
      )}
      {failures.length > 0 && <div className="notice notice-bad" role="alert"><ul>{failures.map((text) => <li key={text}>{text}</li>)}</ul></div>}
      {entries.length === 0 ? <StateView kind="empty" title="This folder is empty" /> : (
        <table className="stack file-rows">
          <thead><tr><th scope="col">Name</th><th scope="col">Size</th><th scope="col">Changed</th><th scope="col"><span className="sr-only">Actions</span></th></tr></thead>
          <tbody>
            {rows.map((entry) => <Row key={entry.name} serverId={server.id} folder={path} entry={entry} onAsk={setAsking} />)}
          </tbody>
        </table>
      )}
      {rows.length < entries.length && <div><Button onClick={() => setAll(true)}>Show all {entries.length}</Button></div>}
      {asking && <Ask server={server} folder={path} asking={asking} onDone={refresh} onClose={() => setAsking(null)} />}
    </div>
  );
}

function Row({ serverId, folder, entry, onAsk }: { serverId: string; folder: string; entry: FileEntry; onAsk: (asking: Asking) => void }) {
  const path = inFolder(folder, entry.name);
  const isFolder = entry.kind === "FOLDER";
  const special = entry.kind === "SPECIAL";
  const mayChange = entry.changeBlocked === undefined;
  return (
    <tr>
      <td data-label="Name">
        {special ? <><span>{entry.name}</span><span className="hint block">{entry.changeBlocked}</span></> : <Link className="file-name" to={isFolder ? `?in=${encodeURIComponent(path)}` : `?open=${encodeURIComponent(path)}`}>{entry.name}{isFolder && "/"}</Link>}
      </td>
      <td data-label="Size" className="tone-muted">{entry.kind === "FILE" ? sizeText(entry.size) : ""}</td>
      <td data-label="Changed" className="tone-muted">{special ? "" : new Date(entry.modifiedAt).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" })}</td>
      <td>
        {!special && folder !== "" && (
          <span className="inline-flex flex-wrap justify-end gap-2">
            {mayChange && entry.name.toLowerCase().endsWith(".zip") && <Button aria-label={`Unpack ${entry.name}`} onClick={() => onAsk({ kind: "extract", entry })}>Unpack</Button>}
            <a className="btn" aria-label={`Download ${entry.name}`} href={downloadUrl(serverId, path)}>Download</a>
            {mayChange && <Button aria-label={`Rename or move ${entry.name}`} onClick={() => onAsk({ kind: "rename", entry })}>Rename</Button>}
            {mayChange && <Button aria-label={`Delete ${entry.name}`} onClick={() => onAsk({ kind: "delete", entry })}>Delete</Button>}
          </span>
        )}
      </td>
    </tr>
  );
}

interface AskProps {
  server: ServerDetail;
  folder: string;
  asking: Asking;
  onDone: () => Promise<unknown>;
  onClose: () => void;
}

function Ask({ server, folder, asking, onDone, onClose }: AskProps) {
  if (asking.kind === "delete") return <DeleteFile server={server} path={inFolder(folder, asking.entry.name)} isFolder={asking.entry.kind === "FOLDER"} onDone={onDone} onClose={onClose} />;
  return <NameDialog server={server} folder={folder} asking={asking} onDone={onDone} onClose={onClose} />;
}

function NameDialog({ server, folder, asking, onDone, onClose }: Omit<AskProps, "asking"> & { asking: Naming }) {
  const toast = useToast();
  const [, setParams] = useSearchParams();
  const entry = "entry" in asking ? asking.entry : null;
  const [name, setName] = useState(asking.kind === "rename" ? (entry?.name ?? "") : asking.kind === "extract" ? (entry?.name.replace(/\.zip$/i, "") ?? "") : "");
  const [target, setTarget] = useState(folder);
  const [wrong, setWrong] = useState<string>();
  const words = {
    folder: { title: "New folder", label: "Folder name", button: "Create folder" },
    file: { title: "New file", label: "File name", button: "Create file" },
    rename: { title: `Rename or move ${entry?.name}`, label: "Name", button: "Rename" },
    extract: { title: `Unpack ${entry?.name}`, label: "Into a new folder called", button: "Unpack" },
  }[asking.kind];
  const params = { path: { serverId: server.id }, header: csrf };
  const form = useForm(async () => {
    const typed = name.trim();
    const problem = nameProblem(typed);
    setWrong(problem);
    if (problem) return;
    const path = inFolder(asking.kind === "rename" ? target.trim().replace(/^\/+|\/+$/g, "") : folder, typed);
    const from = inFolder(folder, entry?.name ?? "");
    if (asking.kind === "folder") await unwrap(api.POST("/servers/{serverId}/files/mkdir", { params, body: { path } }));
    if (asking.kind === "file") await unwrap(api.PUT("/servers/{serverId}/files/content", { params: { path: params.path, query: { path }, header: { ...csrf, "If-Match": "none" } }, body: { text: "" } }));
    if (asking.kind === "rename" && path !== from) await unwrap(api.POST("/servers/{serverId}/files/move", { params, body: { from, to: path } }));
    if (asking.kind === "extract") await unwrap(api.POST("/servers/{serverId}/files/extract", { params, body: { path: from, to: path } }));
    await onDone();
    onClose();
    if (asking.kind === "file") setParams({ open: path });
    else toast({ folder: `Created ${typed}.`, rename: `Renamed to ${typed}.`, extract: `Unpacked into ${typed}.` }[asking.kind]);
  });
  return (
    <Dialog title={words.title} onClose={onClose} actions={<><Button onClick={onClose}>Cancel</Button><Button look="primary" type="submit" form="name-file" busy={form.busy}>{words.button}</Button></>}>
      <form id="name-file" className="grid gap-4" onSubmit={form.submit}>
        <TextField label={words.label} autoComplete="off" spellCheck={false} value={name} onChange={(event) => setName(event.target.value)} error={wrong} />
        {asking.kind === "rename" && <TextField label="In the folder" hint="Change this to move it." autoComplete="off" spellCheck={false} value={target} onChange={(event) => setTarget(event.target.value)} />}
        <FormProblem problem={form.problem} />
      </form>
    </Dialog>
  );
}

function DeleteFile({ server, path, isFolder, onDone, onClose }: { server: ServerDetail; path: string; isFolder: boolean; onDone: () => Promise<unknown>; onClose: () => void }) {
  const toast = useToast();
  const name = nameOf(path);
  const count = useQuery({
    queryKey: ["server", server.id, "count", path], enabled: isFolder, gcTime: 0,
    queryFn: () => unwrap(api.GET("/servers/{serverId}/files/count", { params: { path: { serverId: server.id }, query: { path } } })),
  });
  const form = useForm(async () => {
    await unwrap(api.POST("/servers/{serverId}/files/delete", { params: { path: { serverId: server.id }, header: csrf }, body: { path } }));
    await onDone();
    onClose();
    toast(`Deleted ${name}.`);
  });
  const files = count.data?.files;
  const inside = files === undefined ? "everything in it" : files === 1 ? "the 1 file in it" : `the ${files} files in it, ${sizeText(count.data?.bytes ?? 0)}`;
  return (
    <Dialog title={`Delete ${name}?`} onClose={onClose} actions={<><Button onClick={onClose}>Cancel</Button><Button look="danger" busy={form.busy} onClick={() => void form.run()}>{isFolder ? "Delete folder" : "Delete file"}</Button></>}>
      <p>{isFolder ? `This deletes the folder and ${inside}.` : "This deletes the file."} There is no recycle bin.</p>
      <FormProblem problem={form.problem} />
    </Dialog>
  );
}
