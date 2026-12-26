import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { openStream } from "./stream";

class FakeSource extends EventTarget {
  static readonly CLOSED = 2;
  static all: FakeSource[] = [];
  readyState = 1;
  constructor(readonly url: string) {
    super();
    FakeSource.all.push(this);
  }
  close() {
    this.readyState = 2;
  }
  fail(readyState: number) {
    this.readyState = readyState;
    this.dispatchEvent(new Event("error"));
  }
}

beforeEach(() => {
  vi.useFakeTimers();
  FakeSource.all = [];
  vi.stubGlobal("EventSource", FakeSource);
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

it("leaves a broken connection to the browser, but starts again after a refusal", () => {
  const seen: string[] = [];
  let last = 0;
  const close = openStream(() => `/s?after=${last}`, ["lines"], { onEvent: (_, data) => seen.push(String(data)), onLost: () => seen.push("lost"), onRefused: () => seen.push("refused") });
  FakeSource.all[0]?.dispatchEvent(new MessageEvent("lines", { data: "7" }));
  last = 7;
  FakeSource.all[0]?.fail(0);
  vi.advanceTimersByTime(60_000);
  expect(FakeSource.all).toHaveLength(1);

  FakeSource.all[0]?.fail(2);
  vi.advanceTimersByTime(1_000);
  expect(FakeSource.all.map((source) => source.url)).toEqual(["/s?after=0", "/s?after=7"]);
  // Waits longer each time, so a panel that is down is not flooded.
  FakeSource.all[1]?.fail(2);
  vi.advanceTimersByTime(1_000);
  expect(FakeSource.all).toHaveLength(2);
  vi.advanceTimersByTime(1_000);
  expect(FakeSource.all).toHaveLength(3);
  expect(seen).toEqual(["7", "lost", "lost", "refused", "lost", "refused"]);

  FakeSource.all[2]?.fail(2);
  close();
  vi.advanceTimersByTime(60_000);
  expect(FakeSource.all).toHaveLength(3);
});
