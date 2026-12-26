import { PANEL_SCOPES, SERVER_SCOPES } from "../access/scopes";
import type { ActivityEvent, ActivityGroup } from "../api/client";
import { describe } from "../settings/form";

/** What a person tried to do. The outcome is shown next to it, so none of these say that it worked. */
export const ACTIONS: Record<string, string> = {
  "auth.login": "Sign in",
  "auth.code": "Two-factor code",
  "auth.logout": "Sign out",
  "auth.reauth": "Enter the password again",
  "auth.password": "Change own password",
  "auth.session.end": "Sign out another device",
  "auth.2fa.on": "Turn on two-factor sign-in",
  "auth.2fa.off": "Turn off two-factor sign-in",
  "users.create-owner": "Create an owner account",
  "users.password.reset": "Reset a password",
  "users.2fa.reset": "Reset two-factor sign-in",
  "users.disable": "Turn an account off",
  "users.enable": "Turn an account on",
  "users.sessions.end": "Sign someone out everywhere",
  "users.grants": "Change panel-wide permissions",
  "access.change": "Change access to the server",
  "invite.create": "Create an invite",
  "invite.revoke": "Cancel an invite",
  "invite.accept": "Accept an invite",
  "server.create": "Create the server",
  "server.delete": "Delete the server",
  "server.install": "Install or update the game",
  "server.start": "Start the server",
  "server.stop": "Stop the server",
  "server.restart": "Restart the server",
  "server.kill": "Force stop the server",
  "server.vanilla": "Switch to running without mods",
  "server.mods": "Change mods",
  "settings.draft": "Save settings for later",
  "settings.discard": "Discard saved settings",
  "settings.apply": "Apply settings",
  "settings.reveal": "Show the server password",
  "lists.change": "Change a player list",
  "mods.install": "Add or update a mod",
  "mods.enable": "Turn a mod on",
  "mods.disable": "Turn a mod off",
  "mods.remove": "Remove a mod",
  "mods.pack.remove": "Remove BepInEx",
  "mods.label": "Change who needs a mod",
  "mods.check": "Check mod files",
  "files.save": "Edit a file",
  "files.config": "Change a mod's settings",
  "files.upload": "Upload a file",
  "files.download": "Download a file",
  "files.mkdir": "Make a folder",
  "files.move": "Move or rename",
  "files.delete": "Delete a file or folder",
  "files.extract": "Unpack a zip file",
  "sftp.login": "Connect with SFTP",
  "sftp.password.create": "Create an SFTP password",
  "sftp.password.remove": "Remove an SFTP password",
};

export const GROUPS: readonly (readonly [ActivityGroup | "ALL", string])[] = [
  ["ALL", "Everything"], ["SERVER", "Server"], ["SETTINGS", "Settings"], ["PLAYERS", "Player lists"], ["MODS", "Mods"],
  ["FILES", "Files"], ["PEOPLE", "People"], ["SIGN_IN", "Sign-in"], ["PROBLEMS", "Failed or refused"],
];

const SCOPES = new Map<string, string>([...PANEL_SCOPES, ...SERVER_SCOPES]);
const LISTS: Record<string, string> = { added: "Added", removed: "Removed", scopes: "Permissions", missing: "Needs the permission", changed: "Changed", changes: "Changes" };
const PLAIN: Record<string, string> = { via: "Through", mode: "Mode", port: "Port", world: "World", files: "Files", configs: "Config files", reason: "Reason", label: "Who needs it" };

export const actionText = (action: string) => ACTIONS[action] ?? (/^[A-Z]+ \//.test(action) ? "Something without permission" : action);

/** One short line for each thing that is known about the event. */
export function detailLines({ action, details }: Pick<ActivityEvent, "action" | "details">): string[] {
  return Object.entries(details).flatMap(([key, values]) => {
    if (values.length === 0) return [];
    if (LISTS[key]) return [`${LISTS[key]}: ${values.map((value) => SCOPES.get(value) ?? value).join(", ")}`];
    if (action === "files.move" && key === "to") return [`To: ${values.at(-1)}`];
    if (action.startsWith("settings.") && values.length === 2) {
      // The daemon writes "none" for a value that was not set.
      const [before, after] = values.map((value) => (value === "none" ? undefined : value));
      const change = describe({ field: key, ...(before !== undefined && { before }), ...(after !== undefined && { after }) });
      return [`${change.label}: ${change.before}, now ${change.after}`];
    }
    if (key === "runner") return [`Mods: ${values.at(-1) === "BEPINEX" ? "Start with mods" : "Start without mods"}`];
    return [`${PLAIN[key] ?? (key === "to" ? "To" : key)}: ${values.length === 2 ? `${values[0]}, now ${values[1]}` : values.join(", ")}`];
  });
}

/** Neighbours of the same day together, in the reader's own time zone. */
export function byDay<T extends { at: number }>(events: readonly T[]): { day: string; events: T[] }[] {
  const days: { day: string; events: T[] }[] = [];
  for (const event of events) {
    const day = new Date(event.at).toLocaleDateString(undefined, { dateStyle: "full" });
    const last = days.at(-1);
    if (last?.day === day) last.events.push(event);
    else days.push({ day, events: [event] });
  }
  return days;
}
