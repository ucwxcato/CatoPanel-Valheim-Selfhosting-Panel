import { useState } from "react";
import { Button } from "../ui/Button";
import { Dialog } from "../ui/Dialog";
import { Knot } from "../ui/Knot";
import { Notice } from "../ui/Notice";
import { ServerStateMark } from "../ui/ServerStateMark";
import { StateView } from "../ui/StateView";
import { Switch } from "../ui/Switch";
import { TextField } from "../ui/TextField";
import { isGlassOn, setGlass } from "../ui/glass";
import { SERVER_STATES, type ServerState } from "../ui/states";

/** Every base component on one page, for review and browser tests. */
export default function Gallery() {
  const [open, setOpen] = useState(false);
  const [glass, setGlassOn] = useState(isGlassOn);
  return (
    <main className="mx-auto grid max-w-[1120px] gap-5 p-4 md:p-7">
      <h1 className="font-display text-3xl">Components</h1>
      <Knot tone="moss" />
      <section className="panel grid gap-3">
        <h2>Buttons</h2>
        <div className="flex flex-wrap items-center gap-3">
          <Button look="primary">Start server</Button>
          <Button>Restart server</Button>
          <Button look="danger" onClick={() => setOpen(true)}>Delete server</Button>
          <Button look="plain">Show details</Button>
          <Button unavailable="You need permission to stop this server.">Stop server</Button>
        </div>
      </section>
      <section className="panel grid gap-3">
        <h2>Server states</h2>
        <ul className="flex flex-wrap gap-x-8 gap-y-2">
          {(Object.keys(SERVER_STATES) as ServerState[]).map((state) => (
            <li key={state}><ServerStateMark state={state} /></li>
          ))}
        </ul>
        <p className="flex gap-2"><span className="tag">Draft</span><span className="tag tag-warn">Restart required</span></p>
      </section>
      <section className="panel grid gap-4">
        <h2>Fields</h2>
        <TextField label="Server name" hint="Shown in the game's server list." defaultValue="Example" />
        <TextField label="Port" defaultValue="2456" error="Another server uses this port." />
        <Switch checked={glass} onChange={(on) => { setGlass(on); setGlassOn(on); }}>Glass effects</Switch>
      </section>
      <Notice kind="warning" action={<Button>Restart server</Button>}>Restart the server to use the new settings.</Notice>
      <Notice kind="error">The server could not start. Port 2456 is already in use.</Notice>
      <section className="panel grid gap-2 md:grid-cols-2">
        <StateView kind="loading" title="Loading players" />
        <StateView kind="empty" title="The hall is quiet">Nobody is playing right now.</StateView>
        <StateView kind="error" title="Players could not be loaded" action={<Button>Try again</Button>}>The panel did not answer.</StateView>
        <StateView kind="denied" title="You cannot see this page">Ask the owner for permission to view players.</StateView>
      </section>
      {open && (
        <Dialog
          title="Delete this server?"
          onClose={() => setOpen(false)}
          actions={<><Button onClick={() => setOpen(false)}>Keep server</Button><Button look="danger" onClick={() => setOpen(false)}>Delete server</Button></>}
        >
          <p>World files are kept.</p>
        </Dialog>
      )}
    </main>
  );
}
