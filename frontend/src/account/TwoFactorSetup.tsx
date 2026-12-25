import { useEffect, useMemo, useRef, useState } from "react";
import { encode } from "uqr";
import { api, csrf, unwrap } from "../api/client";
import { FormProblem, useForm, useRecentSignIn } from "../app/feedback";
import { refreshMe } from "../app/session";
import { Button } from "../ui/Button";
import { CopyField } from "../ui/CopyField";
import { Dialog } from "../ui/Dialog";
import { StateView } from "../ui/StateView";
import { TextField } from "../ui/TextField";

export function TwoFactorSetup({ onClose }: { onClose: (turnedOn: boolean) => void }) {
  const recent = useRecentSignIn();
  const [enrollment, setEnrollment] = useState<{ secret: string; otpauthUri: string } | null>(null);
  const [recovery, setRecovery] = useState<string[] | null>(null);
  const [code, setCode] = useState("");
  const enroll = useForm(async () => {
    setEnrollment(await recent(() => unwrap(api.POST("/auth/2fa/enroll", { params: { header: csrf } }))));
  });
  const confirm = useForm(async () => {
    const { recoveryCodes } = await recent(() => unwrap(api.POST("/auth/2fa/confirm", { params: { header: csrf }, body: { code } })));
    setRecovery(recoveryCodes);
    await refreshMe();
  });
  const started = useRef(false);
  useEffect(() => {
    // Development mode runs effects twice, and a second request would replace the first secret.
    if (!started.current) void enroll.run();
    started.current = true;
  });

  if (recovery) {
    return (
      <Dialog title="Save your recovery codes" onClose={() => onClose(true)} actions={<Button look="primary" onClick={() => onClose(true)}>I saved them</Button>}>
        <p className="mb-4">Two-factor sign-in is on. If you lose your phone, each of these gets you in once. They can't be shown again.</p>
        <ul className="recovery">{recovery.map((text) => <li key={text}><code>{text}</code></li>)}</ul>
        <div className="mt-4"><CopyField label="All codes" value={recovery.join(" ")} /></div>
      </Dialog>
    );
  }
  return (
    <Dialog
      title="Turn on two-factor sign-in"
      onClose={() => onClose(false)}
      actions={
        <>
          <Button onClick={() => onClose(false)}>Cancel</Button>
          {enrollment && <Button look="primary" type="submit" form="confirm-2fa" busy={confirm.busy}>Turn on</Button>}
        </>
      }
    >
      {enrollment ? (
        <form id="confirm-2fa" className="grid gap-4" onSubmit={confirm.submit}>
          <p>Scan this with an authenticator app such as Aegis, Google Authenticator or 1Password. Then enter the code it shows.</p>
          <QrCode text={enrollment.otpauthUri} />
          <CopyField label="Can't scan it? Enter this key" value={enrollment.secret} />
          <TextField label="Code from the app" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" title="6 digits" required maxLength={6} value={code} onChange={(e) => setCode(e.target.value)} error={confirm.fieldErrors["code"]} />
          <FormProblem problem={confirm.problem} />
        </form>
      ) : enroll.problem ? <StateView kind="error" title="This did not start" action={<Button onClick={() => void enroll.run()}>Try again</Button>}>{enroll.problem.title}</StateView>
        : <StateView kind="loading" title="Making your key" />}
    </Dialog>
  );
}

/** Drawn here, so the secret is never sent to a service that makes pictures. */
function QrCode({ text }: { text: string }) {
  const { size, path } = useMemo(() => {
    const code = encode(text, { ecc: "M", border: 3 });
    return { size: code.size, path: code.data.flatMap((row, y) => row.map((dark, x) => (dark ? `M${x} ${y}h1v1h-1z` : ""))).join("") };
  }, [text]);
  return (
    <svg className="qr" viewBox={`0 0 ${size} ${size}`} role="img" aria-label="QR code for your authenticator app" shapeRendering="crispEdges">
      <path d={path} fill="currentColor" />
    </svg>
  );
}
