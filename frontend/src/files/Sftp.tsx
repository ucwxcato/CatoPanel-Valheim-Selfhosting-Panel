import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { api, csrf, toProblem, unwrap, type ServerDetail } from "../api/client";
import { FormProblem, useForm, useRecentSignIn, useToast } from "../app/feedback";
import { Button } from "../ui/Button";
import { CopyField } from "../ui/CopyField";
import { Dialog } from "../ui/Dialog";
import { StateView } from "../ui/StateView";

const day = (time: number) => new Date(time).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" });

export function SftpDialog({ server, onClose }: { server: ServerDetail; onClose: () => void }) {
  const client = useQueryClient();
  const toast = useToast();
  const recent = useRecentSignIn();
  const [password, setPassword] = useState<string>();
  const path = { serverId: server.id };
  const queryKey = ["server", server.id, "sftp"];
  const details = useQuery({ queryKey, gcTime: 0, queryFn: () => unwrap(api.GET("/servers/{serverId}/sftp", { params: { path } })) });
  const create = useForm(async () => {
    const made = await recent(() => unwrap(api.POST("/servers/{serverId}/sftp/password", { params: { path, header: csrf } })));
    setPassword(made.password);
    await client.invalidateQueries({ queryKey });
  });
  const remove = useForm(async () => {
    await unwrap(api.DELETE("/servers/{serverId}/sftp/password", { params: { path, header: csrf } }));
    setPassword(undefined);
    await client.invalidateQueries({ queryKey });
    toast("Removed your SFTP password.");
  });
  const problem = details.isError ? toProblem(details.error) : null;
  const sftp = details.data;
  const link = sftp && `sftp://${encodeURIComponent(sftp.username)}@${sftp.host}:${sftp.port}/`;
  return (
    <Dialog
      title="Connect with SFTP"
      onClose={onClose}
      actions={<>{sftp?.available && <a className="btn" href={link}>Open in SFTP app</a>}<Button look="primary" onClick={onClose}>Done</Button></>}
    >
      {!sftp && (problem
        ? <StateView kind={problem.status === 403 ? "denied" : "error"} title="The details did not load" action={<Button onClick={() => void details.refetch()}>Try again</Button>}>{problem.title}</StateView>
        : <StateView kind="loading" title="Loading the details" />)}
      {sftp && !sftp.available && <StateView kind="empty" title="SFTP is off">Whoever runs this panel can turn it on in its configuration file. Until then, use this page to move files.</StateView>}
      {sftp?.available && (
        <div className="grid gap-4">
          <p>Use an app such as WinSCP or FileZilla to move many files at once.</p>
          <CopyField label="Host" value={sftp.host} />
          <CopyField label="Port" value={String(sftp.port)} />
          <CopyField label="Username" value={sftp.username} />
          <div className="grid gap-3">
            <p>SFTP has its own password. Your panel password doesn't work here.</p>
            {password !== undefined ? (
              <div aria-live="polite">
                <CopyField label="Password" value={password} />
                <p className="hint">Copy it now. It won't be shown again.</p>
              </div>
            ) : sftp.passwordCreatedAt !== undefined && (
              <p className="tone-muted">
                You already have one, from {day(sftp.passwordCreatedAt)}{sftp.lastUsedAt === undefined ? ", not used yet" : `, last used ${day(sftp.lastUsedAt)}`}. If you lost it, create a new one and the old one stops working.
              </p>
            )}
            <div className="flex flex-wrap gap-2">
              <Button busy={create.busy} onClick={() => void create.run()}>{sftp.passwordCreatedAt === undefined ? "Create password" : "Replace password"}</Button>
              {sftp.passwordCreatedAt !== undefined && <Button busy={remove.busy} onClick={() => void remove.run()}>Remove password</Button>}
            </div>
            <FormProblem problem={create.problem ?? remove.problem} />
          </div>
          <p className="hint">Host key: <code className="break-all">{sftp.fingerprint}</code>. Check that your app shows the same one the first time.</p>
        </div>
      )}
    </Dialog>
  );
}
