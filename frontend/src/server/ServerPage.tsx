import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useMemo, useState } from "react";
import { Navigate, NavLink, useParams } from "react-router";
import { Access } from "../access/Access";
import { Activity } from "../activity/Activity";
import { api, toProblem, unwrap, type ServerDetail, type Stats, type StatsUpdate } from "../api/client";
import { useTitle } from "../app/feedback";
import { useEvents } from "../app/live";
import { can, useMe } from "../app/session";
import { TwoFactorHint } from "../app/Shell";
import { Console } from "../console/Console";
import { Files } from "../files/Files";
import { Mods } from "../mods/Mods";
import { Players } from "../players/Players";
import { Settings } from "../settings/Settings";
import { Button } from "../ui/Button";
import { Knot } from "../ui/Knot";
import { Notice } from "../ui/Notice";
import { ServerStateMark } from "../ui/ServerStateMark";
import { StateView } from "../ui/StateView";
import { SERVER_STATES } from "../ui/states";
import { Lifecycle } from "./actions";
import { Overview } from "./Overview";

export function ServerPage() {
  const { serverId = "", tab } = useParams();
  const server = useQuery({ queryKey: ["server", serverId], queryFn: () => unwrap(api.GET("/servers/{serverId}", { params: { path: { serverId } } })) });
  useTitle(server.data?.name ?? "Server");
  if (server.isPending) return <div className="page"><StateView kind="loading" title="Loading the server" /></div>;
  const problem = server.isError ? toProblem(server.error) : null;
  // Other errors keep the last known picture. The live connection says that it is old.
  if (problem?.status === 404) return <div className="page"><StateView kind="denied" title="You can't open this server">It was deleted, or your access was removed.</StateView></div>;
  if (!server.data) {
    return <div className="page"><StateView kind="error" title="The server did not load" action={<Button onClick={() => void server.refetch()}>Try again</Button>}>{problem?.title}</StateView></div>;
  }
  return <Live key={serverId} server={server.data} tab={tab} />;
}

const HOUR_MS = 3_600_000;

/** Adds one reading. The first event after a reconnect repeats the last one. */
export function addSample(stats: Stats | undefined, { sample, host }: StatsUpdate): Stats | undefined {
  if (!stats || (stats.samples.at(-1)?.at ?? 0) >= sample.at) return stats;
  return { ...stats, ...(host && { host }), samples: [...stats.samples.filter((old) => old.at > sample.at - HOUR_MS), sample] };
}

function Live({ server, tab }: { server: ServerDetail; tab: string | undefined }) {
  const me = useMe();
  const client = useQueryClient();
  const { id } = server;
  const connected = useEvents(`/api/v1/servers/${encodeURIComponent(id)}/events`, useMemo(() => {
    let first = true;
    return {
      server: (data) => {
        client.setQueryData(["server", id], data as ServerDetail);
        // The stream may have been away for a while, so the graphs need what they missed.
        if (first) void client.invalidateQueries({ queryKey: ["server", id, "stats"] });
        first = false;
      },
      stats: (data) => client.setQueryData<Stats>(["server", id, "stats"], (old) => addSample(old, data as StatsUpdate)),
    };
  }, [client, id]));
  const [dock, setDock] = useState<HTMLElement | null>(null);
  const tabs = [
    ...(can(me, "server.settings.view", id) ? [["settings", "Settings"] as const] : []),
    ...(can(me, "server.lists.view", id) ? [["players", "Players"] as const] : []),
    ...(can(me, "server.mods.view", id) ? [["mods", "Mods"] as const] : []),
    ...(can(me, "server.files.view", id) ? [["files", "Files"] as const] : []),
    ...(can(me, "server.users.view", id) ? [["access", "Access"] as const] : []),
    ...(can(me, "server.audit.view", id) ? [["activity", "Activity"] as const] : []),
  ];
  if (tab !== undefined && !tabs.some(([name]) => name === tab)) return <Navigate to={`/servers/${id}`} replace />;
  return (
    <div className="server-page">
      <header className="lintel">
        <Knot tone={SERVER_STATES[server.state].tone} />
        <div className="head">
          <div className="grid gap-1">
            <h1 className="font-display text-3xl">{server.name}</h1>
            <div aria-live="polite" className="flex flex-wrap items-center gap-x-3 gap-y-1">
              <ServerStateMark state={server.state} />
              {server.restartRequired && <span className="tag tag-warn">Restart required</span>}
              {server.draft && <span className="tag">Draft</span>}
            </div>
          </div>
          <Lifecycle server={server} />
        </div>
        {tabs.length > 0 && (
          <nav className="tabs" aria-label="Server pages">
            <NavLink className="tab" to={`/servers/${id}`} end>Overview</NavLink>
            {tabs.map(([name, label]) => <NavLink key={name} className="tab" to={`/servers/${id}/${name}`}>{label}</NavLink>)}
          </nav>
        )}
      </header>
      <div className="page">
        {!connected && <Notice kind="warning">The connection to the panel is lost, so this page may be out of date. The game server is not affected. Trying again.</Notice>}
        <TwoFactorHint />
        {tab === "access" && <Access serverId={id} />}
        {tab === "settings" && <Settings server={server} dock={dock} />}
        {tab === "players" && <Players serverId={id} />}
        {tab === "mods" && <Mods server={server} />}
        {tab === "files" && <Files server={server} />}
        {tab === "activity" && <Activity serverId={id} />}
        {tab === undefined && <Overview server={server} />}
      </div>
      <div className="dock">
        <div ref={setDock} />
        {can(me, "server.console.view", id) && <Console serverId={id} state={server.state} />}
      </div>
    </div>
  );
}
