import type { ServerSettings, SettingsPreview } from "../api/client";

/** What the form holds. Numbers stay text, so that a half-typed one is not changed under the person's hands. */
export interface Form {
  name: string;
  world: string;
  /** Empty keeps the password as it is. */
  password: string;
  port: string;
  public: boolean;
  crossplay: boolean;
  instanceId: string | undefined;
  saveMinutes: string;
  backups: string;
  shortHours: string;
  longHours: string;
  managed: boolean;
  preset: Rules["preset"];
  modifiers: Record<string, string>;
  keys: string[];
  runner: ServerSettings["runner"];
}
type Rules = NonNullable<ServerSettings["worldRules"]>;

export const PRESETS: Record<Rules["preset"], { label: string; text: string }> = {
  normal: { label: "Normal", text: "The standard rules, nothing changed." },
  casual: { label: "Casual", text: "Enemies don't attack first and are weaker, no raids, more resources, and you keep your gear on death." },
  easy: { label: "Easy", text: "You hit harder, enemies hit softer, and raids come less often." },
  hard: { label: "Hard", text: "Enemies hit harder, move faster and level up more often. More raids." },
  hardcore: { label: "Hardcore", text: "The hardest enemies. Death deletes your items and resets your skills. No map." },
  immersive: { label: "Immersive", text: "No map, no portals, and fire spreads." },
  hammer: { label: "Hammer", text: "Building is free, no raids, and enemies don't attack first." },
};

export const MODIFIERS: Record<string, { label: string; values: string[] }> = {
  combat: { label: "Combat", values: ["veryeasy", "easy", "hard", "veryhard"] },
  deathpenalty: { label: "Death penalty", values: ["casual", "veryeasy", "easy", "hard", "hardcore"] },
  resources: { label: "Resources", values: ["muchless", "less", "more", "muchmore", "most"] },
  raids: { label: "Raids", values: ["none", "muchless", "less", "more", "muchmore"] },
  portals: { label: "Portals", values: ["casual", "hard", "veryhard"] },
};

export const VALUES: Record<string, string> = {
  none: "None", casual: "Casual", veryeasy: "Very easy", easy: "Easy", hard: "Hard", veryhard: "Very hard", hardcore: "Hardcore",
  muchless: "Much less", less: "Less", more: "More", muchmore: "Much more", most: "Most",
};

export const KEYS: Record<string, { label: string; official: boolean }> = {
  nobuildcost: { label: "Building is free", official: true },
  playerevents: { label: "Raids depend on each player's own progress", official: true },
  passivemobs: { label: "Enemies don't attack first", official: true },
  nomap: { label: "No map", official: true },
  fire: { label: "Fire spreads", official: false },
  noportals: { label: "No portals", official: false },
};

export function toForm(settings: ServerSettings): Form {
  const rules = settings.worldRules;
  return {
    name: settings.name,
    world: settings.world,
    password: "",
    port: String(settings.port),
    public: settings.public,
    crossplay: settings.crossplay,
    instanceId: settings.instanceId,
    saveMinutes: String(settings.saveIntervalSeconds / 60),
    backups: String(settings.backups),
    shortHours: String(settings.backupShortSeconds / 3600),
    longHours: String(settings.backupLongSeconds / 3600),
    managed: rules !== undefined,
    preset: rules?.preset ?? "normal",
    modifiers: rules?.modifiers ?? {},
    keys: rules?.keys ?? [],
    runner: settings.runner,
  };
}

export function toSettings(form: Form): ServerSettings {
  return {
    name: form.name,
    world: form.world,
    ...(form.password && { password: form.password }),
    port: Math.round(Number(form.port)),
    public: form.public,
    crossplay: form.crossplay,
    ...(form.instanceId !== undefined && { instanceId: form.instanceId }),
    saveIntervalSeconds: Math.round(Number(form.saveMinutes) * 60),
    backups: Math.round(Number(form.backups)),
    backupShortSeconds: Math.round(Number(form.shortHours) * 3600),
    backupLongSeconds: Math.round(Number(form.longHours) * 3600),
    ...(form.managed && { worldRules: { preset: form.preset, modifiers: form.modifiers, keys: form.keys } }),
    runner: form.runner,
  };
}

/** Everything as separate entries, under the names the server also uses. */
function entries(settings: ServerSettings): Map<string, string> {
  const { worldRules, password, ...plain } = settings;
  const all = new Map(Object.entries(plain).filter(([, value]) => value !== undefined).map(([name, value]) => [name, String(value)]));
  if (password) all.set("password", password);
  all.set("worldRules", worldRules ? "managed" : "unmanaged");
  if (worldRules) {
    all.set("worldRules.preset", worldRules.preset);
    for (const [name, value] of Object.entries(worldRules.modifiers)) all.set(`worldRules.modifiers.${name}`, value);
    for (const key of worldRules.keys) all.set(`worldRules.keys.${key}`, "on");
  }
  return all;
}

/** The names of the settings that differ. A new password counts, because the panel never sends the old one. */
export function changedFields(before: ServerSettings | undefined, after: ServerSettings): string[] {
  const [old, now] = [before ? entries(before) : new Map<string, string>(), entries(after)];
  return [...new Set([...now.keys(), ...old.keys()])].filter((name) => old.get(name) !== now.get(name));
}

const LABELS: Record<string, string> = {
  name: "Server name", world: "World", password: "Password", port: "Port", public: "Shown in the server list", crossplay: "Crossplay", instanceId: "Instance ID",
  saveIntervalSeconds: "Save the world every", backups: "Backups to keep", backupShortSeconds: "First backup after", backupLongSeconds: "Later backups every",
  runner: "Mods", worldRules: "World rules", "worldRules.preset": "Preset",
};

export function seconds(value: number): string {
  const [amount, unit] = value >= 3600 && value % 1800 === 0 ? [value / 3600, "hour"] : value >= 60 ? [Math.round(value / 6) / 10, "minute"] : [value, "second"];
  return `${amount} ${unit}${amount === 1 ? "" : "s"}`;
}

/** One line of the review, in words. */
export function describe({ field, before, after }: SettingsPreview["changes"][number]): { label: string; before: string; after: string } {
  const [, group, name = ""] = field.split(".");
  if (group === "modifiers") {
    const say = (value?: string) => (value === undefined ? "From the preset" : (VALUES[value] ?? value));
    return { label: MODIFIERS[name]?.label ?? name, before: say(before), after: say(after) };
  }
  if (group === "keys") return { label: KEYS[name]?.label ?? name, before: before ? "On" : "Off", after: after ? "On" : "Off" };
  const say = (value?: string): string => {
    if (value === undefined) return "Not set";
    if (field.endsWith("Seconds")) return seconds(Number(value));
    switch (field) {
      case "password": return "Hidden";
      case "public": case "crossplay": return value === "true" ? "On" : "Off";
      case "runner": return value === "BEPINEX" ? "Start with mods" : "Start without mods";
      case "worldRules": return value === "managed" ? "Set here" : "Left alone";
      case "worldRules.preset": return PRESETS[value as Rules["preset"]]?.label ?? value;
      default: return value;
    }
  };
  return { label: LABELS[field] ?? field, before: say(before), after: field === "password" ? "Changed" : say(after) };
}
