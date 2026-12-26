import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useMemo, useState } from "react";
import { Link, NavLink, Outlet } from "react-router";
import { api, toProblem, unwrap, type Server } from "../api/client";
import { Button } from "../ui/Button";
import { Notice } from "../ui/Notice";
import { ServerStateMark } from "../ui/ServerStateMark";
import { StateView } from "../ui/StateView";
import { useTitle } from "./feedback";
import { useEvents } from "./live";
import { can, refreshMe, useMe } from "./session";

export const useServers = () => useQuery({ queryKey: ["servers"], queryFn: () => unwrap(api.GET("/servers")) });

export function Shell() {
  const me = useMe();
  const servers = useServers();
  const client = useQueryClient();
  useEvents("/api/v1/events", useMemo(() => ({
    servers: (data) => client.setQueryData(["servers"], data as Server[]),
    access: () => void Promise.all([refreshMe(), client.invalidateQueries({ queryKey: ["server"] })]),
  }), [client]));
  return (
    <div className="shell">
      <a className="skip" href="#content">Skip to content</a>
      <nav className="rail" aria-label="Main">
        <Link to="/" className="wordmark">CatoPanel</Link>
        <div className="server-list">
          {servers.isPending && <p className="hint px-2">Loading servers</p>}
          {servers.isError && <p className="field-error px-2" role="alert">Servers did not load.</p>}
          {servers.data?.map((server) => (
            <NavLink key={server.id} to={`/servers/${server.id}`} className="rail-link">
              <b>{server.name}</b>
              <ServerStateMark state={server.state} />
            </NavLink>
          ))}
          {can(me, "servers.create") && <NavLink to="/servers/new" className="rail-link">Create a server</NavLink>}
        </div>
        <div className="rail-foot">
          {can(me, "users.view") && <NavLink to="/people" className="rail-link">People</NavLink>}
          {can(me, "audit.view") && <NavLink to="/activity" className="rail-link">Activity</NavLink>}
          <NavLink to="/account" className="rail-link">Your account</NavLink>
        </div>
      </nav>
      <main className="main" id="content" tabIndex={-1}>
        <Outlet />
      </main>
    </div>
  );
}

/** A page without a server: a title, then its panels. */
export function Page({ title, hint = true, children }: { title: string; hint?: boolean; children: React.ReactNode }) {
  useTitle(title);
  return (
    <div className="page">
      <h1 className="font-display text-3xl">{title}</h1>
      {hint && <TwoFactorHint />}
      {children}
    </div>
  );
}

export function Home() {
  const me = useMe();
  const servers = useServers();
  return (
    <Page title="Servers">
      <section className="panel">
        {servers.isPending && <StateView kind="loading" title="Loading your servers" />}
        {servers.isError && <StateView kind="error" title="Your servers did not load" action={<Button onClick={() => void servers.refetch()}>Try again</Button>}>{toProblem(servers.error).title}</StateView>}
        {servers.data?.length === 0 && (can(me, "servers.create")
          ? <StateView kind="empty" title="The hall is empty" action={<Link className="btn btn-primary" to="/servers/new">Create a server</Link>}>You have no servers yet.</StateView>
          : <StateView kind="empty" title="The hall is empty">Nobody has given you access to a server yet. Ask the person who runs this panel.</StateView>)}
        {servers.data && servers.data.length > 0 && <p>Choose a server from the list.</p>}
      </section>
    </Page>
  );
}

/** Suggests two-factor once to people whose stolen password would do the most harm. */
export function TwoFactorHint() {
  const me = useMe();
  const key = `catopanel.2fa-hint.${me.id}`;
  const [hidden, setHidden] = useState(() => {
    try {
      return localStorage.getItem(key) !== null;
    } catch {
      return false;
    }
  });
  const powerful = me.grants.some((grant) => ["admin", "users.manage", "server.admin", "server.mods.manage", "server.users.manage"].includes(grant.scope));
  if (hidden || me.twoFactorEnabled || !powerful) return null;
  const dismiss = () => {
    setHidden(true);
    try {
      localStorage.setItem(key, "1");
    } catch {
      // Then it shows again next time.
    }
  };
  return (
    <Notice kind="tip" action={<span className="flex flex-wrap gap-2"><Link className="btn" to="/account">Set it up</Link><Button look="plain" onClick={dismiss}>Not now</Button></span>}>
      You can let other people in or install mods. With two-factor sign-in, a stolen password is not enough to do that.
    </Notice>
  );
}
