import type { ConsoleLines } from "../api/client";
import { parseAnsi, type Span } from "./ansi";

export interface Row {
  key: string;
  at: number;
  source: string;
  level: "INFO" | "WARNING" | "ERROR";
  spans: Span[];
  /** The same without colours, for searching and saving. */
  text: string;
}

export const MAX_ROWS = 5_000;
const GAME_TIME = /^\d\d\/\d\d\/\d{4} \d\d:\d\d:\d\d: /;

/** The game writes its own time in front of most lines. The console already shows one. */
export function toRow(line: ConsoleLines["lines"][number]): Row {
  const spans = parseAnsi(line.text.replace(GAME_TIME, ""));
  return { key: line.cursor, at: line.at, source: line.source, level: line.level, spans, text: spans.map((span) => span.text).join("") };
}

/** While someone reads older lines they must not slide away, so more is kept until they return to the end. */
export function append(rows: Row[], added: Row[], following: boolean): Row[] {
  const max = following ? MAX_ROWS : MAX_ROWS * 3;
  const all = rows.concat(added);
  return all.length > max ? all.slice(all.length - (following ? MAX_ROWS : max)) : all;
}

export interface Filter {
  query: string;
  level: "all" | "bad";
  source: "all" | "server" | "panel";
}

export function filterRows(rows: Row[], { query, level, source }: Filter): Row[] {
  const needle = query.trim().toLowerCase();
  if (!needle && level === "all" && source === "all") return rows;
  return rows.filter((row) =>
    (level === "all" || row.level !== "INFO") && (source === "all" || (row.source === "panel") === (source === "panel")) && (!needle || row.text.toLowerCase().includes(needle)),
  );
}

/** Cuts spans where the search text begins and ends, also when it runs across a change of colour. */
export function highlight(row: Row, query: string): (Span & { hit?: boolean })[] {
  const needle = query.trim().toLowerCase();
  const start = needle ? row.text.toLowerCase().indexOf(needle) : -1;
  if (start < 0) return row.spans;
  const end = start + needle.length;
  let offset = 0;
  return row.spans.flatMap((span) => {
    const from = offset;
    offset += span.text.length;
    const [a, b] = [Math.max(0, start - from), Math.max(0, end - from)];
    return [
      { ...span, text: span.text.slice(0, a) },
      { ...span, text: span.text.slice(a, b), hit: true },
      { ...span, text: span.text.slice(b) },
    ].filter((part) => part.text);
  });
}

export const clock = (at: number) => new Date(at).toLocaleTimeString("en-GB");
export const asText = (rows: Row[]) => rows.map((row) => `${new Date(row.at).toISOString()} ${row.source === "panel" ? "[CatoPanel] " : ""}${row.text}\n`).join("");
