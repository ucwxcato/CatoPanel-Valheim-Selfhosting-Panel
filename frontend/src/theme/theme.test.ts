import { readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

const css = readFileSync("src/theme/tokens.css", "utf8");
const tokens = new Map([...css.matchAll(/--color-([\w-]+): (#[0-9a-f]{6});/g)].map((m) => [m[1]!, m[2]!]));

function token(name: string): string {
  const value = tokens.get(name);
  if (!value) throw new Error(`No token ${name}`);
  return value;
}

function luminance(hex: string): number {
  const [r, g, b] = [1, 3, 5].map((at) => {
    const c = Number.parseInt(hex.slice(at, at + 2), 16) / 255;
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  }) as [number, number, number];
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrast(a: string, b: string): number {
  const [low, high] = [luminance(token(a)), luminance(token(b))].toSorted((x, y) => x - y) as [number, number];
  return (high + 0.05) / (low + 0.05);
}

const backgrounds = ["bg-base", "bg-panel", "bg-raised", "bg-console"];

describe("Mead Hall contrast", () => {
  it.each(["text", "text-muted", "accent-mead", "ok-moss", "danger-ember", "info-frost"])("%s is readable on every background", (name) => {
    for (const background of backgrounds) expect(contrast(name, background), background).toBeGreaterThanOrEqual(5.1);
  });

  it("control outlines are visible on every background", () => {
    for (const background of backgrounds) expect(contrast("border-control", background), background).toBeGreaterThanOrEqual(3.6);
  });

  it("text on a primary button is readable, also on hover", () => {
    expect(contrast("bg-base", "accent-mead")).toBeGreaterThanOrEqual(5.1);
    expect(contrast("bg-base", "accent-mead-lit")).toBeGreaterThanOrEqual(5.1);
  });

  it("matches the colours in the plan", () => {
    const plan = readFileSync("../DOCS/DEVPLAN.md", "utf8");
    const rows = [...plan.matchAll(/^\| `([\w-]+)` \| `(#[0-9A-F]{6})` \|/gm)];
    expect(rows.length).toBe(11);
    for (const [, name, hex] of rows) expect(token(name!), name).toBe(hex!.toLowerCase());
  });
});

it("only the token file contains hex colours", () => {
  const offenders = readdirSync("src", { recursive: true, encoding: "utf8" })
    .filter((file) => /\.(css|tsx?)$/.test(file) && !/tokens\.css$|\.test\.tsx?$/.test(file))
    .filter((file) => /#(?:[0-9a-f]{3,4}|[0-9a-f]{6}|[0-9a-f]{8})\b/i.test(readFileSync(join("src", file), "utf8")));
  expect(offenders).toEqual([]);
});
