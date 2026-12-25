import type { ReactNode } from "react";
import type { Me } from "../api/client";
import { RecentSignInProvider } from "./feedback";
import { MeContext } from "./session";

/** Everything that needs a user goes inside, open dialogs included, so signing out removes all of it. */
export function SignedIn({ me, children }: { me: Me; children: ReactNode }) {
  return (
    <MeContext value={me}>
      <RecentSignInProvider>{children}</RecentSignInProvider>
    </MeContext>
  );
}
