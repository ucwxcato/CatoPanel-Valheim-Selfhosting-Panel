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
export type PlayerList = Schemas["PlayerList"];
export type FileEntry = Schemas["FileEntry"];
export type FileContent = Schemas["FileContent"];
export type ConfigFile = Schemas["ConfigFile"];
export type Mods = Schemas["Mods"];
export type Mod = Schemas["Mod"];
export type ModPlan = Schemas["ModPlan"];
export type ClientLabel = Schemas["ClientLabel"];
export type ActivityGroup = Schemas["ActivityGroup"];
export type ActivityEvent = Schemas["ActivityEvent"];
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

type Progress = (part: number) => void;

export async function upload(serverId: string, path: string, file: File, replace: boolean, onProgress: Progress, signal: AbortSignal): Promise<void> {
  await sendFile(`/servers/${encodeURIComponent(serverId)}/files/upload?path=${encodeURIComponent(path)}&replace=${replace}`, file, onProgress, signal);
}

export async function uploadMod(serverId: string, file: File, onProgress: Progress, signal: AbortSignal): Promise<ModPlan> {
  return JSON.parse(await sendFile(`/servers/${encodeURIComponent(serverId)}/mods/plan/upload?name=${encodeURIComponent(file.name)}`, file, onProgress, signal)) as ModPlan;
}

/** Gives the answer's text. Not with fetch, which cannot say how far an upload is. */
function sendFile(path: string, file: File, onProgress: Progress, signal: AbortSignal): Promise<string> {
  return new Promise((resolve, reject) => {
    const request = new XMLHttpRequest();
    request.open("POST", `/api/v1${path}`);
    request.setRequestHeader("Content-Type", "application/octet-stream");
    request.setRequestHeader("X-CSRF-Token", csrfToken);
    request.upload.addEventListener("progress", (event) => { if (event.lengthComputable) onProgress(event.loaded / event.total); });
    request.addEventListener("load", () => {
      if (request.status < 300) return resolve(request.responseText);
      try {
        reject(new ProblemError(toProblem(JSON.parse(request.responseText))));
      } catch {
        reject(new ProblemError(toProblem(null)));
      }
    });
    request.addEventListener("error", () => reject(new ProblemError(toProblem(null))));
    request.addEventListener("abort", () => reject(new ProblemError(toProblem(null))));
    signal.addEventListener("abort", () => request.abort());
    request.send(file);
  });
}
