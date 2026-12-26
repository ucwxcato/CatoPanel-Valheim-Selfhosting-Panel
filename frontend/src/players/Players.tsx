import { useQuery, useQueryClient } from "@tanstack/react-query";
import { lazy, Suspense, useState } from "react";
import { api, csrf, ProblemError, toProblem, unwrap, type PlayerList, type Problem } from "../api/client";
import { FormProblem, useForm, useToast } from "../app/feedback";
import { can, useMe } from "../app/session";
import { Conflict } from "../files/Conflict";
import { useEdits, useLeaveWarning } from "../files/useEdits";
import { Button } from "../ui/Button";
import { Choice } from "../ui/Choice";
import { Dialog } from "../ui/Dialog";
import { StateView } from "../ui/StateView";
import { TextField } from "../ui/TextField";
import { idAdvice, platform } from "./ids";

const Editor = lazy(() => import("../files/Editor"));

type Kind = PlayerList["kind"];
const LISTS: Record<Kind, { name: string; text: string; empty: string; file: string }> = {
  admin: { name: "Admins", text: "Admins can kick, ban and use commands in the game.", empty: "No admins yet. Add your own ID to get started.", file: "adminlist.txt" },
  permitted: { name: "Allowed players", text: "If anyone is on this list, everyone else is locked out.", empty: "Nobody is listed, so anyone with the password can join.", file: "permittedlist.txt" },
  banned: { name: "Banned", text: "Banned players can't join.", empty: "Nobody is banned.", file: "bannedlist.txt" },
};
type Change = { add: string } | { remove: string } | { text: string };

export function Players({ serverId }: { serverId: string }) {
  const [kind, setKind] = useState<Kind>("admin");
  const [asText, setAsText] = useState(false);
  const lists = useQuery({ queryKey: ["server", serverId, "lists"], queryFn: () => unwrap(api.GET("/servers/{serverId}/lists", { params: { path: { serverId } } })) });
  const all = lists.data?.lists;
  const list = all?.find((one) => one.kind === kind);
  if (!all || !list) {
    return (
      <section className="panel">
        {lists.isError
          ? <StateView kind="error" title="The player lists did not load" action={<Button onClick={() => void lists.refetch()}>Try again</Button>}>{toProblem(lists.error).title}</StateView>
          : <StateView kind="loading" title="Loading the player lists" />}
      </section>
    );
  }
  const label = (which: Kind) => `${LISTS[which].name} (${all.find((one) => one.kind === which)?.entries.filter((entry) => !entry.duplicate).length ?? 0})`;
  return (
    <section className="panel grid gap-4" aria-label="Player lists">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <Choice label="Player list" labelHidden value={kind} options={[["admin", label("admin")], ["permitted", label("permitted")], ["banned", label("banned")]]} onChange={setKind} />
        {list.text !== undefined && <Button onClick={() => setAsText(!asText)}>{asText ? "Show as list" : "Edit as text"}</Button>}
      </div>
      <p className="tone-muted">{LISTS[kind].text}</p>
      {list.text === undefined
        ? <StateView kind="error" title="This list cannot be read">The file is not text. Download or replace it under Files.</StateView>
        : asText ? <AsText key={kind} serverId={serverId} list={list} text={list.text} /> : <AsList key={kind} serverId={serverId} list={list} />}
    </section>
  );
}

/** Sends a change. The first player on the permitted list needs a yes, for which it waits in [asking]. */
function useChange(serverId: string, list: PlayerList) {
  const client = useQueryClient();
  const [asking, setAsking] = useState<{ yes: () => void; no: () => void } | null>(null);
  const send = async (change: Change, hash: string, confirmLockout = false): Promise<boolean> => {
    try {
      const next = await unwrap(api.PUT("/servers/{serverId}/lists/{list}", {
        params: { path: { serverId, list: list.kind }, header: { ...csrf, "If-Match": hash } }, body: { ...change, ...(confirmLockout && { confirmLockout }) },
      }));
      client.setQueryData(["server", serverId, "lists"], next);
      return true;
    } catch (error) {
      if (!(error instanceof ProblemError) || error.problem.code !== "LOCKS_OUT") throw error;
      const yes = await new Promise<boolean>((answer) => setAsking({ yes: () => answer(true), no: () => answer(false) }));
      setAsking(null);
      return yes && send(change, hash, true);
    }
  };
  const question = asking && (
    <Dialog title="Lock out everyone else?" onClose={asking.no} actions={<><Button onClick={asking.no}>Cancel</Button><Button look="primary" onClick={asking.yes}>Add and lock</Button></>}>
      <p>The allowed list is empty now, so anyone with the password can join. After this, only players on the list can.</p>
    </Dialog>
  );
  return { send, question };
}

const NOTES: Partial<Record<NonNullable<PlayerList["entries"][number]["problem"]>, string>> = {
  WRONG_CASE: "The capitals are wrong, so this has no effect.",
  BAD_NUMBER: "This ID is not complete, so it has no effect.",
  NOT_AN_ID: "This is not a player ID, so it has no effect. The game writes such a line when a ban finds nobody.",
};

function AsList({ serverId, list }: { serverId: string; list: PlayerList }) {
  const me = useMe();
  const client = useQueryClient();
  const toast = useToast();
  const mayEdit = can(me, "server.lists.edit", serverId);
  const [typed, setTyped] = useState("");
  const [advice, setAdvice] = useState<ReturnType<typeof idAdvice>>(null);
  const { send, question } = useChange(serverId, list);
  const guarded = async (change: Change, done: string) => {
    try {
      const changed = await send(change, list.hash);
      if (changed) toast(done);
      return changed;
    } catch (error) {
      if (error instanceof ProblemError && error.problem.code === "CHANGED_ON_DISK") await client.invalidateQueries({ queryKey: ["server", serverId, "lists"] });
      throw error;
    }
  };
  const put = async (id: string) => {
    setAdvice(null);
    if (await guarded({ add: id }, `Added ${id}. The game notices within about 10 seconds.`)) setTyped("");
  };
  const add = useForm(async () => {
    const problem = idAdvice(typed);
    setAdvice(problem);
    if (problem) return;
    await put(typed.trim());
  });
  const suggested = useForm(async () => { if (advice?.use) await put(advice.use); });
  const problem = add.problem ?? suggested.problem;
  return (
    <>
      {mayEdit ? (
        <form className="flex flex-wrap items-start gap-3" onSubmit={add.submit}>
          <TextField label="Add a player" placeholder="Steam_, Xbox_ or V_ and the ID" autoComplete="off" spellCheck={false} value={typed} onChange={(event) => setTyped(event.target.value)} error={advice?.text ?? add.fieldErrors["add"]} />
          <div className="flex flex-wrap gap-2 min-[761px]:pt-7">
            <Button type="submit" look="primary" busy={add.busy}>Add player</Button>
            {advice?.use && <Button busy={suggested.busy} onClick={() => void suggested.run()}>Add as {advice.use}</Button>}
          </div>
        </form>
      ) : <p className="tone-muted">You can see this list but not change it.</p>}
      <ListProblem problem={problem} />
      {list.entries.length === 0 ? <StateView kind="empty" title={LISTS[list.kind].empty} /> : (
        <table className="stack">
          <thead><tr><th scope="col">Player ID</th><th scope="col">Platform</th><th scope="col"><span className="sr-only">Remove</span></th></tr></thead>
          <tbody>
            {list.entries.map((entry, index) => {
              const other = list.kind === "admin" ? "banned" : "admin";
              const notes = [
                entry.spaced && "There are spaces around this ID, so the game does not recognise it.",
                entry.duplicate && "Listed more than once.",
                entry.problem && NOTES[entry.problem],
                list.kind !== "permitted" && entry.alsoOn.includes(other) && `Also under ${LISTS[other].name}.`,
              ].filter((note) => typeof note === "string");
              return (
                // The same line may be in the file twice.
                // oxlint-disable-next-line react/no-array-index-key
                <tr key={`${index} ${entry.id}`}>
                  <td data-label="Player ID"><span className="break-all"><code>{entry.id}</code>{notes.map((note) => <span key={note} className="hint tone-mead block">{note}</span>)}</span></td>
                  <td data-label="Platform" className="tone-muted">{platform(entry.id)}</td>
                  <td>{mayEdit && <Remove id={entry.id} onRemove={async () => void await guarded({ remove: entry.id }, `Removed ${entry.id}.`)} />}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
      {question}
    </>
  );
}

function ListProblem({ problem }: { problem: Problem | null }) {
  if (problem?.code !== "CHANGED_ON_DISK") return <FormProblem problem={problem} />;
  return <p className="field-error" role="alert">The list changed in the meantime, so nothing was saved. This is how it is now. Try again.</p>;
}

function Remove({ id, onRemove }: { id: string; onRemove: () => Promise<void> }) {
  const form = useForm(onRemove);
  return (
    <>
      <Button aria-label={`Remove ${id}`} busy={form.busy} onClick={() => void form.run()}>Remove</Button>
      <ListProblem problem={form.problem} />
    </>
  );
}

function AsText({ serverId, list, text }: { serverId: string; list: PlayerList; text: string }) {
  const me = useMe();
  const client = useQueryClient();
  const toast = useToast();
  const mayEdit = can(me, "server.lists.edit", serverId);
  const { name, file } = LISTS[list.kind];
  const [edits, setEdits] = useEdits<{ hash: string; base: string; text: string }>("list", serverId, list.kind);
  const [conflict, setConflict] = useState<PlayerList | null>(null);
  const now = edits?.text ?? text;
  useLeaveWarning(edits !== null);
  const { send, question } = useChange(serverId, list);
  const save = async (hash: string) => {
    if (!await send({ text: now }, hash)) return;
    setEdits(null);
    setConflict(null);
    toast("List saved.");
  };
  const saving = useForm(async () => {
    if (!edits) return;
    try {
      await save(edits.hash);
    } catch (error) {
      if (!(error instanceof ProblemError) || error.problem.code !== "CHANGED_ON_DISK") throw error;
      const { lists } = await unwrap(api.GET("/servers/{serverId}/lists", { params: { path: { serverId } } }));
      setConflict(lists.find((one) => one.kind === list.kind) ?? null);
    }
  });
  const overwriting = useForm(async () => { if (conflict) await save(conflict.hash); });
  const change = (next: string) => {
    const from = edits ?? { hash: list.hash, base: text, text };
    setEdits(next === from.base ? null : { ...from, text: next });
  };
  return (
    <>
      <p className="hint">One ID per line. Lines that start with // are comments.</p>
      <Suspense fallback={<StateView kind="loading" title="Opening the editor" />}>
        <Editor label={`${name} as text`} name={file} text={now} readOnly={!mayEdit} onChange={change} onSave={() => void saving.run()} />
      </Suspense>
      {mayEdit && (
        <div className="flex flex-wrap items-center gap-2">
          <output className="mr-auto">{edits ? "Not saved yet" : "No unsaved changes"}</output>
          {edits && <Button onClick={() => setEdits(null)}>Undo my changes</Button>}
          <Button look="primary" busy={saving.busy} unavailable={edits ? undefined : ""} onClick={() => void saving.run()}>Save list</Button>
        </div>
      )}
      <FormProblem problem={saving.problem ?? overwriting.problem} />
      {conflict && edits && (
        <Conflict
          name={file} base={edits.base} mine={edits.text} theirs={conflict.text ?? ""} busy={overwriting.busy}
          onMine={() => void overwriting.run()} onClose={() => setConflict(null)}
          onTheirs={() => { setEdits(null); setConflict(null); void client.invalidateQueries({ queryKey: ["server", serverId, "lists"] }); }}
        />
      )}
      {question}
    </>
  );
}
