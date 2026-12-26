import { useVirtualizer } from "@tanstack/react-virtual";
import { useLayoutEffect, useMemo, useRef, useState } from "react";
import type { Server } from "../api/client";
import { Button } from "../ui/Button";
import { asText, clock, filterRows, highlight, type Filter } from "./lines";
import { useConsole } from "./useConsole";

type Choice = Filter["source"] | "steamcmd";
const SMALLEST = 130;
const resize = (drawer: HTMLElement, px: number) =>
  drawer.style.setProperty("--console-h", `${Math.round(Math.max(SMALLEST, Math.min(window.innerHeight * 0.7, px)))}px`);

/** The drawer at the bottom of every page of a server. It only follows the log while it is open. */
export function Console({ serverId, state }: { serverId: string; state: Server["state"] }) {
  const [open, setOpen] = useState(() => window.innerWidth > 760);
  const [chosen, setChosen] = useState<Choice | null>(null);
  const choice = chosen ?? (state === "INSTALLING" || state === "INSTALL_FAILED" ? "steamcmd" : "all");
  const drawer = useRef<HTMLElement>(null);
  const [share, setShare] = useState(35);
  const measure = () => { if (drawer.current) setShare(Math.round((100 * drawer.current.offsetHeight) / window.innerHeight)); };
  const toggle = <Button className="ml-auto" aria-expanded={open} onClick={() => setOpen(!open)}>{open ? "Hide console" : "Show console"}</Button>;
  return (
    <section ref={drawer} className={open ? "console" : "console console-shut"} aria-label="Console">
      {open ? (
        <>
          {/* A separator that can be moved is a control, which the rule does not know. */}
          {/* oxlint-disable-next-line jsx-a11y/no-noninteractive-element-interactions */}
          <div
            className="console-grip"
            // oxlint-disable-next-line jsx-a11y/prefer-tag-over-role
            role="separator"
            // oxlint-disable-next-line jsx-a11y/no-noninteractive-tabindex
            tabIndex={0}
            aria-orientation="horizontal"
            aria-valuemin={0}
            aria-valuemax={100}
            aria-valuenow={share}
            aria-valuetext={`${share}% of the window`}
            aria-label="Resize the console with the up and down arrow keys"
            onKeyDown={(event) => {
              const step = event.key === "ArrowUp" ? 30 : event.key === "ArrowDown" ? -30 : 0;
              if (!step || !drawer.current) return;
              event.preventDefault();
              resize(drawer.current, drawer.current.offsetHeight + step);
              measure();
            }}
            onFocus={measure}
            onPointerDown={(event) => event.currentTarget.setPointerCapture(event.pointerId)}
            onPointerMove={(event) => {
              if (drawer.current && event.currentTarget.hasPointerCapture(event.pointerId)) resize(drawer.current, window.innerHeight - event.clientY);
            }}
          />
          <Lines key={choice === "steamcmd" ? "steamcmd" : "server"} serverId={serverId} choice={choice} onChoice={setChosen} toggle={toggle} />
        </>
      ) : (
        <div className="console-bar"><h2>Console</h2>{toggle}</div>
      )}
    </section>
  );
}

function Lines({ serverId, choice, onChoice, toggle }: { serverId: string; choice: Choice; onChoice: (choice: Choice) => void; toggle: React.ReactNode }) {
  const { rows, status, following, clear } = useConsole(serverId, choice === "steamcmd" ? "steamcmd" : "server");
  const [query, setQuery] = useState("");
  const [level, setLevel] = useState<Filter["level"]>("all");
  const [atEnd, setAtEnd] = useState(true);
  const shown = useMemo(() => filterRows(rows, { query, level, source: choice === "steamcmd" ? "all" : choice }), [rows, query, level, choice]);

  const box = useRef<HTMLElement>(null);
  const lastTop = useRef(0);
  // This only tells the React Compiler to leave the component alone, and it is not in use here.
  // oxlint-disable-next-line react/incompatible-library
  const list = useVirtualizer({
    count: shown.length,
    getScrollElement: () => box.current,
    estimateSize: () => 22,
    getItemKey: (index) => shown[index]?.key ?? index,
    overscan: 12,
  });
  const height = list.getTotalSize();
  const follow = (yes: boolean) => {
    following.current = yes;
    setAtEnd(yes);
  };
  // Long lines wrap, and their real height is known only once they are drawn. So this runs after that as well.
  useLayoutEffect(() => {
    if (atEnd && box.current) box.current.scrollTop = box.current.scrollHeight;
  }, [atEnd, height, shown]);
  const onScroll = () => {
    const element = box.current;
    if (!element) return;
    // New lines also move the end away. Only going up means that someone wants to read.
    if (element.scrollHeight - element.scrollTop - element.clientHeight < 24) follow(true);
    else if (element.scrollTop < lastTop.current) follow(false);
    lastTop.current = element.scrollTop;
  };
  const save = () => {
    const url = URL.createObjectURL(new Blob([asText(shown)], { type: "text/plain" }));
    const link = document.createElement("a");
    link.href = url;
    link.download = `console-${serverId}-${new Date().toISOString().slice(0, 19).replaceAll(":", "")}.txt`;
    link.click();
    URL.revokeObjectURL(url);
  };
  return (
    <>
      <div className="console-bar">
        <h2>Console</h2>
        <input className="input" type="search" aria-label="Search the console" placeholder="Search" value={query} onChange={(event) => setQuery(event.target.value)} />
        <select className="input" aria-label="Which lines" value={level} onChange={(event) => setLevel(event.target.value as Filter["level"])}>
          <option value="all">All lines</option>
          <option value="bad">Warnings and errors</option>
        </select>
        <select className="input" aria-label="Source" value={choice} onChange={(event) => onChoice(event.target.value as Choice)}>
          <option value="all">Server and panel</option>
          <option value="server">Server only</option>
          <option value="panel">Panel only</option>
          <option value="steamcmd">Install log</option>
        </select>
        <Button onClick={clear}>Clear my view</Button>
        <Button onClick={save} unavailable={shown.length === 0 ? "" : undefined}>Save as file</Button>
        {!atEnd && <Button onClick={() => follow(true)}>Jump to latest</Button>}
        {toggle}
      </div>
      {status === "lost" && <output className="console-lost tone-mead">Connection lost. Trying again.</output>}
      {/* Focusable, so that the keyboard can scroll it. */}
      {/* oxlint-disable-next-line jsx-a11y/no-noninteractive-tabindex */}
      <section ref={box} className="console-lines" aria-label="Console lines" tabIndex={0} onScroll={onScroll}>
        {shown.length === 0 && (
          <p className="tone-muted">{rows.length > 0 ? "No lines match." : status === "loading" ? "Loading the console" : "Nothing here yet. New lines appear as the server writes them."}</p>
        )}
        <div className="relative" style={{ height }}>
          {list.getVirtualItems().map((item) => {
            const row = shown[item.index];
            if (!row) return null;
            const tone = row.level === "ERROR" ? "tone-ember" : row.level === "WARNING" ? "tone-mead" : row.source === "panel" ? "tone-frost" : "";
            return (
              <p key={item.key} ref={list.measureElement} data-index={item.index} className={`console-line ${tone}`} style={{ transform: `translateY(${item.start}px)` }}>
                <time className="tone-muted">{clock(row.at)}</time>{"  "}
                {row.source === "panel" && "[CatoPanel] "}
                {highlight(row, query).map((span, index) => {
                  const look = `${span.tone ? `tone-${span.tone}` : ""} ${span.bold ? "font-bold" : ""}`.trim() || undefined;
                  // Parts of a line never move, so their place is their identity.
                  // oxlint-disable-next-line react/no-array-index-key
                  return span.hit ? <mark key={index}>{span.text}</mark> : <span key={index} className={look}>{span.text}</span>;
                })}
              </p>
            );
          })}
        </div>
      </section>
    </>
  );
}
