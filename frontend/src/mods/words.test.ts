import { expect, test } from "vitest";
import { names, stepText } from "./words";

const step = { key: "A-Boats", name: "Boats", label: "BOTH", files: [], skipped: [], bytes: 1 } as const;
const text = (more: Partial<Parameters<typeof stepText>[0]>) => stepText({ ...step, files: [], skipped: [], kind: "INSTALL", ...more });

test("says what each step does", () => {
  expect(text({ version: "1.0.0" })).toBe("Adds Boats 1.0.0.");
  expect(text({})).toBe("Adds Boats.");
  expect(text({ version: "1.0.0", neededBy: "Fleet" })).toBe("Adds Boats 1.0.0, which Fleet needs.");
  expect(text({ kind: "UPDATE", version: "2.0.0", from: "1.0.0" })).toBe("Changes Boats from 1.0.0 to 2.0.0.");
  expect(text({ kind: "UPDATE", version: "2.0.0", from: "2.0.0" })).toBe("Installs Boats 2.0.0 again.");
  expect(text({ kind: "UPDATE" })).toBe("Replaces the Boats that is there.");
  expect(text({ kind: "ENABLE", version: "1.0.0", neededBy: "Fleet" })).toBe("Turns on Boats, which Fleet needs.");
});

test("joins names", () => {
  expect([names([]), names(["A"]), names(["A", "B"]), names(["A", "B", "C"])]).toEqual(["", "A", "A and B", "A, B and C"]);
});
