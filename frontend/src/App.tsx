import { Knot } from "./ui/Knot";

/** Placeholder until sign-in arrives in M3. */
export function App() {
  return (
    <main className="grid min-h-dvh place-content-center gap-4 p-5 text-center">
      <h1 className="font-display text-4xl">CatoPanel</h1>
      <Knot tone="mead" />
      <p>The panel is running.</p>
      <p className="tone-muted">Signing in is not built yet.</p>
    </main>
  );
}
