export interface StreamCallbacks {
  onEvent: (name: string, data: unknown) => void;
  onOpen?: () => void;
  /** The connection broke. It is tried again until the stream is closed. */
  onLost?: () => void;
  /** The server refused it, for example because access was taken away. The browser does not say why. */
  onRefused?: () => void;
}

const FIRST_WAIT_MS = 1_000;
const LONGEST_WAIT_MS = 15_000;

/**
 * Follows a server-sent event stream. A browser repeats a broken connection by itself, but gives up for good
 * after any error answer, such as the one a proxy sends while the panel restarts. This does not.
 */
export function openStream(url: () => string, names: string[], callbacks: StreamCallbacks): () => void {
  let source: EventSource;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let wait = FIRST_WAIT_MS;
  const connect = () => {
    source = new EventSource(url());
    for (const name of names) {
      source.addEventListener(name, (event) => callbacks.onEvent(name, JSON.parse((event as MessageEvent<string>).data)));
    }
    source.addEventListener("open", () => {
      wait = FIRST_WAIT_MS;
      callbacks.onOpen?.();
    });
    source.addEventListener("error", () => {
      callbacks.onLost?.();
      if (source.readyState !== EventSource.CLOSED) return;
      callbacks.onRefused?.();
      timer = setTimeout(connect, wait);
      wait = Math.min(wait * 2, LONGEST_WAIT_MS);
    });
  };
  connect();
  return () => {
    clearTimeout(timer);
    source.close();
  };
}
