import { useQuery } from "@tanstack/react-query";
import { useEffect, useMemo, useState } from "react";
import { api, toProblem, unwrap, type ServerDetail, type Stats } from "../api/client";
import { Button } from "../ui/Button";
import { Notice } from "../ui/Notice";
import { GameFiles, InstallFixes } from "./actions";
import { UsageChart } from "./UsageChart";
import { duration, gigabytes, isActive, isOff, NOTICES, percent, progressText } from "./words";

export function Overview({ server }: { server: ServerDetail }) {
  const stats = useQuery({ queryKey: ["server", server.id, "stats"], staleTime: Infinity, queryFn: () => unwrap(api.GET("/servers/{serverId}/stats", { params: { path: { serverId: server.id } } })) });
  const { operation } = server;
  const failed = operation && (operation.state === "FAILED" || operation.state === "NEEDS_ATTENTION") ? operation.message : undefined;
  // The message about the failed install already says what is missing.
  const notices = server.notices.filter((notice) => !(failed && operation?.kind === "INSTALL" && notice === "PACK_MISSING"));
  const fixesWithNotice = !failed;
  return (
    <>
      {isActive(server) && operation?.kind === "INSTALL" && <Progress operation={operation} />}
      {failed && <Notice kind={operation?.state === "NEEDS_ATTENTION" ? "warning" : "error"} action={<InstallFixes server={server} />}>{failed}</Notice>}
      {notices.map((notice) => <Notice key={notice} kind={NOTICES[notice].kind} action={fixesWithNotice && (notice === "PACK_MISSING" || notice === "GAME_UPDATED") && <InstallFixes server={server} />}>{NOTICES[notice].text}</Notice>)}
      <div className="overview">
        <div className="overview-part">
          {stats.isError
            ? <Notice kind="error" action={<Button onClick={() => void stats.refetch()}>Try again</Button>}>Usage did not load. {toProblem(stats.error).title}</Notice>
            : <Usage server={server} stats={stats.data} />}
        </div>
        <div className="overview-part">
          <Players server={server} />
          <Join server={server} />
          <Facts server={server} stats={stats.data} />
          <GameFiles server={server} />
        </div>
      </div>
    </>
  );
}

function Progress({ operation }: { operation: NonNullable<ServerDetail["operation"]> }) {
  const text = progressText(operation);
  return (
    <section className="panel grid gap-3" aria-label="Install progress">
      <div className="chart-head"><h2>{text}</h2>{operation.percent !== undefined && <span className="chart-now">{percent(operation.percent)}</span>}</div>
      <progress className="progress" aria-label={text} max={100} {...(operation.percent === undefined ? {} : { value: operation.percent })} />
      <p className="hint">You can leave this page. It goes on without you.</p>
    </section>
  );
}

const NONE: Stats["samples"] = [];

function Usage({ server, stats }: { server: ServerDetail; stats: Stats | undefined }) {
  const samples = stats?.samples ?? NONE;
  const [numbers, setNumbers] = useState(false);
  const { at, cpu, memory } = useMemo(() => ({
    at: samples.map((sample) => sample.at / 1000),
    cpu: samples.map((sample) => sample.cpuPercent ?? null),
    memory: samples.map((sample) => (sample.memoryBytes === undefined ? null : sample.memoryBytes / 1e9)),
  }), [samples]);
  const off = isOff(server) || server.state === "INSTALLING" ? "Not running" : null;
  const last = samples.at(-1);
  const cores = stats?.host?.cores;
  const each = Math.round(60_000 / (stats?.intervalMs ?? 5_000));
  const minutes = [0, 5, 10, 20, 30, 45, 59].map((ago) => ({ ago, sample: samples.at(-1 - ago * each) })).filter(({ sample }) => sample);
  return (
    <>
      <UsageChart title="Processor, 100% is one core" at={at} values={cpu} note={last?.cpuPercent !== undefined && cores ? `${percent(last.cpuPercent / cores)} of the whole machine, which has ${cores} cores` : undefined} token="--color-accent-mead" top={100} format={percent} off={off} />
      <UsageChart title="Memory" at={at} values={memory} note={last?.cgroupMemoryBytes === undefined ? undefined : `${gigabytes(last.cgroupMemoryBytes)} with files the machine keeps in memory for speed`} token="--color-info-frost" top={4} format={inGigabytes} off={off} />
      {samples.length > 1 && (
        <div>
          <Button look="plain" aria-expanded={numbers} onClick={() => setNumbers(!numbers)}>{numbers ? "Hide the numbers" : "Show as numbers"}</Button>
          {numbers && (
            <section className="panel mt-2">
              <table className="numbers">
                <thead><tr><th scope="col">When</th><th scope="col">Processor</th><th scope="col">Memory</th></tr></thead>
                <tbody>
                  {minutes.map(({ ago, sample }) => (
                    <tr key={ago}><td>{ago ? `${ago} min ago` : "Now"}</td><td>{sample?.cpuPercent === undefined ? "Not running" : percent(sample.cpuPercent)}</td><td>{sample?.memoryBytes === undefined ? "Not running" : gigabytes(sample.memoryBytes)}</td></tr>
                  ))}
                </tbody>
              </table>
            </section>
          )}
        </div>
      )}
    </>
  );
}
const inGigabytes = (value: number) => `${value.toFixed(1)} GB`;

function useNow(): number {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 30_000);
    return () => clearInterval(timer);
  }, []);
  return now;
}

function Players({ server }: { server: ServerDetail }) {
  const now = useNow();
  const { count, players } = server.players;
  return (
    <section className="panel grid gap-2">
      <div className="chart-head"><h2>In the hall</h2>{!!count && <span className="chart-now">{count}</span>}</div>
      {server.state !== "RUNNING" ? <p className="tone-muted">Nobody can join while the server is not running.</p>
        : count === undefined ? <p className="tone-muted">Not known yet. The panel learns it from the server's log.</p>
        : count === 0 ? <p className="tone-muted">The hall is quiet. Nobody is online.</p>
        : (
          <>
            {players && <ul className="facts">{players.map((player) => <li key={`${player.name}-${player.since}`}><b>{player.name}</b><span className="tone-muted">{duration(now - player.since)}</span></li>)}</ul>}
            <p className="hint">Estimated from the server log.</p>
          </>
        )}
    </section>
  );
}

function Fact({ name, children }: { name: string; children: React.ReactNode }) {
  return <div><dt>{name}</dt><dd>{children}</dd></div>;
}

function Join({ server }: { server: ServerDetail }) {
  return (
    <section className="panel grid gap-2">
      <h2>How to join</h2>
      {server.joinCode && <div><p className="join-code">{server.joinCode}</p><p className="hint">Join code, for any platform</p></div>}
      <dl className="facts">
        <Fact name="Address">This machine's address, port {server.port ?? "unknown"}</Fact>
        <Fact name="Players on">{server.crossplay ? "Any platform" : "Steam"}</Fact>
      </dl>
    </section>
  );
}

function Facts({ server, stats }: { server: ServerDetail; stats: Stats | undefined }) {
  const now = useNow();
  return (
    <section className="panel grid gap-2">
      <h2>This server</h2>
      <dl className="facts">
        {server.world && <Fact name="World">{server.world}</Fact>}
        <Fact name="Running for">{server.startedAt && !isOff(server) ? duration(now - server.startedAt) : "Not running"}</Fact>
        {server.restarts > 0 && <Fact name="Restarts after a crash">{server.restarts}</Fact>}
        {server.lastSaveAt && <Fact name="World last saved">{new Date(server.lastSaveAt).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" })}</Fact>}
        {(server.gameVersion ?? server.gameBuild) && <Fact name="Valheim">{server.gameVersion ?? `Build ${server.gameBuild}`}</Fact>}
        <Fact name="Mods">{server.runner === "VANILLA" ? "Off" : server.packVersion ? `BepInEx ${server.packVersion}` : "BepInEx not installed"}</Fact>
        {stats?.host && <Fact name="Free memory">{gigabytes(stats.host.memoryAvailable)}</Fact>}
        {stats?.host && <Fact name="Free disk">{gigabytes(stats.host.diskFree)}</Fact>}
      </dl>
    </section>
  );
}
