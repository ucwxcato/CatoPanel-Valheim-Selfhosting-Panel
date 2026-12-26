import "@testing-library/jest-dom/vitest";
import { cleanup } from "@testing-library/react";
import { afterEach } from "vitest";

afterEach(cleanup);

// jsdom has no server-sent events. Tests that need them bring their own.
class SilentEventSource extends EventTarget {
  static readonly CLOSED = 2;
  readonly readyState = 0;
  close(): void {
    this.dispatchEvent(new Event("close"));
  }
}
globalThis.EventSource ??= SilentEventSource as unknown as typeof EventSource;
