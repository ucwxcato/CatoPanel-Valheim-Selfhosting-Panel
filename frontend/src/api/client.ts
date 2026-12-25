import createClient from "openapi-fetch";
import type { components, paths } from "./schema";

export type Problem = components["schemas"]["Problem"];

export const api = createClient<paths>({ baseUrl: "/api/v1", credentials: "same-origin" });

/** Turns whatever a failed request returned into a problem the screens can show. */
export function toProblem(error: unknown): Problem {
  if (typeof error === "object" && error !== null && "code" in error && "title" in error) return error as Problem;
  return {
    type: "about:blank",
    title: "The panel did not answer. Check your connection and try again.",
    status: 503,
    code: "NO_ANSWER",
    requestId: "none",
  };
}
