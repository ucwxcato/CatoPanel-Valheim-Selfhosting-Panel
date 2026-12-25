import { SERVER_STATES, type ServerState } from "./states";

export function ServerStateMark({ state }: { state: ServerState }) {
  const { word, tone, shape } = SERVER_STATES[state];
  return (
    <span className={`state tone-${tone}`}>
      <svg viewBox="0 0 12 12" aria-hidden="true">
        <path d={shape} fill="currentColor" />
      </svg>
      {word}
    </span>
  );
}
