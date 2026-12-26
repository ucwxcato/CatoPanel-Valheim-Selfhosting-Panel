import { useInfiniteQuery } from "@tanstack/react-query";
import { useId, useState } from "react";
import { api, toProblem, unwrap, type ActivityEvent, type ActivityGroup } from "../api/client";
import { can, useMe } from "../app/session";
import { Page } from "../app/Shell";
import { Button } from "../ui/Button";
import { StateView } from "../ui/StateView";
import { actionText, byDay, detailLines, GROUPS } from "./words";

export function ActivityPage() {
  const me = useMe();
  return (
    <Page title="Activity">
      {can(me, "audit.view")
        ? <Activity />
        : <section className="panel"><StateView kind="denied" title="You can't see the panel's activity">Servers you may see it for have their own Activity tab.</StateView></section>}
    </Page>
  );
}

/** Who did what, newest first. With a server only its own, and without anyone's address. */
export function Activity({ serverId }: { serverId?: string }) {
  const id = useId();
  const [group, setGroup] = useState<ActivityGroup | "ALL">("ALL");
  const log = useInfiniteQuery({
    queryKey: serverId ? ["server", serverId, "activity", group] : ["activity", group],
    // Fresh whenever it is opened. It does not move while someone reads.
    staleTime: 0,
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam }) => {
      const query = { ...(group !== "ALL" && { group }), ...(pageParam && { before: pageParam }) };
      return unwrap(serverId ? api.GET("/servers/{serverId}/audit", { params: { path: { serverId }, query } }) : api.GET("/audit", { params: { query } }));
    },
    getNextPageParam: (page) => page.next,
  });
  const events = log.data?.pages.flatMap((page) => page.events) ?? [];
  return (
    <section className="panel grid gap-4" aria-label="Activity">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div className="field">
          <label className="field-label" htmlFor={id}>Show</label>
          <select id={id} className="input" value={group} onChange={(event) => setGroup(event.target.value as ActivityGroup | "ALL")}>
            {GROUPS.filter(([value]) => !serverId || value !== "SIGN_IN").map(([value, text]) => <option key={value} value={value}>{text}</option>)}
          </select>
        </div>
        <Button busy={log.isRefetching && !log.isFetchingNextPage} onClick={() => void log.refetch()}>Refresh</Button>
      </div>
      {log.isPending && <StateView kind="loading" title="Loading the activity" />}
      {log.isError && !log.data && <StateView kind="error" title="The activity did not load" action={<Button onClick={() => void log.refetch()}>Try again</Button>}>{toProblem(log.error).title}</StateView>}
      {log.data && events.length === 0 && (group === "ALL"
        ? <StateView kind="empty" title="Nothing has happened yet">Starts, settings, mods and other changes will be listed here.</StateView>
        : <StateView kind="empty" title="Nothing of this kind" action={<Button onClick={() => setGroup("ALL")}>Show everything</Button>} />)}
      {byDay(events).map(({ day, events: list }) => (
        <section key={day} className="grid gap-1">
          <h2 className="text-lg font-medium">{day}</h2>
          <ol className="activity">{list.map((event) => <Entry key={event.id} event={event} showServer={!serverId} />)}</ol>
        </section>
      ))}
      {log.hasNextPage && <div><Button busy={log.isFetchingNextPage} onClick={() => void log.fetchNextPage()}>Show older</Button></div>}
      {log.isFetchNextPageError && <p className="field-error" role="alert">{toProblem(log.error).title}</p>}
    </section>
  );
}

function Entry({ event, showServer }: { event: ActivityEvent; showServer: boolean }) {
  const at = new Date(event.at);
  const where = [showServer && event.serverId && (event.serverName ?? event.serverId), event.ip && `from ${event.ip}`].filter(Boolean).join(", ");
  return (
    <li>
      <time dateTime={at.toISOString()}>{at.toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit" })}</time>
      <div>
        <p className="flex flex-wrap items-baseline gap-x-2">
          <b>{event.actor}</b> <span>{actionText(event.action)}</span>
          {event.outcome === "FAILED" && <span className="tag tag-warn">Failed</span>}
          {event.outcome === "DENIED" && <span className="tag tag-warn">Refused</span>}
        </p>
        {event.target && <p>{event.target}</p>}
        {detailLines(event).map((line) => <p key={line} className="tone-muted">{line}</p>)}
        {where && <p className="hint">{where}</p>}
      </div>
    </li>
  );
}
