const STEAM = /^[0-9]{17}$/;

export interface IdAdvice {
  text: string;
  /** What was probably meant. */
  use?: string;
}

/** Help while adding a player. The server checks again, and "Edit as text" allows anything. */
export function idAdvice(typed: string): IdAdvice | null {
  const id = typed.trim();
  if (!id) return { text: "Enter a player ID." };
  if (STEAM.test(id)) return { text: "That is a Steam ID without its prefix.", use: `Steam_${id}` };
  const [, prefix, value] = /^([A-Za-z0-9]+)_(\S+)$/.exec(id) ?? [];
  if (!prefix || !value) return { text: "This is not a player ID, so it would not affect anyone. IDs look like Steam_76561190000000001. Players find theirs in the game with F2." };
  const known = ["Steam", "Xbox", "V"].find((name) => name.toLowerCase() === prefix.toLowerCase());
  if ((known === "Steam" && !STEAM.test(value)) || (known === "Xbox" && !/^[0-9]+$/.test(value))) return { text: known === "Steam" ? "A Steam ID has 17 digits after Steam_." : "An Xbox ID has only digits after Xbox_." };
  if (known && known !== prefix) return { text: "The game needs the exact capitals.", use: `${known}_${value}` };
  return null;
}

export const platform = (id: string) => (STEAM.test(id) ? "Steam" : ({ Steam: "Steam", Xbox: "Xbox", V: "Any platform" }[id.split("_")[0] ?? ""] ?? "Unknown"));
