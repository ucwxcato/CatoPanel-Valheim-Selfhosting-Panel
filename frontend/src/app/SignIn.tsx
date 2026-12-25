import { useEffect, useRef, useState } from "react";
import { api, unwrap } from "../api/client";
import { Button } from "../ui/Button";
import { Knot } from "../ui/Knot";
import { TextField } from "../ui/TextField";
import { FormProblem, useForm, useTitle } from "./feedback";
import { signedIn } from "./session";

export function SignIn() {
  useTitle("Sign in");
  return (
    <main className="signin">
      <h1 className="font-display text-4xl">CatoPanel</h1>
      <Knot tone="mead" />
      <SignInForm />
    </main>
  );
}

export function SignInForm() {
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [challenge, setChallenge] = useState<string | null>(null);
  const form = useForm(async () => {
    const result = await unwrap(api.POST("/auth/login", { body: { username, password } }));
    if (result.status === "SIGNED_IN") signedIn(result.me);
    else setChallenge(result.challenge);
  });
  if (challenge) return <CodeForm challenge={challenge} onRestart={() => { setChallenge(null); setPassword(""); }} />;
  return (
    <form className="grid gap-4" onSubmit={form.submit}>
      <TextField label="User name" autoComplete="username" autoCapitalize="none" spellCheck={false} required maxLength={64} value={username} onChange={(e) => setUsername(e.target.value)} />
      <TextField label="Password" type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} />
      <FormProblem problem={form.problem} />
      <Button look="primary" type="submit" busy={form.busy} className="justify-self-start">Sign in</Button>
    </form>
  );
}

function CodeForm({ challenge, onRestart }: { challenge: string; onRestart: () => void }) {
  const [code, setCode] = useState("");
  const field = useRef<HTMLInputElement>(null);
  // The button that had focus is gone, so continue where the person has to type.
  useEffect(() => field.current?.focus(), []);
  const form = useForm(async () => {
    signedIn(await unwrap(api.POST("/auth/2fa/verify", { body: { challenge, code } })));
  });
  return (
    <form className="grid gap-4" onSubmit={form.submit}>
      <TextField label="Code from your authenticator app" hint="Lost your phone? Enter one of your recovery codes instead." ref={field} autoComplete="one-time-code" required maxLength={32} value={code} onChange={(e) => setCode(e.target.value)} />
      <FormProblem problem={form.problem} />
      <div className="flex flex-wrap gap-3">
        <Button look="primary" type="submit" busy={form.busy}>Check code</Button>
        <Button look="plain" onClick={onRestart}>Start over</Button>
      </div>
    </form>
  );
}
