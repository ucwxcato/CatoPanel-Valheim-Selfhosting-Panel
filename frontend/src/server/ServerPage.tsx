import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useMemo } from "react";
import { Navigate, NavLink, useParams } from "react-router";
import { Access } from "../access/Access";
import { api, toProblem, unwrap, type ServerDetail, type Stats, type StatsUpdate } from "../api/client";
import { useTitle } from "../app/feedback";
import { useEvents } from "../app/live";
import { can, useMe } from "../app/session";
import { TwoFactorHint } from "../app/Shell";
import { Console } from "../console/Console";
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
  const mayAccess = can(me, "server.users.view", id);
  if (tab !== undefined && !(tab === "access" && mayAccess)) return <Navigate to={`/servers/${id}`} replace />;
  return (
    <div className="server-page">
      <header className="lintel">
        <Knot tone={SERVER_STATES[server.state].tone} />
        <div className="head">
          <div className="grid gap-1">
            <h1 className="font-display text-3xl">{server.name}</h1>
            <div aria-live="polite"><ServerStateMark state={server.state} /></div>
          </div>
          <Lifecycle server={server} />
        </div>
        {mayAccess && (
          <nav className="tabs" aria-label="Server pages">
            <NavLink className="tab" to={`/servers/${id}`} end>Overview</NavLink>
            <NavLink className="tab" to={`/servers/${id}/access`}>Access</NavLink>
          </nav>
        )}
      </header>
      <div className="page">
        {!connected && <Notice kind="warning">The connection to the panel is lost, so this page may be out of date. The game server is not affected. Trying again.</Notice>}
        <TwoFactorHint />
        {tab === "access" ? <Access serverId={id} /> : <Overview server={server} />}
      </div>
      {can(me, "server.console.view", id) && <Console serverId={id} state={server.state} />}
    </div>
  );
}
