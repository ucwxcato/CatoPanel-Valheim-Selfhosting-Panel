import type { Tone } from "../ui/states";

export interface Span {
  text: string;
  tone?: Tone;
  bold?: boolean;
}

const TONES: Record<number, Tone> = { 0: "muted", 1: "ember", 2: "moss", 3: "mead", 4: "frost", 5: "frost", 6: "frost" };
// The server lets only colour codes through, so there is nothing else to know here.
// oxlint-disable-next-line no-control-regex
const CODE = /\u001B\[([0-9;]*)m/;

/** Splits a line into coloured parts. Text stays text: nothing here can become HTML. */
export function parseAnsi(line: string): Span[] {
  const spans: Span[] = [];
  let tone: Tone | undefined;
  let bold = false;
  // With a group in the pattern, split also returns the codes: text, code, text, code, text.
  line.split(CODE).forEach((part, index) => {
    if (index % 2 === 0) {
      if (part) spans.push({ text: part, ...(tone && { tone }), ...(bold && { bold }) });
      return;
    }
    const codes = part.split(";").map(Number);
    for (let i = 0; i < codes.length; i++) {
      const code = codes[i] ?? 0;
      if (code === 0) [tone, bold] = [undefined, false];
      else if (code === 1) bold = true;
      else if (code === 22) bold = false;
      else if (code === 39) tone = undefined;
      else if ((code >= 30 && code <= 37) || (code >= 90 && code <= 97)) tone = TONES[code % 10];
      // 256 colours and true colour have numbers of their own behind them. Those must not be read as codes.
      else if (code === 38 || code === 48) i += codes[i + 1] === 5 ? 2 : 4;
    }
  });
  return spans;
}
