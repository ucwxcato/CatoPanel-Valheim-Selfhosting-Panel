import type { Scope } from "../api/client";

/** What each server permission is called on screen, in reading order. */
export const SERVER_SCOPES: [Scope, string][] = [
  ["server.view", "See server status"],
  ["server.console.view", "Read the console"],
  ["server.start", "Start the server"],
  ["server.stop", "Stop the server"],
  ["server.kill", "Force stop"],
  ["server.install", "Update the game"],
  ["server.lists.view", "See player lists"],
  ["server.lists.edit", "Edit admins and bans"],
  ["server.settings.view", "See settings"],
  ["server.settings.edit", "Change settings"],
  ["server.secrets.view", "Reveal the server password"],
  ["server.files.view", "Browse and open files"],
  ["server.files.edit", "Edit and upload files"],
  ["server.sftp", "Connect with SFTP"],
  ["server.mods.view", "See mods"],
  ["server.mods.manage", "Install and change mods"],
  ["server.users.view", "See who has access"],
  ["server.users.manage", "Invite people and set access"],
  ["server.audit.view", "See activity"],
  ["server.delete", "Delete the server"],
  ["server.admin", "Everything on this server, now and later"],
];

export const PANEL_SCOPES: [Scope, string][] = [
  ["admin", "Everything on the whole panel"],
  ["servers.create", "Create servers"],
  ["users.view", "See all accounts"],
  ["users.manage", "Turn accounts off and sign people out"],
  ["audit.view", "See activity on the whole panel"],
];

export interface Preset {
  name: string;
  scopes: Scope[];
}

const same = (a: readonly Scope[], b: readonly Scope[]) => a.length === b.length && a.every((scope) => b.includes(scope));

/** The role whose permissions these are, or "Custom". */
export const roleName = (scopes: readonly Scope[], presets: readonly Preset[]) => presets.find((preset) => same(preset.scopes, scopes))?.name ?? "Custom";
