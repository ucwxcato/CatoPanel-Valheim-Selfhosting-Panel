import type { ClientLabel, ModPlan } from "../api/client";

export const LABELS: Record<ClientLabel, string> = {
  SERVER: "Server only",
  CLIENT: "Client only",
  BOTH: "Server and clients",
  UNKNOWN: "Unknown",
};

export const SOURCES: Record<ModSource, string> = { THUNDERSTORE: "from Thunderstore", HEXIUM: "from Hexium", UPLOAD: "from a zip file" };

type Step = ModPlan["steps"][number];
type ModSource = NonNullable<Step["source"]>;

/** What one step of a plan does, as a sentence. */
export function stepText({ kind, name, version, from, neededBy }: Step): string {
  const why = neededBy ? `, which ${neededBy} needs` : "";
  if (kind === "ENABLE") return `Turns on ${name}${why}.`;
  const full = version ? `${name} ${version}` : name;
  if (kind === "INSTALL") return `Adds ${full}${why}.`;
  if (!from || !version) return `Replaces the ${name} that is there${why}.`;
  if (from === version) return `Installs ${full} again${why}.`;
  return `Changes ${name} from ${from} to ${version}${why}.`;
}

/** Names as people say them: "A", "A and B", "A, B and C". */
export function names(all: string[]): string {
  return all.length < 2 ? (all[0] ?? "") : `${all.slice(0, -1).join(", ")} and ${all.at(-1)}`;
}
