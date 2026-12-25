import { createContext, useCallback, useContext, useEffect, useState, type FormEvent, type ReactNode } from "react";
import { api, csrf, ProblemError, toProblem, unwrap, type Problem } from "../api/client";
import { Button } from "../ui/Button";
import { Dialog } from "../ui/Dialog";
import { TextField } from "../ui/TextField";
import { noticeSignedOut, useMe } from "./session";

const ToastContext = createContext<(text: string) => void>(() => undefined);
export const useToast = () => useContext(ToastContext);

export function ToastProvider({ children }: { children: ReactNode }) {
  const [text, setText] = useState("");
  useEffect(() => {
    if (!text) return;
    const timer = setTimeout(() => setText(""), 5000);
    return () => clearTimeout(timer);
  }, [text]);
  return (
    <ToastContext value={setText}>
      {children}
      <output className="toast" hidden={!text}>{text}</output>
    </ToastContext>
  );
}

interface Waiting {
  resolve: () => void;
  reject: (error: unknown) => void;
}
type RunRecent = <T>(action: () => Promise<T>) => Promise<T>;
const RecentContext = createContext<RunRecent>((action) => action());

/** Runs an action. If the server wants the password again, asks for it and then repeats the action. */
export const useRecentSignIn = () => useContext(RecentContext);

/** Thrown when someone closes the password dialog. Not an error to show. */
export class Cancelled extends Error {}

export function RecentSignInProvider({ children }: { children: ReactNode }) {
  const [waiting, setWaiting] = useState<Waiting | null>(null);
  const run = useCallback<RunRecent>(async (action) => {
    try {
      return await action();
    } catch (error) {
      if (!(error instanceof ProblemError) || error.problem.code !== "RECENT_SIGN_IN_REQUIRED") throw error;
      await new Promise<void>((resolve, reject) => setWaiting({ resolve, reject }));
      return action();
    }
  }, []);
  return (
    <RecentContext value={run}>
      {children}
      {waiting && (
        <PasswordAgain
          onDone={() => {
            setWaiting(null);
            waiting.resolve();
          }}
          onCancel={() => {
            setWaiting(null);
            waiting.reject(new Cancelled());
          }}
        />
      )}
    </RecentContext>
  );
}

function PasswordAgain({ onDone, onCancel }: { onDone: () => void; onCancel: () => void }) {
  const me = useMe();
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const form = useForm(async () => {
    await unwrap(api.POST("/auth/reauth", { params: { header: csrf }, body: { password, ...(me.twoFactorEnabled ? { code } : {}) } }));
    onDone();
  });
  return (
    <Dialog
      title="Enter your password again"
      onClose={onCancel}
      actions={
        <>
          <Button onClick={onCancel}>Cancel</Button>
          <Button look="primary" type="submit" form="password-again" busy={form.busy}>Continue</Button>
        </>
      }
    >
      <form id="password-again" className="grid gap-4" onSubmit={form.submit}>
        <p>This is a sensitive change. You won't be asked again for 10 minutes.</p>
        <TextField label="Password" type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} error={form.fieldErrors["password"]} />
        {me.twoFactorEnabled && (
          <TextField label="Code from your authenticator app" autoComplete="one-time-code" required value={code} onChange={(e) => setCode(e.target.value)} error={form.fieldErrors["code"]} />
        )}
        <FormProblem problem={form.problem} />
      </form>
    </Dialog>
  );
}

/** Sends a form once at a time and keeps what went wrong. */
export function useForm(action: () => Promise<void>) {
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<Problem | null>(null);
  const run = async () => {
    if (busy) return;
    setBusy(true);
    setProblem(null);
    try {
      await action();
    } catch (error) {
      noticeSignedOut(error);
      if (!(error instanceof Cancelled)) setProblem(toProblem(error));
    } finally {
      setBusy(false);
    }
  };
  return {
    busy,
    problem,
    setProblem,
    fieldErrors: problem?.fieldErrors ?? {},
    run,
    submit: (event: FormEvent) => {
      event.preventDefault();
      void run();
    },
  };
}

/** For problems that do not belong to one field. */
export function FormProblem({ problem }: { problem: Problem | null }) {
  if (!problem || problem.fieldErrors) return null;
  return <p className="field-error" role="alert">{problem.title}</p>;
}

export function useTitle(title: string): void {
  useEffect(() => {
    document.title = `${title} | CatoPanel`;
  }, [title]);
}
