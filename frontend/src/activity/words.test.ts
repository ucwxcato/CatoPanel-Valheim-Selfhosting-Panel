import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, test } from "vitest";
import { ACTIONS, actionText, byDay, detailLines } from "./words";

/** Every action name the daemon writes down. */
function written(): string[] {
  const root = join(import.meta.dirname, "../../../daemon/src/main/kotlin/dev/catopanel/daemon");
  const names = ["service", "servers"].flatMap((folder) => readdirSync(join(root, folder)).flatMap((file) =>
    [...readFileSync(join(root, folder, file), "utf8").matchAll(/"((?:auth|users|access|invite|server|settings|lists|mods|files|sftp)\.[a-z0-9.-]+[a-z0-9])"/g)].map((match) => match[1] ?? "")));
  const operations = ["INSTALL", "START", "STOP", "RESTART", "KILL", "DELETE", "MODS"].map((kind) => `server.${kind.toLowerCase()}`);
  return [...new Set([...names, ...operations])];
}

describe("activity", () => {
  test("has words for every action of the daemon", () => {
    const names = written();
    expect(names.length).toBeGreaterThan(40);
    expect(names.filter((name) => !ACTIONS[name])).toEqual([]);
    expect(actionText("PUT /servers/{serverId}/settings")).toBe("Something without permission");
  });

  test("tells what changed", () => {
    expect(detailLines({ action: "users.grants", details: { added: ["server.start", "audit.view"], removed: [] } })).toEqual(["Added: Start the server, See activity on the whole panel"]);
    expect(detailLines({ action: "settings.apply", details: { port: ["2456", "2458"] } })).toEqual(["Port: 2456, now 2458"]);
    expect(detailLines({ action: "settings.apply", details: { "worldRules.modifiers.combat": ["none", "hard"] } })[0]).toContain("From the preset, now");
    expect(detailLines({ action: "files.move", details: { to: ["game/a", "game/b"], via: ["SFTP"] } })).toEqual(["To: game/b", "Through: SFTP"]);
    expect(detailLines({ action: "server.create", details: { port: ["2456"], runner: ["BEPINEX"] } })).toEqual(["Port: 2456", "Mods: Start with mods"]);
  });

  test("keeps days apart", () => {
    const noon = new Date(2026, 11, 26, 12).getTime();
    expect(byDay([{ at: noon }, { at: noon - 3_600_000 }, { at: noon - 86_400_000 }]).map((it) => it.events.length)).toEqual([2, 1]);
  });
});
