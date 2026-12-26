import { expect, it } from "vitest";
import { idAdvice, platform } from "./ids";

const NUMBER = "76561190000000001";

it("accepts IDs the game knows and helps with near misses", () => {
  for (const good of [`Steam_${NUMBER}`, "Xbox_123", "V_abc", "PSN_someone", ` V_abc `]) expect(idAdvice(good), good).toBeNull();
  expect(idAdvice(NUMBER)?.use).toBe(`Steam_${NUMBER}`);
  expect(idAdvice(`steam_${NUMBER}`)?.use).toBe(`Steam_${NUMBER}`);
  for (const bad of ["", "astrid", "Steam_123", "Xbox_1a", "Astrid the Bold", "// V_abc"]) expect(idAdvice(bad)?.text, bad).toBeTruthy();
});

it("names the platform", () => {
  expect([NUMBER, `Steam_${NUMBER}`, "Xbox_1", "V_1", "astrid"].map(platform)).toEqual(["Steam", "Steam", "Xbox", "Any platform", "Unknown"]);
});
