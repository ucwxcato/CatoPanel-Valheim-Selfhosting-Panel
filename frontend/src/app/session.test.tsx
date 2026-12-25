import { fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { api } from "../api/client";
import { App } from "../App";
import { queryClient, signedOut } from "./session";

const me = { id: "u1", username: "Astrid", twoFactorEnabled: false, csrfToken: "t", grants: [] };
let session: object | null = me;

beforeEach(() => {
  session = me;
  history.replaceState(null, "", "/account");
  const signedOutProblem = { type: "about:blank", title: "Sign in.", status: 401, code: "SIGNED_OUT", requestId: "r" };
  const answer = async (path: string) =>
    session ? { data: path === "/auth/me" ? session : [], response: new Response() } : { error: signedOutProblem, response: new Response(null, { status: 401 }) };
  vi.spyOn(api, "GET").mockImplementation(answer as never);
  vi.spyOn(api, "POST").mockImplementation(answer as never);
});
afterEach(() => {
  queryClient.clear();
  vi.restoreAllMocks();
});

it("signing out shows the sign-in page even if the old page redraws first", async () => {
  render(<App />);
  const glass = await screen.findByLabelText(/Glass effects/);
  session = null;
  signedOut();
  // Redraws the page before it has heard that nobody is signed in.
  fireEvent.click(glass);
  expect(await screen.findByLabelText("User name")).toBeInTheDocument();
});

it("a session that ended elsewhere leads to the sign-in page", async () => {
  render(<App />);
  await screen.findByLabelText(/Glass effects/);
  session = null;
  fireEvent.click(screen.getByRole("button", { name: "Sign out" }));
  expect(await screen.findByLabelText("User name")).toBeInTheDocument();
});
