import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { api, csrf, toProblem, unwrap, type Scope, type User } from "../api/client";
import { FormProblem, useForm, useRecentSignIn, useToast } from "../app/feedback";
import { can, useMe } from "../app/session";
import { Page } from "../app/Shell";
import { Button } from "../ui/Button";
import { Dialog } from "../ui/Dialog";
import { StateView } from "../ui/StateView";
import { PANEL_SCOPES } from "./scopes";

export function People() {
  const me = useMe();
  const allowed = can(me, "users.view");
  const users = useQuery({ queryKey: ["users"], enabled: allowed, queryFn: () => unwrap(api.GET("/users")) });
  const [managing, setManaging] = useState<User | null>(null);
  const why = (user: User) => {
    if (user.id === me.id) return "This is you.";
    if (!can(me, "users.manage")) return "You need permission to manage accounts.";
    return user.scopes.includes("admin") && !can(me, "admin") ? "Only an admin can change an admin." : undefined;
  };
  return (
    <Page title="People">
      <section className="panel grid gap-4">
        {!allowed && <StateView kind="denied" title="You can't see accounts">Ask an admin if you need to.</StateView>}
        {allowed && users.isPending && <StateView kind="loading" title="Loading accounts" />}
        {users.isError && <StateView kind="error" title="Accounts did not load" action={<Button onClick={() => void users.refetch()}>Try again</Button>}>{toProblem(users.error).title}</StateView>}
        {users.data && (
          <>
            <p className="tone-muted">Everyone with an account. To add someone, invite them from a server's page.</p>
            <table className="stack">
              <thead><tr><th scope="col">Person</th><th scope="col">Panel-wide</th><th scope="col">Servers</th><th scope="col">Two-factor</th><th scope="col"><span className="sr-only">Change</span></th></tr></thead>
              <tbody>
                {users.data.map((user) => (
                  <tr key={user.id}>
                    <td data-label="Person"><b>{user.username}</b>{user.disabled && <span className="tag ml-2">Account off</span>}</td>
                    <td data-label="Panel-wide">{user.scopes.includes("admin") ? "Admin" : user.scopes.length > 0 ? "Some permissions" : "None"}</td>
                    <td data-label="Servers">{user.scopes.includes("admin") ? "All" : user.serverCount}</td>
                    <td data-label="Two-factor">{user.twoFactorEnabled ? "On" : "Off"}</td>
                    <td>{why(user) ? <span className="hint">{why(user)}</span> : <Button aria-label={`Manage ${user.username}`} onClick={() => setManaging(user)}>Manage</Button>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </>
        )}
      </section>
      {managing && <ManageDialog user={managing} onClose={() => setManaging(null)} />}
    </Page>
  );
}

const row = (title: string, text: string, button: React.ReactNode) => (
  <div className="flex flex-wrap items-center gap-3">
    <div className="flex-[1_1_260px]"><h3>{title}</h3><p className="tone-muted">{text}</p></div>
    {button}
  </div>
);

function ManageDialog({ user, onClose }: { user: User; onClose: () => void }) {
  const me = useMe();
  const admin = can(me, "admin");
  const recent = useRecentSignIn();
  const client = useQueryClient();
  const toast = useToast();
  const [scopes, setScopes] = useState<Scope[]>(user.scopes);
  const path = { userId: user.id };
  const [action, setAction] = useState<() => Promise<string>>();
  const form = useForm(async () => {
    if (!action) return;
    const text = await recent(action);
    await client.invalidateQueries();
    toast(text);
    onClose();
  });
  const act = (request: () => Promise<unknown>, done: string) => () => {
    setAction(() => async () => {
      await request();
      return done;
    });
  };
  const everything = scopes.includes("admin");
  if (action) {
    return (
      <Dialog title={`Change ${user.username}'s account?`} onClose={onClose} actions={<><Button onClick={() => { setAction(undefined); form.setProblem(null); }}>Back</Button><Button look="primary" busy={form.busy} onClick={() => void form.run()}>Yes, change it</Button></>}>
        <p>This applies right away.</p>
        <FormProblem problem={form.problem} />
      </Dialog>
    );
  }
  return (
    <Dialog wide title={user.username} onClose={onClose} actions={<Button onClick={onClose}>Close</Button>}>
      <div className="grid gap-5">
        {admin && (
          <fieldset className="grid gap-2">
            <legend className="field-label mb-2">Panel-wide permissions</legend>
            {PANEL_SCOPES.map(([scope, label]) => (
              <label key={scope} className="switch">
                <input type="checkbox" checked={scopes.includes(scope) || everything} disabled={everything && scope !== "admin"} onChange={(e) => setScopes(e.target.checked ? [...scopes, scope] : scopes.filter((other) => other !== scope))} />
                <span>{label}</span>
              </label>
            ))}
            {everything && !user.scopes.includes("admin") && <div className="risk"><h3>An admin can do everything you can</h3><p>That includes installing mods, which run code, and removing you.</p></div>}
            <Button className="justify-self-start" onClick={act(() => unwrap(api.PUT("/users/{userId}/grants", { params: { path, header: { ...csrf, "If-Match": user.version } }, body: { scopes } })), "Permissions saved.")}>Save permissions</Button>
          </fieldset>
        )}
        {row("Sign out everywhere", "Ends all their sessions. They can sign in again.", <Button onClick={act(() => unwrap(api.POST("/users/{userId}/end-sessions", { params: { path, header: csrf } })), `${user.username} is signed out.`)}>Sign them out</Button>)}
        {admin && user.twoFactorEnabled && !user.scopes.includes("admin") && row("Lost phone", "Turns off their two-factor sign-in, so the password is enough again.", <Button onClick={act(() => unwrap(api.POST("/users/{userId}/reset-2fa", { params: { path, header: csrf } })), "Two-factor sign-in is off.")}>Turn off two-factor</Button>)}
        {user.disabled
          ? row("Account is off", "They can't sign in.", <Button onClick={act(() => unwrap(api.PATCH("/users/{userId}", { params: { path, header: csrf }, body: { disabled: false } })), "Account turned on.")}>Turn account on</Button>)
          : row("Turn account off", "Signs them out and stops them signing in. Nothing is deleted.", <Button look="danger" onClick={act(() => unwrap(api.PATCH("/users/{userId}", { params: { path, header: csrf }, body: { disabled: true } })), "Account turned off.")}>Turn account off</Button>)}
      </div>
    </Dialog>
  );
}
