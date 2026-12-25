import { useQuery } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { useNavigate } from "react-router";
import { api, csrf, toProblem, unwrap } from "../api/client";
import { FormProblem, useForm, useTitle } from "../app/feedback";
import { queryClient, refreshMe, signedIn, signedOut, useSession } from "../app/session";
import { SignedIn } from "../app/SignedIn";
import { SignInForm } from "../app/SignIn";
import { TwoFactorSetup } from "../account/TwoFactorSetup";
import { Button } from "../ui/Button";
import { Knot } from "../ui/Knot";
import { StateView } from "../ui/StateView";
import { TextField } from "../ui/TextField";
import { SERVER_SCOPES } from "./scopes";

export function InvitePage() {
  useTitle("Invite");
  const [token] = useState(() => location.hash.slice(1));
  // Out of the address bar and the browser's history once read.
  useEffect(() => history.replaceState(history.state, "", "/invite"), []);
  const session = useSession();
  const offer = useQuery({ queryKey: ["invite"], enabled: token !== "", staleTime: Infinity, queryFn: () => unwrap(api.POST("/invites/inspect", { body: { token } })) });
  const [step, setStep] = useState<"new" | "existing" | "welcome">("new");
  const navigate = useNavigate();

  let content;
  if (step === "welcome" && session.data) content = <SignedIn me={session.data}><Welcome onDone={() => void navigate("/")} /></SignedIn>;
  else if (!token || offer.isError) {
    const problem = offer.error && toProblem(offer.error);
    content = problem && problem.code !== "INVITE_INVALID"
      ? <StateView kind="error" title="The invite did not load" action={<Button onClick={() => void offer.refetch()}>Try again</Button>}>{problem.title}</StateView>
      : <StateView kind="error" title="This invite does not work any more">It was used, withdrawn or is older than 3 days. Ask for a new one.</StateView>;
  } else if (!offer.data || session.isPending) content = <StateView kind="loading" title="Opening the invite" />;
  else {
    const names = SERVER_SCOPES.filter(([scope]) => offer.data.scopes.includes(scope)).map(([, label]) => label);
    content = (
      <>
        <h2>{offer.data.invitedBy} invites you to {offer.data.serverName}</h2>
        <div>
          <p>You will be able to:</p>
          <ul className="list-disc pl-5">{names.map((name) => <li key={name}>{name}</li>)}</ul>
        </div>
        {session.data
          ? <Join token={token} name={session.data.username} />
          : step === "existing"
            ? <><SignInForm /><Button look="plain" className="justify-self-start" onClick={() => setStep("new")}>I don't have an account</Button></>
            : <><NewAccount token={token} onDone={() => setStep("welcome")} /><Button look="plain" className="justify-self-start" onClick={() => setStep("existing")}>I already have an account</Button></>}
      </>
    );
  }
  return (
    <main className="signin">
      <h1 className="font-display text-4xl">CatoPanel</h1>
      <Knot tone="mead" />
      {content}
    </main>
  );
}

function NewAccount({ token, onDone }: { token: string; onDone: () => void }) {
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const form = useForm(async () => {
    const me = await unwrap(api.POST("/invites/accept", { body: { token, username, password } }));
    signedIn(me);
    onDone();
  });
  return (
    <form className="grid gap-4" onSubmit={form.submit}>
      <TextField label="Choose a user name" autoComplete="username" autoCapitalize="none" spellCheck={false} required minLength={3} maxLength={32} value={username} onChange={(e) => setUsername(e.target.value)} error={form.fieldErrors["username"]} />
      <TextField label="Choose a password" hint="At least 12 characters. A few unrelated words work well." type="password" autoComplete="new-password" required minLength={12} maxLength={256} value={password} onChange={(e) => setPassword(e.target.value)} error={form.fieldErrors["password"]} />
      <FormProblem problem={form.problem} />
      <Button look="primary" type="submit" busy={form.busy} className="justify-self-start">Create account</Button>
    </form>
  );
}

function Join({ token, name }: { token: string; name: string }) {
  const navigate = useNavigate();
  const form = useForm(async () => {
    const { serverId } = await unwrap(api.POST("/invites/join", { params: { header: csrf }, body: { token } }));
    await Promise.all([refreshMe(), queryClient.invalidateQueries({ queryKey: ["servers"] })]);
    await navigate(`/servers/${serverId}`);
  });
  const leave = useForm(async () => {
    await unwrap(api.POST("/auth/logout", { params: { header: csrf } }));
    signedOut();
  });
  return (
    <div className="grid gap-3 justify-items-start">
      <Button look="primary" busy={form.busy} onClick={() => void form.run()}>Accept as {name}</Button>
      <Button look="plain" busy={leave.busy} onClick={() => void leave.run()}>I am someone else</Button>
      <FormProblem problem={form.problem ?? leave.problem} />
    </div>
  );
}

function Welcome({ onDone }: { onDone: () => void }) {
  const [setup, setSetup] = useState(false);
  return (
    <>
      <h2>Your account is ready</h2>
      <p>Do you want to turn on two-factor sign-in? It asks for a code from your phone as well as your password. You can also do this later under Your account.</p>
      <div className="flex flex-wrap gap-3">
        <Button look="primary" onClick={() => setSetup(true)}>Turn it on</Button>
        <Button onClick={onDone}>Not now</Button>
      </div>
      {setup && <TwoFactorSetup onClose={(done) => (done ? onDone() : setSetup(false))} />}
    </>
  );
}
