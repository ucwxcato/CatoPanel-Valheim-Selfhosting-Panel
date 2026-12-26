import createClient, { type Middleware } from "openapi-fetch";
import type { components, paths } from "./schema";

type Schemas = components["schemas"];
export type Problem = Schemas["Problem"];
export type Me = Schemas["Me"];
export type Scope = Schemas["Scope"];
export type Member = Schemas["Member"];
export type Invite = Schemas["Invite"];
export type User = Schemas["User"];
export type Server = Schemas["ServerSummary"];
export type ServerDetail = Schemas["ServerDetail"];
export type Operation = Schemas["Operation"];
export type ServerNotice = Schemas["ServerNotice"];
export type Stats = Schemas["Stats"];
export type StatsUpdate = Schemas["StatsUpdate"];
export type ServerSettings = Schemas["ServerSettings"];
export type SettingsView = Schemas["SettingsView"];
export type SettingsPreview = Schemas["SettingsPreview"];
export type ConsoleLines = Schemas["ConsoleLines"];

export class ProblemError extends Error {
  constructor(readonly problem: Problem) {
    super(problem.title);
  }
}

let csrfToken = "";
/** Comes with the signed-in user. The server refuses changes without it. */
export function setCsrfToken(token: string): void {
  csrfToken = token;
}

const addCsrf: Middleware = {
  onRequest({ request }) {
    if (request.method !== "GET" && csrfToken) request.headers.set("X-CSRF-Token", csrfToken);
    return request;
  },
};

export const api = createClient<paths>({ baseUrl: "/api/v1", credentials: "same-origin" });
api.use(addCsrf);

/** The middleware fills this in. It only satisfies the contract's type, which requires the header. */
export const csrf = { "X-CSRF-Token": "" };

/** Turns whatever a failed request returned into a problem the screens can show. */
export function toProblem(error: unknown): Problem {
  if (error instanceof ProblemError) return error.problem;
  if (typeof error === "object" && error !== null && "code" in error && "title" in error) return error as Problem;
  return {
    type: "about:blank",
    title: "The panel did not answer. Check your connection and try again.",
    status: 503,
    code: "NO_ANSWER",
    requestId: "none",
  };
}

/** Gives the data or throws a [ProblemError], which is what react-query and the forms expect. */
export async function unwrap<T>(call: Promise<{ data?: T; error?: unknown; response: Response }>): Promise<T> {
  let result;
  try {
    result = await call;
  } catch (error) {
    throw new ProblemError(toProblem(error));
  }
  if (!result.response.ok) throw new ProblemError(toProblem(result.error));
  return result.data as T;
}
