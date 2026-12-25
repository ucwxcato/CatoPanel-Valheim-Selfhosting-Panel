import { QueryClient, useQuery } from "@tanstack/react-query";
import { createContext, useContext } from "react";
import { api, ProblemError, setCsrfToken, unwrap, type Me, type Scope } from "../api/client";

const ME = ["me"];

/** The session ended somewhere else. Everything on screen may belong to someone who is signed out now. */
export function noticeSignedOut(error: unknown): void {
  if (error instanceof ProblemError && error.problem.code === "SIGNED_OUT") signedOut();
}

export const queryClient: QueryClient = new QueryClient({
  defaultOptions: {
    queries: { retry: (count, error) => count < 2 && error instanceof ProblemError && error.problem.status >= 500, staleTime: 5_000 },
  },
});
queryClient.getQueryCache().config.onError = noticeSignedOut;

/** The signed-in user, null when signed out, undefined while loading. */
export function useSession() {
  return useQuery({
    queryKey: ME,
    queryFn: async () => {
      try {
        const me = await unwrap(api.GET("/auth/me"));
        setCsrfToken(me.csrfToken);
        return me;
      } catch (error) {
        if (error instanceof ProblemError && error.problem.status === 401) return null;
        throw error;
      }
    },
  });
}

/**
 * Filled by the parent of every signed-in screen. Reading the query in each screen instead can crash one:
 * it sees that nobody is signed in just before its parent does, and draws once more without a user.
 */
export const MeContext = createContext<Me | null>(null);

export function useMe(): Me {
  const data = useContext(MeContext);
  if (!data) throw new Error("This screen is only for signed-in users");
  return data;
}

export function signedIn(me: Me): void {
  queryClient.removeQueries({ predicate: (query) => query.queryKey[0] !== "me" });
  setCsrfToken(me.csrfToken);
  queryClient.setQueryData(ME, me);
}

export function signedOut(): void {
  setCsrfToken("");
  queryClient.setQueryData(ME, null);
  queryClient.removeQueries({ predicate: (query) => query.queryKey[0] !== "me" });
}

export const refreshMe = () => queryClient.invalidateQueries({ queryKey: ME });

/** Decides only what to show. The server checks every request again. */
export function can(me: Me, scope: Scope, serverId?: string): boolean {
  return me.grants.some((grant) =>
    grant.serverId === undefined
      ? grant.scope === "admin" || grant.scope === scope
      : grant.serverId === serverId && scope.startsWith("server.") && (grant.scope === scope || grant.scope === "server.admin"),
  );
}
