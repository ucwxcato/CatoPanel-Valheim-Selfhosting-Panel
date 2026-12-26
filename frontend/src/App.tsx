import { QueryClientProvider } from "@tanstack/react-query";
import { BrowserRouter, Route, Routes } from "react-router";
import { InvitePage } from "./access/InvitePage";
import { People } from "./access/People";
import { ActivityPage } from "./activity/Activity";
import { Account } from "./account/Account";
import { toProblem } from "./api/client";
import { ToastProvider } from "./app/feedback";
import { queryClient, useSession } from "./app/session";
import { Home, Page, Shell } from "./app/Shell";
import { SignedIn } from "./app/SignedIn";
import { SignIn } from "./app/SignIn";
import { CreateServer } from "./server/CreateServer";
import { ServerPage } from "./server/ServerPage";
import { Button } from "./ui/Button";
import { StateView } from "./ui/StateView";

export function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <ToastProvider>
        <BrowserRouter>
          <Routes>
            <Route path="/invite" element={<InvitePage />} />
            <Route element={<SignedInOnly />}>
              <Route index element={<Home />} />
              <Route path="/servers/new" element={<CreateServer />} />
              <Route path="/servers/:serverId/:tab?" element={<ServerPage />} />
              <Route path="/people" element={<People />} />
              <Route path="/activity" element={<ActivityPage />} />
              <Route path="/account" element={<Account />} />
              <Route path="*" element={<Page title="Not found"><StateView kind="empty" title="There is no such page">Check the address, or choose a server from the list.</StateView></Page>} />
            </Route>
          </Routes>
        </BrowserRouter>
      </ToastProvider>
    </QueryClientProvider>
  );
}

/** The address stays the same while signing in, so a link to a server still leads there afterwards. */
function SignedInOnly() {
  const session = useSession();
  if (session.isPending) return <main className="signin"><StateView kind="loading" title="Opening the panel" /></main>;
  if (session.isError && !session.data) {
    return <main className="signin"><StateView kind="error" title="The panel did not load" action={<Button onClick={() => void session.refetch()}>Try again</Button>}>{toProblem(session.error).title}</StateView></main>;
  }
  return session.data ? <SignedIn me={session.data}><Shell /></SignedIn> : <SignIn />;
}
