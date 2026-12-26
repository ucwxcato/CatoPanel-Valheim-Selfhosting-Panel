export const parentOf = (path: string) => (path.includes("/") ? path.slice(0, path.lastIndexOf("/")) : "");
export const nameOf = (path: string) => path.slice(path.lastIndexOf("/") + 1);
export const inFolder = (folder: string, name: string) => (folder ? `${folder}/${name}` : name);

export function sizeText(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 ** 2) return `${Math.round(bytes / 1024)} KB`;
  if (bytes < 1024 ** 3) return `${(bytes / 1024 ** 2).toFixed(1)} MB`;
  return `${(bytes / 1024 ** 3).toFixed(1)} GB`;
}

/** Only what cannot work at all. The server decides about everything else. */
export function nameProblem(name: string): string | undefined {
  return !name || /[\\/]/.test(name) || name === "." || name === ".." ? "Enter a name without slashes." : undefined;
}

export interface ConfigEntry {
  section: string;
  key: string;
  value: string;
}
export const entryId = ({ section, key }: Pick<ConfigEntry, "section" | "key">) => `${section}/${key}`;

/** Edits that differ from what the file says now. */
export function realChanges<T extends ConfigEntry>(entries: T[], edits: Record<string, string>): ConfigEntry[] {
  return entries.flatMap(({ section, key, value }) => {
    const edit = edits[entryId({ section, key })];
    return edit === undefined || edit === value ? [] : [{ section, key, value: edit }];
  });
}

/** Switches one of several values that are separated by commas, in the order of [options]. Values nobody listed stay. */
export function toggleOption(value: string, option: string, on: boolean, options: string[]): string {
  const chosen = new Set(value.split(",").map((part) => part.trim()).filter(Boolean));
  if (on) chosen.add(option);
  else chosen.delete(option);
  return [...options.filter((known) => chosen.has(known)), ...[...chosen].filter((part) => !options.includes(part))].join(", ");
}
