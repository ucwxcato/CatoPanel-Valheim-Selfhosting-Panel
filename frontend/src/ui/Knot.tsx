import { useId } from "react";
import type { Tone } from "./states";

const PITCH = 44;
const SWING = 6.2;

function strand(sign: 1 | -1, from: number, to: number): string {
  let path = "";
  for (let x = from; x <= to; x += 2) {
    const y = 10 + sign * SWING * Math.sin((2 * Math.PI * x) / PITCH);
    path += `${path ? "L" : "M"}${x} ${y.toFixed(2)}`;
  }
  return path;
}

// Both strands, then the first again over the middle crossing so they weave.
const STRANDS = [strand(1, -6, PITCH + 6), strand(-1, -6, PITCH + 6), strand(1, 14, 30)];

/** The knotwork band. On a server page it takes the colour of the server's state. */
export function Knot({ tone }: { tone: Tone }) {
  const id = useId();
  return (
    <svg className={`knot tone-${tone}`} aria-hidden="true">
      <defs>
        <pattern id={id} width={PITCH} height={20} patternUnits="userSpaceOnUse">
          {STRANDS.map((d) => (
            <g key={d} fill="none">
              <path d={d} stroke="var(--color-bg-base)" strokeWidth={7.5} />
              <path d={d} stroke="currentColor" strokeWidth={3.2} />
            </g>
          ))}
        </pattern>
      </defs>
      <rect width="100%" height={20} fill={`url(#${id})`} />
    </svg>
  );
}
