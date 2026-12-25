import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { api, csrf, toProblem, unwrap } from "../api/client";
import { FormProblem, useForm, useRecentSignIn, useToast } from "../app/feedback";
import { queryClient, refreshMe, signedOut, useMe } from "../app/session";
import { Page } from "../app/Shell";
import { Button } from "../ui/Button";
import { Dialog } from "../ui/Dialog";
import { isGlassOn, setGlass } from "../ui/glass";
import { StateView } from "../ui/StateView";
import { Switch } from "../ui/Switch";
import { TextField } from "../ui/TextField";
import { TwoFactorSetup } from "./TwoFactorSetup";

export function Account() {
  const me = useMe();
  const [glass, setGlassOn] = useState(isGlassOn);
  const leave = useForm(async () => {
    await unwrap(api.POST("/auth/logout", { params: { header: csrf } }));
    signedOut();
  });
  return (
    <Page title="Your account" hint={false}>
      <section className="panel flex flex-wrap items-center gap-3">
        <p className="flex-[1_1_260px]">Signed in as <b>{me.username}</b>.</p>
        <Button busy={leave.busy} onClick={() => void leave.run()}>Sign out</Button>
        <FormProblem problem={leave.problem} />
      </section>
      <TwoFactor on={me.twoFactorEnabled} />
      <Password />
      <SessionList />
      <section className="panel grid gap-3">
        <h2>Look</h2>
        <Switch checked={glass} onChange={(on) => { setGlass(on); setGlassOn(on); }}>
          Glass effects
          <span className="hint block">Turn off for solid panels, or if the page feels slow. Applies to this browser.</span>
        </Switch>
      </section>
    </Page>
  );
}

function TwoFactor({ on }: { on: boolean }) {
  const [dialog, setDialog] = useState<"setup" | "off" | null>(null);
  const recent = useRecentSignIn();
  const toast = useToast();
  const off = useForm(async () => {
    await recent(() => unwrap(api.POST("/auth/2fa/disable", { params: { header: csrf } })));
    await refreshMe();
    setDialog(null);
    toast("Two-factor sign-in is off.");
  });
  return (
    <section className="panel flex flex-wrap items-center gap-3">
      <div className="flex-[1_1_260px]">
        <h2>Two-factor sign-in is {on ? "on" : "off"}</h2>
        <p className="tone-muted">Optional. Asks for a code from your phone as well as your password, so a stolen password isn't enough to get in.</p>
      </div>
      <Button onClick={() => setDialog(on ? "off" : "setup")}>{on ? "Turn off" : "Turn on"}</Button>
      {dialog === "setup" && <TwoFactorSetup onClose={() => setDialog(null)} />}
      {dialog === "off" && (
        <Dialog title="Turn off two-factor sign-in?" onClose={() => setDialog(null)} actions={<><Button onClick={() => setDialog(null)}>Keep it on</Button><Button look="danger" busy={off.busy} onClick={() => void off.run()}>Turn off</Button></>}>
          <p>Your password alone will be enough to sign in. Your recovery codes stop working.</p>
          <FormProblem problem={off.problem} />
        </Dialog>
      )}
    </section>
  );
}

function Password() {
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const toast = useToast();
  const form = useForm(async () => {
    await unwrap(api.POST("/auth/password", { params: { header: csrf }, body: { currentPassword: current, newPassword: next } }));
    setCurrent("");
    setNext("");
    await queryClient.invalidateQueries({ queryKey: ["sessions"] });
    toast("Password changed. Your other devices are signed out.");
  });
  return (
    <section className="panel">
      <h2 className="mb-3">Password</h2>
      <form className="grid gap-4" onSubmit={form.submit}>
        <TextField label="Current password" type="password" autoComplete="current-password" required value={current} onChange={(e) => setCurrent(e.target.value)} error={form.fieldErrors["currentPassword"]} />
        <TextField label="New password" hint="At least 12 characters. A few unrelated words work well." type="password" autoComplete="new-password" required minLength={12} maxLength={256} value={next} onChange={(e) => setNext(e.target.value)} error={form.fieldErrors["newPassword"]} />
        <FormProblem problem={form.problem} />
        <Button type="submit" busy={form.busy} className="justify-self-start">Change password</Button>
      </form>
    </section>
  );
}

function SessionList() {
  const sessions = useQuery({ queryKey: ["sessions"], queryFn: () => unwrap(api.GET("/auth/sessions")) });
  const [ending, setEnding] = useState("");
  const toast = useToast();
  const end = useForm(async () => {
    await unwrap(api.DELETE("/auth/sessions/{sessionId}", { params: { path: { sessionId: ending }, header: csrf } }));
    await sessions.refetch();
    setEnding("");
    toast("That device is signed out.");
  });
  return (
    <section className="panel">
      <h2 className="mb-3">Where you're signed in</h2>
      {sessions.isPending && <StateView kind="loading" title="Loading your devices" />}
      {sessions.isError && <StateView kind="error" title="Your devices did not load" action={<Button onClick={() => void sessions.refetch()}>Try again</Button>}>{toProblem(sessions.error).title}</StateView>}
      {sessions.data && (
        <table className="stack">
          <thead><tr><th scope="col">Device</th><th scope="col">Address</th><th scope="col">Last used</th><th scope="col"><span className="sr-only">Sign out</span></th></tr></thead>
          <tbody>
            {sessions.data.map((session) => (
              <tr key={session.id}>
                <td data-label="Device">{deviceName(session.userAgent)}</td>
                <td data-label="Address">{session.ip ?? "Unknown"}</td>
                <td data-label="Last used">{new Date(session.lastSeenAt).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" })}</td>
                <td>{session.current ? <span className="hint">This device</span> : <Button onClick={() => setEnding(session.id)}>Sign out</Button>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {ending && (
        <Dialog title="Sign out that device?" onClose={() => setEnding("")} actions={<><Button onClick={() => setEnding("")}>Cancel</Button><Button look="danger" busy={end.busy} onClick={() => void end.run()}>Sign it out</Button></>}>
          <p>If you don't recognise it, change your password too.</p>
          <FormProblem problem={end.problem} />
        </Dialog>
      )}
    </section>
  );
}

/** A rough name from the browser's own description, good enough to recognise a device. */
export function deviceName(userAgent: string | undefined): string {
  if (!userAgent) return "Unknown device";
  const find = (names: [RegExp, string][]) => names.find(([pattern]) => pattern.test(userAgent))?.[1];
  const browser = find([[/Edg\//, "Edge"], [/OPR\//, "Opera"], [/Firefox\//, "Firefox"], [/Chrome\//, "Chrome"], [/Safari\//, "Safari"]]);
  const system = find([[/Android/, "Android"], [/iPhone|iPad/, "iOS"], [/Windows/, "Windows"], [/Mac OS/, "macOS"], [/Linux/, "Linux"]]);
  return browser && system ? `${browser} on ${system}` : (browser ?? system ?? "Unknown device");
}
