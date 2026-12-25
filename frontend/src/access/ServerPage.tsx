import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { useParams } from "react-router";
import { api, csrf, toProblem, unwrap, type Invite, type Member, type Scope } from "../api/client";
import { FormProblem, useForm, useRecentSignIn, useTitle, useToast } from "../app/feedback";
import { can, useMe } from "../app/session";
import { TwoFactorHint } from "../app/Shell";
import { Button } from "../ui/Button";
import { CopyField } from "../ui/CopyField";
import { Dialog } from "../ui/Dialog";
import { Knot } from "../ui/Knot";
import { ServerStateMark } from "../ui/ServerStateMark";
import { StateView } from "../ui/StateView";
import { SERVER_STATES } from "../ui/states";
import { TextField } from "../ui/TextField";
import { roleName, type Preset } from "./scopes";
import { ScopeForm } from "./ScopeForm";

export function ServerPage() {
  const { serverId = "" } = useParams();
  const me = useMe();
  const server = useQuery({ queryKey: ["server", serverId], queryFn: () => unwrap(api.GET("/servers/{serverId}", { params: { path: { serverId } } })) });
  useTitle(server.data?.name ?? "Server");
  if (server.isPending) return <div className="page"><StateView kind="loading" title="Loading the server" /></div>;
  if (server.isError) {
    const problem = toProblem(server.error);
    return (
      <div className="page">
        {problem.status === 404
          ? <StateView kind="denied" title="You can't open this server">It was deleted, or your access was removed.</StateView>
          : <StateView kind="error" title="The server did not load" action={<Button onClick={() => void server.refetch()}>Try again</Button>}>{problem.title}</StateView>}
      </div>
    );
  }
  return (
    <>
      <header className="lintel">
        <Knot tone={SERVER_STATES[server.data.state].tone} />
        <div className="head">
          <h1 className="font-display text-3xl">{server.data.name}</h1>
          <ServerStateMark state={server.data.state} />
        </div>
      </header>
      <div className="page">
        <TwoFactorHint />
        {can(me, "server.users.view", serverId)
          ? <Access key={serverId} serverId={serverId} />
          : <StateView kind="empty" title="Nothing to show yet">You have access to this server. Its console and controls are not built yet.</StateView>}
      </div>
    </>
  );
}

type Editing = { kind: "invite" } | { kind: "member"; member: Member } | { kind: "withdraw"; invite: Invite };

function Access({ serverId }: { serverId: string }) {
  const me = useMe();
  const manage = can(me, "server.users.manage", serverId);
  const path = { params: { path: { serverId } } };
  const members = useQuery({ queryKey: ["server", serverId, "members"], queryFn: () => unwrap(api.GET("/servers/{serverId}/members", path)) });
  const invites = useQuery({ queryKey: ["server", serverId, "invites"], enabled: manage, queryFn: () => unwrap(api.GET("/servers/{serverId}/invites", path)) });
  const presets = useQuery({ queryKey: ["presets"], staleTime: Infinity, queryFn: () => unwrap(api.GET("/access/presets")) });
  const [editing, setEditing] = useState<Editing | null>(null);
  const close = () => setEditing(null);

  const failed = members.error ?? presets.error ?? invites.error;
  if (failed) {
    const retry = () => void Promise.all([members.refetch(), presets.refetch(), manage && invites.refetch()]);
    return <section className="panel"><StateView kind="error" title="Access did not load" action={<Button onClick={retry}>Try again</Button>}>{toProblem(failed).title}</StateView></section>;
  }
  if (!members.data || !presets.data || (manage && !invites.data)) return <section className="panel"><StateView kind="loading" title="Loading who has access" /></section>;

  const role = (member: Member) => (member.panelAdmin ? "Panel admin" : roleName(member.scopes, presets.data));
  const why = (member: Member) => {
    if (member.userId === me.id) return "This is you.";
    if (member.panelAdmin && member.scopes.length === 0) return "Set under People.";
    if (member.panelAdmin && !can(me, "admin")) return "Only an admin can change this.";
    return manage ? undefined : "You need permission to change access.";
  };
  return (
    <section className="panel grid gap-4" aria-labelledby="access-title">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 id="access-title">Access</h2>
          <p className="tone-muted">People who can use this server in CatoPanel.</p>
        </div>
        {manage && <Button look="primary" onClick={() => setEditing({ kind: "invite" })}>Invite someone</Button>}
      </div>
      <table className="stack">
        <thead><tr><th scope="col">Person</th><th scope="col">Role</th><th scope="col">Two-factor</th><th scope="col"><span className="sr-only">Change</span></th></tr></thead>
        <tbody>
          {members.data.members.map((member) => (
            <tr key={member.userId}>
              <td data-label="Person"><b>{member.username}</b>{member.disabled && <span className="tag ml-2">Account off</span>}</td>
              <td data-label="Role">{role(member)}</td>
              <td data-label="Two-factor">{member.twoFactorEnabled ? "On" : "Off"}</td>
              <td>{why(member) ? <span className="hint">{why(member)}</span> : <Button aria-label={`Change access for ${member.username}`} onClick={() => setEditing({ kind: "member", member })}>Change access</Button>}</td>
            </tr>
          ))}
          {invites.data?.map((invite) => (
            <tr key={invite.id}>
              <td data-label="Person"><b>{invite.label}</b></td>
              <td data-label="Role">{roleName(invite.scopes, presets.data)}, invited</td>
              <td><span className="hint">Link works until {new Date(invite.expiresAt).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" })}</span></td>
              <td><Button aria-label={`Withdraw the invite for ${invite.label}`} onClick={() => setEditing({ kind: "withdraw", invite })}>Withdraw</Button></td>
            </tr>
          ))}
        </tbody>
      </table>
      {editing?.kind === "invite" && <InviteDialog serverId={serverId} presets={presets.data} grantable={members.data.grantable} onClose={close} />}
      {editing?.kind === "member" && <MemberDialog serverId={serverId} member={editing.member} presets={presets.data} grantable={members.data.grantable} onClose={close} />}
      {editing?.kind === "withdraw" && <WithdrawDialog serverId={serverId} invite={editing.invite} onClose={close} />}
    </section>
  );
}

interface DialogProps {
  serverId: string;
  presets: Preset[];
  grantable: Scope[];
  onClose: () => void;
}

function useAccessChanged(serverId: string) {
  const client = useQueryClient();
  return () => client.invalidateQueries({ queryKey: ["server", serverId] });
}

function InviteDialog({ serverId, presets, grantable, onClose }: DialogProps) {
  const recent = useRecentSignIn();
  const changed = useAccessChanged(serverId);
  const toast = useToast();
  const [label, setLabel] = useState("");
  const moderator = presets.find((preset) => preset.name === "Moderator" && preset.scopes.every((scope) => grantable.includes(scope)));
  const [scopes, setScopes] = useState<Scope[]>(moderator?.scopes ?? ["server.view"]);
  const [link, setLink] = useState<string | null>(null);
  const form = useForm(async () => {
    const invite = await recent(() => unwrap(api.POST("/servers/{serverId}/invites", { params: { path: { serverId }, header: csrf }, body: { label, scopes } })));
    // After "#", so browsers never send it and it stays out of server logs.
    setLink(`${location.origin}/invite#${invite.token}`);
    await changed();
  });
  if (link) {
    return (
      <Dialog title="Send this link" onClose={onClose} actions={<Button look="primary" onClick={onClose}>Done</Button>}>
        <p className="mb-4">It works once, for 3 days. It can't be shown again, so copy it now. They choose their own password.</p>
        <CopyField label="Invite link" value={link} onCopied={() => toast("Link copied.")} />
      </Dialog>
    );
  }
  return (
    <Dialog
      wide
      title="Invite someone"
      onClose={onClose}
      actions={
        <>
          <Button onClick={onClose}>Cancel</Button>
          <Button look="primary" type="submit" form="access-form" busy={form.busy}>Create invite link</Button>
        </>
      }
    >
      <form id="access-form" className="grid gap-5" onSubmit={form.submit}>
        <TextField label="Who is this for?" hint="Only so you and other managers recognise it." required maxLength={64} value={label} onChange={(e) => setLabel(e.target.value)} error={form.fieldErrors["label"]} />
        <ScopeForm value={scopes} onChange={setScopes} presets={presets} grantable={grantable} original={[]} />
        {form.fieldErrors["scopes"] && <p className="field-error" role="alert">{form.fieldErrors["scopes"]}</p>}
        <FormProblem problem={form.problem} />
      </form>
    </Dialog>
  );
}

function MemberDialog({ serverId, member, presets, grantable, onClose }: DialogProps & { member: Member }) {
  const recent = useRecentSignIn();
  const changed = useAccessChanged(serverId);
  const toast = useToast();
  const [scopes, setScopes] = useState(member.scopes);
  const [removing, setRemoving] = useState(false);
  const params = { path: { serverId, userId: member.userId }, header: { ...csrf, "If-Match": member.version } };
  const finish = async (text: string) => {
    await changed();
    toast(text);
    onClose();
  };
  const save = useForm(async () => {
    await recent(() => unwrap(api.PUT("/servers/{serverId}/members/{userId}", { params, body: { scopes } })));
    await finish("Access saved. It applies right away.");
  });
  const remove = useForm(async () => {
    await recent(() => unwrap(api.DELETE("/servers/{serverId}/members/{userId}", { params })));
    await finish(`${member.username} no longer has access.`);
  });
  const removable = member.scopes.every((scope) => grantable.includes(scope));
  if (removing) {
    return (
      <Dialog
        title={`Remove ${member.username}?`}
        onClose={onClose}
        actions={
          <>
            <Button onClick={() => setRemoving(false)}>Back</Button>
            <Button look="danger" busy={remove.busy} onClick={() => void remove.run()}>Remove access</Button>
          </>
        }
      >
        <p>They lose access to this server right away. Their account stays, and you can invite them again.</p>
        <FormProblem problem={remove.problem} />
      </Dialog>
    );
  }
  return (
    <Dialog
      wide
      title={`Access for ${member.username}`}
      onClose={onClose}
      actions={
        <>
          <Button look="danger" className="mr-auto" unavailable={removable ? undefined : "They have permissions you don't."} onClick={() => setRemoving(true)}>Remove access</Button>
          <Button onClick={onClose}>Cancel</Button>
          <Button look="primary" type="submit" form="access-form" busy={save.busy}>Save access</Button>
        </>
      }
    >
      <form id="access-form" className="grid gap-5" onSubmit={save.submit}>
        <ScopeForm value={scopes} onChange={setScopes} presets={presets} grantable={grantable} original={member.scopes} />
        <FormProblem problem={save.problem} />
      </form>
    </Dialog>
  );
}

function WithdrawDialog({ serverId, invite, onClose }: { serverId: string; invite: Invite; onClose: () => void }) {
  const changed = useAccessChanged(serverId);
  const toast = useToast();
  const form = useForm(async () => {
    await unwrap(api.DELETE("/servers/{serverId}/invites/{inviteId}", { params: { path: { serverId, inviteId: invite.id }, header: csrf } }));
    await changed();
    toast("Invite withdrawn.");
    onClose();
  });
  return (
    <Dialog
      title={`Withdraw the invite for ${invite.label}?`}
      onClose={onClose}
      actions={
        <>
          <Button onClick={onClose}>Keep it</Button>
          <Button look="danger" busy={form.busy} onClick={() => void form.run()}>Withdraw invite</Button>
        </>
      }
    >
      <p>The link stops working right away.</p>
      <FormProblem problem={form.problem} />
    </Dialog>
  );
}
