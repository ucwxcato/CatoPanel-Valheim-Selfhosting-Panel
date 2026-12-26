import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { useNavigate } from "react-router";
import { api, csrf, toProblem, unwrap } from "../api/client";
import { FormProblem, useForm } from "../app/feedback";
import { can, useMe } from "../app/session";
import { Page } from "../app/Shell";
import { Button } from "../ui/Button";
import { Notice } from "../ui/Notice";
import { StateView } from "../ui/StateView";
import { Switch } from "../ui/Switch";
import { TextField } from "../ui/TextField";
import { gigabytes } from "./words";

// randomUUID exists only on https and localhost, and the panel must also work over a private network.
const newKey = () => Array.from(crypto.getRandomValues(new Uint8Array(16)), (byte) => byte.toString(16).padStart(2, "0")).join("");

export function CreateServer() {
  const me = useMe();
  const allowed = can(me, "servers.create");
  const defaults = useQuery({ queryKey: ["server-defaults"], enabled: allowed, staleTime: 0, gcTime: 0, queryFn: () => unwrap(api.GET("/servers/defaults")) });
  return (
    <Page title="Create a server">
      <section className="panel">
        {!allowed ? <StateView kind="denied" title="You can't create servers">Ask an admin of this panel for permission.</StateView>
          : defaults.isError ? <StateView kind="error" title="The form did not load" action={<Button onClick={() => void defaults.refetch()}>Try again</Button>}>{toProblem(defaults.error).title}</StateView>
          : !defaults.data ? <StateView kind="loading" title="Looking for a free port" />
          : <CreateForm {...defaults.data} />}
      </section>
    </Page>
  );
}

function CreateForm({ port: freePort, neededDiskBytes, freeDiskBytes }: { port: number; neededDiskBytes: number; freeDiskBytes?: number | undefined }) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const [name, setName] = useState("");
  const [world, setWorld] = useState("");
  const [password, setPassword] = useState("");
  const [port, setPort] = useState(String(freePort));
  const [mods, setMods] = useState(true);
  // The same for every attempt, so a click that seemed to fail cannot create a second server.
  const [idempotencyKey] = useState(newKey);
  const form = useForm(async () => {
    const server = await unwrap(api.POST("/servers", { params: { header: { ...csrf, "Idempotency-Key": idempotencyKey } }, body: { name, world, password, port: Number(port), runner: mods ? "BEPINEX" : "VANILLA" } }));
    await client.invalidateQueries({ queryKey: ["servers"] });
    await client.invalidateQueries({ queryKey: ["me"] });
    await navigate(`/servers/${server.id}`);
  });
  const errors = form.fieldErrors;
  return (
    <form className="grid justify-items-start gap-5" onSubmit={form.submit}>
      <TextField label="Server name" hint="Players see this in the server list." required maxLength={64} value={name} onChange={(event) => setName(event.target.value)} error={errors["name"]} />
      <TextField label="World name" hint="Letters, numbers, spaces, dashes and underscores. A new world is made at the first start." required maxLength={32} value={world} onChange={(event) => setWorld(event.target.value)} error={errors["world"]} />
      <TextField label="Password for players" hint="At least 5 characters, and not part of the server name. You share it with everyone who plays." required autoComplete="off" spellCheck={false} value={password} onChange={(event) => setPassword(event.target.value)} error={errors["password"]} />
      <TextField label="Port" hint={`The game also uses the next one, ${Number(port) + 1 || "one higher"}. Open both for UDP in your firewall.`} type="number" required min={1024} max={65534} value={port} onChange={(event) => setPort(event.target.value)} error={errors["port"]} />
      <Switch checked={mods} onChange={setMods}>Install the newest BepInEx, so this server can run mods</Switch>
      {freeDiskBytes !== undefined && freeDiskBytes < neededDiskBytes
        ? <Notice kind="warning">The game needs {gigabytes(neededDiskBytes)} of free disk space, and there is {gigabytes(freeDiskBytes)}.</Notice>
        : <p className="hint">Installing downloads about 2 GB from Steam and takes a few minutes.</p>}
      <FormProblem problem={form.problem} />
      <Button look="primary" type="submit" busy={form.busy}>Create server</Button>
    </form>
  );
}
