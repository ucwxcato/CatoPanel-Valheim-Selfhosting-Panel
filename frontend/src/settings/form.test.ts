import { expect, it } from "vitest";
import type { ServerSettings } from "../api/client";
import { changedFields, describe as say, KEYS, MODIFIERS, seconds, toForm, toSettings } from "./form";

const PLAIN: ServerSettings = {
  name: "Mead Hall", world: "Midgard", port: 2456, public: true, crossplay: false, saveIntervalSeconds: 1800,
  backups: 4, backupShortSeconds: 7200, backupLongSeconds: 43200, runner: "VANILLA",
};
const RULED: ServerSettings = { ...PLAIN, worldRules: { preset: "hard", modifiers: { raids: "none" }, keys: ["nomap"] } };

it("gives back the settings it was made from, also odd ones", () => {
  for (const settings of [PLAIN, RULED, { ...PLAIN, instanceId: "abc", saveIntervalSeconds: 100, backupShortSeconds: 61 }]) {
    expect(toSettings(toForm(settings))).toEqual(settings);
    expect(changedFields(settings, toSettings(toForm(settings)))).toEqual([]);
  }
});

it("names what changed, as the server does", () => {
  const form = { ...toForm(PLAIN), port: "2460", password: "new longships", managed: true, preset: "hard" as const, modifiers: { raids: "none" } };
  expect(changedFields(PLAIN, toSettings(form)).toSorted()).toEqual(["password", "port", "worldRules", "worldRules.modifiers.raids", "worldRules.preset"]);
  expect(changedFields(RULED, PLAIN).toSorted()).toEqual(["worldRules", "worldRules.keys.nomap", "worldRules.modifiers.raids", "worldRules.preset"]);
  expect(changedFields(undefined, PLAIN)).toContain("name");
});

it("says each change in words", () => {
  expect(say({ field: "worldRules.modifiers.raids", after: "muchless" })).toEqual({ label: "Raids", before: "From the preset", after: "Much less" });
  expect(say({ field: "worldRules.keys.nomap", before: "on" })).toEqual({ label: "No map", before: "On", after: "Off" });
  expect(say({ field: "password", before: "********", after: "********" })).toEqual({ label: "Password", before: "Hidden", after: "Changed" });
  expect(say({ field: "saveIntervalSeconds", before: "1800", after: "5400" })).toEqual({ label: "Save the world every", before: "30 minutes", after: "1.5 hours" });
  expect([60, 90, 45, 3600].map(seconds)).toEqual(["1 minute", "1.5 minutes", "45 seconds", "1 hour"]);
});

it("knows the same rules as the launch compiler", async () => {
  const { readFile } = await import("node:fs/promises");
  const rows = (await readFile("../contracts/fixtures/launch/world-rules.tsv", "utf8")).split(/\r?\n/).map((row) => (row.split("\t")[0] ?? "").split(" "));
  const known = [...Object.entries(MODIFIERS).flatMap(([name, { values }]) => values.map((value) => `${name} ${value}`)), ...Object.keys(KEYS).map((key) => `key ${key}`)];
  expect(rows.filter(([kind]) => kind && kind !== "unmanaged" && kind !== "preset").map((row) => row.join(" "))).toEqual(known);
});
