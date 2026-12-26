import { expect, it } from "vitest";
import { diffLines } from "./diff";
import { nameProblem, realChanges, sizeText, toggleOption } from "./helpers";

const show = (before: string, after: string) => diffLines(before, after, 1).map(({ kind, text }) => ({ same: " ", added: "+", removed: "-", gap: "~" })[kind] + text);

it("shows what changed, with a little around it", () => {
  expect(show("a\nb\nc\nd\ne", "a\nb\nX\nd\ne")).toEqual([" b", "-c", "+X", " d"]);
  expect(show("1\n2\n3\n4\n5\n6\n7", "0\n1\n2\n3\n4\n5\n6")).toEqual(["+0", " 1", "~", " 6", "-7"]);
  expect(show("same", "same")).toEqual([]);
  // Only the line endings differ, and they are not lines.
  expect(show("a\r\nb", "a\nb")).toEqual([]);
});

const lines = (prefix: string) => Array.from({ length: 3000 }, (_, line) => `${prefix}${line}`).join("\n");

it("still answers for a file that is too large to compare", () => {
  expect(diffLines(`x\n${lines("a")}`, `x\n${lines("b")}`)).toHaveLength(6001);
});

it("keeps only real edits, and values it does not know", () => {
  const entries = [{ section: "A", key: "On", value: "true" }, { section: "B", key: "On", value: "false" }];
  expect(realChanges(entries, { "A/On": "true", "B/On": "true", "C/gone": "x" })).toEqual([{ section: "B", key: "On", value: "true" }]);
  expect(toggleOption("Error, Odd", "Warn", true, ["Info", "Warn", "Error"])).toBe("Warn, Error, Odd");
  expect(toggleOption("Error", "Error", false, ["Error"])).toBe("");
});

it("names and sizes", () => {
  expect(["", "a/b", "..", "a\\b", "fine.cfg", "a..b"].map((name) => nameProblem(name) === undefined)).toEqual([false, false, false, false, true, true]);
  expect([12, 2048, 5_500_000, 3 * 1024 ** 3].map(sizeText)).toEqual(["12 B", "2 KB", "5.2 MB", "3.0 GB"]);
});
