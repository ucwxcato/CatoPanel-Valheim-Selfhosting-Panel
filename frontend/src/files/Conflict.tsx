import { Button } from "../ui/Button";
import { Dialog } from "../ui/Dialog";
import { diffLines } from "./diff";

interface ConflictProps {
  name: string;
  /** What the edit started from. */
  base: string;
  mine: string;
  theirs: string;
  busy: boolean;
  onMine: () => void;
  onTheirs: () => void;
  onClose: () => void;
}

/** Both sides are compared with what they started from, so that it is clear who changed what. */
export function Conflict({ name, base, mine, theirs, busy, onMine, onTheirs, onClose }: ConflictProps) {
  return (
    <Dialog
      wide
      title={`${name} has changed`}
      onClose={onClose}
      actions={
        <>
          <Button onClick={onClose}>Keep editing</Button>
          <Button onClick={onTheirs}>Use the one on the server</Button>
          <Button look="primary" busy={busy} onClick={onMine}>Save mine over it</Button>
        </>
      }
    >
      <p>Someone, or the game, saved this file after you opened it. Nothing of yours is saved yet.</p>
      <div className="conflict">
        <Side title="Your changes" from={base} to={mine} />
        <Side title="Changes on the server" from={base} to={theirs} />
      </div>
    </Dialog>
  );
}

function Side({ title, from, to }: { title: string; from: string; to: string }) {
  return (
    <section aria-label={title}>
      <h3>{title}</h3>
      <Diff from={from} to={to} />
    </section>
  );
}

const WORDS = { added: "Added: ", removed: "Removed: " };

export function Diff({ from, to }: { from: string; to: string }) {
  const lines = diffLines(from, to);
  if (lines.length === 0) return <p className="tone-muted">No line differs.</p>;
  return (
    // Focusable, so that a long one can be scrolled with the keyboard.
    // oxlint-disable-next-line jsx-a11y/no-noninteractive-tabindex
    <pre className="diff" tabIndex={0}>
      {lines.map((line, index) => {
        if (line.kind === "gap") return <span key={index} className="tone-muted">…{"\n"}</span>;
        if (line.kind === "same") return <span key={index}>{`  ${line.text}\n`}</span>;
        const Tag = line.kind === "added" ? "ins" : "del";
        return <Tag key={index}><span className="sr-only">{WORDS[line.kind]}</span>{`${line.kind === "added" ? "+" : "-"} ${line.text}\n`}</Tag>;
      })}
    </pre>
  );
}
