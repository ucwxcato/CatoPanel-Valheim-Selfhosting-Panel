import { expect, it } from "vitest";
import { parseAnsi } from "./ansi";
import { append, asText, filterRows, highlight, MAX_ROWS, toRow, type Row } from "./lines";

const line = (text: string, more = {}) => toRow({ cursor: `0:${text.length}`, at: 0, source: "server", level: "INFO", text, ...more });
const many = (count: number): Row[] => Array.from({ length: count }, (_, index) => line(`${index}`));

it("splits colours into parts and keeps everything else as text", () => {
  expect(parseAnsi("plain <b>&amp;</b>")).toEqual([{ text: "plain <b>&amp;</b>" }]);
  expect(parseAnsi("\u001B[1;31mbad\u001B[0m ok \u001B[93mlook\u001B[39m end")).toEqual([
    { text: "bad", tone: "ember", bold: true }, { text: " ok " }, { text: "look", tone: "mead" }, { text: " end" },
  ]);
  // The 31 belongs to the colour number, not to red.
  expect(parseAnsi("\u001B[38;5;31mx\u001B[38;2;31;32;33my\u001B[mz")).toEqual([{ text: "x" }, { text: "y" }, { text: "z" }]);
  expect(parseAnsi("")).toEqual([]);
});

it("leaves out the game's own time, because the console shows one", () => {
  expect(line("12/25/2026 10:00:00: Game server connected").text).toBe("Game server connected");
  expect(line("[Info   :   BepInEx] x").text).toBe("[Info   :   BepInEx] x");
});

it("finds text across a change of colour, and marks exactly that", () => {
  const row = line("Got \u001B[31mchar\u001B[0macter");
  expect(highlight(row, "CHARACTER")).toEqual([{ text: "Got " }, { text: "char", tone: "ember", hit: true }, { text: "acter", hit: true }]);
  expect(highlight(row, "nothing")).toBe(row.spans);
});

it("filters by level, source and text", () => {
  const rows = [line("one"), line("two", { level: "ERROR" }), line("three", { source: "panel" })];
  const texts = (level: "all" | "bad", source: "all" | "server" | "panel", query = "") => filterRows(rows, { level, source, query }).map((row) => row.text);
  expect(texts("all", "all")).toEqual(["one", "two", "three"]);
  expect(texts("bad", "all")).toEqual(["two"]);
  expect(texts("all", "panel")).toEqual(["three"]);
  expect(texts("all", "server", " O ")).toEqual(["one", "two"]);
});

it("keeps 5,000 lines, and more while someone is reading", () => {
  expect(append(many(MAX_ROWS), many(10), true)).toHaveLength(MAX_ROWS);
  expect(append(many(MAX_ROWS), many(10), false)).toHaveLength(MAX_ROWS + 10);
  expect(append(many(MAX_ROWS * 3), many(10), false)).toHaveLength(MAX_ROWS * 3);
  expect(append(many(3), many(1), true).at(-1)?.text).toBe("0");
});

it("saves lines with a full time", () => {
  expect(asText([line("x", { source: "panel" })])).toBe("1970-01-01T00:00:00.000Z [CatoPanel] x\n");
});
