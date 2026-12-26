import { expect, it } from "vitest";
import type { Operation } from "../api/client";
import { addSample } from "./ServerPage";
import { duration, gigabytes, progressText } from "./words";

it("says times and sizes the way people do", () => {
  expect([0, 60_000, 3_660_000, 90_000_000, 172_800_000].map(duration)).toEqual(["less than a minute", "1 minute", "1 hour 1 minute", "1 day 1 hour", "2 days"]);
  expect([2_200_000_000, 117_000_000_000].map(gigabytes)).toEqual(["2.2 GB", "117 GB"]);
});

it("explains a step it does not know in general words", () => {
  const install: Operation = { id: "1", kind: "INSTALL", state: "ACTIVE", phase: "GAME", startedAt: 0 };
  expect(progressText({ ...install, step: "downloading" })).toBe("Downloading Valheim");
  expect(progressText({ ...install, step: "reconfiguring" })).toBe("Getting Valheim from Steam");
  expect(progressText({ ...install, phase: "PACK" })).toBe("Installing the newest BepInEx");
});

it("adds each reading once and forgets those older than an hour", () => {
  const stats = { intervalMs: 5000, samples: [{ at: 0 }, { at: 3_000_000 }] };
  expect(addSample(stats, { sample: { at: 3_000_000 } })).toBe(stats);
  expect(addSample(stats, { sample: { at: 3_605_000 } })?.samples.map((sample) => sample.at)).toEqual([3_000_000, 3_605_000]);
  expect(addSample(undefined, { sample: { at: 1 } })).toBeUndefined();
});
